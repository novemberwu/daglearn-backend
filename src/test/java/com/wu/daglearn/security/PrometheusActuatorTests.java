package com.wu.daglearn.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wu.daglearn.dto.AnswerSubmissionDto;
import com.wu.daglearn.model.*;
import com.wu.daglearn.repository.*;
import com.wu.daglearn.security.dto.LoginRequest;
import com.wu.daglearn.security.dto.RegisterRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability
@org.springframework.test.context.TestPropertySource(properties = {
    "management.endpoints.web.exposure.include=*",
    "management.endpoint.prometheus.enabled=true"
})
public class PrometheusActuatorTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TopicRepository topicRepository;

    @Autowired
    private ConceptRepository conceptRepository;

    @Autowired
    private ResourceRepository resourceRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        resourceRepository.deleteAll();
        conceptRepository.deleteAll();
        topicRepository.deleteAll();

        // Create a test structure
        Topic topic = new Topic("T-METRIC", "Metric Topic");
        Concept concept = new Concept("C-METRIC", "Metric Concept");
        McqResource mcq = new McqResource("R-METRIC", "What is prometheus?", 
                List.of("Monitoring system", "A database"), 
                "Monitoring system");

        concept.getResources().add(mcq);
        topic.getConcepts().add(concept);

        resourceRepository.save(mcq);
        conceptRepository.save(concept);
        topicRepository.save(topic);
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PrometheusActuatorTests.class);

    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    @Test
    void shouldExposePrometheusMetricsAndReflectBusinessActions() throws Exception {
        // Log all MeterRegistry beans
        String[] meterRegistryBeans = applicationContext.getBeanNamesForType(io.micrometer.core.instrument.MeterRegistry.class);
        log.info("MeterRegistry Beans loaded: {}", java.util.Arrays.toString(meterRegistryBeans));
        for (String beanName : meterRegistryBeans) {
            log.info("MeterRegistry Bean '{}': {}", beanName, applicationContext.getBean(beanName).getClass().getName());
        }

        // --- 1. GIVEN: An empty or fresh application setup ---

        // --- 2. WHEN: Performing unauthenticated GET on /actuator ---
        MvcResult actuatorResult = mockMvc.perform(get("/actuator"))
                .andExpect(status().isOk())
                .andReturn();
        
        log.info("Exposed Actuator Endpoints:\n{}", actuatorResult.getResponse().getContentAsString());

        MvcResult initialScrape = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn();

        // --- 3. WHEN: Registering a new user ---
        RegisterRequest registerRequest = new RegisterRequest("metricuser", "metricuser@example.com", "securepwd123");
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                // --- THEN ---
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("metricuser@example.com"));

        // Verify registration metric was incremented
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("daglearn_user_registrations_total")));

        // --- 4. WHEN: User logs in successfully ---
        LoginRequest loginRequest = new LoginRequest("metricuser@example.com", "securepwd123");
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                // --- THEN ---
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").exists());

        // Verify successful login metric was incremented
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("daglearn_user_logins_total")));

        // --- 5. WHEN: User submits quiz answers (1 correct, 1 incorrect) ---
        AnswerSubmissionDto correctSubmission = new AnswerSubmissionDto("R-METRIC", "Monitoring system");
        mockMvc.perform(post("/api/users/metricuser@example.com/attempts")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_topic:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(correctSubmission)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correct").value(true))
                .andExpect(jsonPath("$.newProficiencyPercentage").value(100.0));

        AnswerSubmissionDto incorrectSubmission = new AnswerSubmissionDto("R-METRIC", "A database");
        mockMvc.perform(post("/api/users/metricuser@example.com/attempts")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_topic:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(incorrectSubmission)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correct").value(false))
                .andExpect(jsonPath("$.newProficiencyPercentage").value(50.0));

        // --- THEN ---
        // Verify all custom academic, adaptive progression and latency metrics are exposed in Prometheus scrape format
        MvcResult scrapeResult = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn();

        String metricsScrape = scrapeResult.getResponse().getContentAsString();

        // Check quiz submission total count metrics with tags (modern Prometheus 1.x format has no trailing comma inside curly braces)
        assert(metricsScrape.contains("daglearn_quiz_submissions_total{correct=\"true\"}"));
        assert(metricsScrape.contains("daglearn_quiz_submissions_total{correct=\"false\"}"));

        // Check real-time average scoring gauge (should be 50.0%)
        assert(metricsScrape.contains("daglearn_quiz_submission_percentage 50.0"));

        // Check concept proficiencies achieved (> 80.0) total count
        assert(metricsScrape.contains("daglearn_concept_proficiencies_achieved_total 1.0"));

        // Check service latency timer bucket/count (under Micrometer / Prometheus 1.x, Timer behaves as a histogram using buckets and sum/count)
        assert(metricsScrape.contains("daglearn_service_latency_seconds_count{method=\"submitAnswer\",service=\"ProficiencyService\"}"));
        assert(metricsScrape.contains("daglearn_service_latency_seconds_bucket{method=\"submitAnswer\",service=\"ProficiencyService\",le=\""));

        // Check http server requests metrics with status distribution (including 200)
        assert(metricsScrape.contains("http_server_requests_seconds_count{error=\"none\",exception=\"none\",method=\"POST\",outcome=\"SUCCESS\",status=\"200\",uri=\"/api/auth/register\"}"));
    }
}
