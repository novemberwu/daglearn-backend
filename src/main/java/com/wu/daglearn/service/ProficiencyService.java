package com.wu.daglearn.service;

import com.wu.daglearn.dto.AnswerSubmissionDto;
import com.wu.daglearn.dto.AttemptResultDto;
import com.wu.daglearn.dto.ConceptProficiencyDto;
import com.wu.daglearn.model.*;
import com.wu.daglearn.repository.*;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@Service
public class ProficiencyService {

    private final UserRepository userRepository;
    private final McqResourceRepository mcqResourceRepository;
    private final ConceptRepository conceptRepository;
    private final TopicRepository topicRepository;
    private final MeterRegistry meterRegistry;
    private final Counter conceptProficienciesAchievedCounter;
    private final Timer submissionTimer;

    private final AtomicLong totalSubmissions = new AtomicLong(0);
    private final AtomicLong correctSubmissions = new AtomicLong(0);

    public ProficiencyService(UserRepository userRepository, 
                              McqResourceRepository mcqResourceRepository, 
                              ConceptRepository conceptRepository,
                              TopicRepository topicRepository,
                              MeterRegistry meterRegistry) {
        this.userRepository = userRepository;
        this.mcqResourceRepository = mcqResourceRepository;
        this.conceptRepository = conceptRepository;
        this.topicRepository = topicRepository;
        this.meterRegistry = meterRegistry;

        this.conceptProficienciesAchievedCounter = meterRegistry.counter("daglearn_concept_proficiencies_achieved_total");
        this.submissionTimer = Timer.builder("daglearn_service_latency")
                .tag("service", "ProficiencyService")
                .tag("method", "submitAnswer")
                .publishPercentiles(0.95, 0.99)
                .publishPercentileHistogram()
                .register(meterRegistry);

        this.meterRegistry.gauge("daglearn_quiz_submission_percentage", this, 
                service -> service.getAverageScoringPercentage());
    }

    public double getAverageScoringPercentage() {
        long total = totalSubmissions.get();
        if (total == 0) return 0.0;
        return (double) correctSubmissions.get() / total * 100.0;
    }

    public List<ConceptProficiencyDto> getUserProficiencies(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found: " + userId));

        return user.getProficiencies().stream()
                .map(p -> new ConceptProficiencyDto(
                        p.getConcept().getId(),
                        p.getConcept().getName(),
                        p.getPercentage()
                ))
                .collect(Collectors.toList());
    }

    @Transactional
    public AttemptResultDto submitAnswer(String userId, AnswerSubmissionDto submission) {
        long startTime = System.nanoTime();
        try {
            McqResource mcq = mcqResourceRepository.findById(submission.getMcqId())
                    .orElseThrow(() -> new RuntimeException("MCQ not found: " + submission.getMcqId()));

            boolean isCorrect = mcq.getCorrectAnswer().equalsIgnoreCase(submission.getAnswer());
            int score = isCorrect ? 1 : 0;

            // Track running average counters
            totalSubmissions.incrementAndGet();
            if (isCorrect) {
                correctSubmissions.incrementAndGet();
            }

            // Increment Prometheus counter with tags
            meterRegistry.counter("daglearn_quiz_submissions_total", "correct", String.valueOf(isCorrect)).increment();

            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found: " + userId));

            // 1. Record/Update Resource Attempt
            updateResourceAttempt(user, mcq, score);

            // 2. Find Parent Concept and Recalculate Proficiency
            Concept conceptNode = conceptRepository.findByResourceId(mcq.getId())
                    .orElseThrow(() -> new RuntimeException("Parent concept not found for resource: " + mcq.getId()));
            
            // Re-fetch to ensure relationships (resources) are loaded
            Concept concept = conceptRepository.findById(conceptNode.getId()).orElseThrow();

            // Step 2 in data_model.md: (all score / all attempt)
            double newPercentage = calculateConceptProficiency(user, concept);
            boolean newlyAchieved = updateConceptProficiency(user, concept, newPercentage);
            if (newlyAchieved) {
                conceptProficienciesAchievedCounter.increment();
            }

            // 3. Roll up to Topic level (Step 3 in data_model.md)
            List<Topic> parentTopics = topicRepository.findTopicsByConceptId(concept.getId());
            String masteredTopicId = null;

            for (Topic topicNode : parentTopics) {
                Topic topic = topicRepository.findById(topicNode.getId()).orElseThrow();
                if (checkIfTopicMastered(user, topic)) {
                    updateTopicMastery(user, topic);
                    masteredTopicId = topic.getId();
                }
            }

            userRepository.save(user);

            return new AttemptResultDto(isCorrect, concept.getId(), newPercentage, masteredTopicId, masteredTopicId != null ? 100.0 : 0.0);
        } finally {
            submissionTimer.record(System.nanoTime() - startTime, TimeUnit.NANOSECONDS);
        }
    }

    private void updateResourceAttempt(User user, Resource resource, int score) {
        // data_model.md Step 2: "all score / all attempt"
        // We always add a new attempt record to the history
        user.getAttempts().add(new ResourceAttempt(resource, score));
    }

    private double calculateConceptProficiency(User user, Concept concept) {
        // Step 2: (all score / all attempt) for resources of this concept
        List<String> conceptResourceIds = concept.getResources().stream()
                .map(Resource::getId)
                .collect(Collectors.toList());

        long totalAttempts = user.getAttempts().stream()
                .filter(a -> conceptResourceIds.contains(a.getResource().getId()))
                .count();
        
        if (totalAttempts == 0) return 0.0;

        long totalScore = user.getAttempts().stream()
                .filter(a -> conceptResourceIds.contains(a.getResource().getId()))
                .mapToLong(ResourceAttempt::getScore)
                .sum();

        return (double) totalScore / totalAttempts * 100.0;
    }

    private boolean updateConceptProficiency(User user, Concept concept, double percentage) {
        Optional<ConceptProficiency> existing = user.getProficiencies().stream()
                .filter(p -> p.getConcept().getId().equals(concept.getId()))
                .findFirst();

        boolean newlyAchieved = false;
        if (existing.isPresent()) {
            double oldPercentage = existing.get().getPercentage();
            if (oldPercentage <= 80.0 && percentage > 80.0) {
                newlyAchieved = true;
            }
            existing.get().setPercentage(percentage);
        } else {
            if (percentage > 80.0) {
                newlyAchieved = true;
            }
            user.getProficiencies().add(new ConceptProficiency(concept, percentage));
        }
        return newlyAchieved;
    }

    private boolean checkIfTopicMastered(User user, Topic topic) {
        Set<Concept> topicConcepts = topic.getConcepts();
        if (topicConcepts.isEmpty()) return false;

        // Step 3: For all concepts under this topic, user understand percentage is > 90%
        for (Concept tc : topicConcepts) {
            double conceptProficiency = user.getProficiencies().stream()
                    .filter(p -> p.getConcept().getId().equals(tc.getId()))
                    .map(ConceptProficiency::getPercentage)
                    .findFirst()
                    .orElse(0.0);
            
            if (conceptProficiency <= 90.0) {
                return false;
            }
        }
        return true;
    }

    private void updateTopicMastery(User user, Topic topic) {
        boolean alreadyMastered = user.getTopicProficiencies().stream()
                .anyMatch(p -> p.getTopic().getId().equals(topic.getId()));

        if (!alreadyMastered) {
            user.getTopicProficiencies().add(new TopicProficiency(topic));
        }
    }
}
