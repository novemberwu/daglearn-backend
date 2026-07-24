package com.wu.daglearn.service;

import com.wu.daglearn.model.User;
import com.wu.daglearn.repository.UserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final Counter registrationCounter;
    private final Timer registrationTimer;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder, MeterRegistry meterRegistry) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;

        this.registrationCounter = meterRegistry.counter("daglearn_user_registrations_total");
        this.registrationTimer = Timer.builder("daglearn_service_latency")
                .tag("service", "UserService")
                .tag("method", "register")
                .publishPercentiles(0.95, 0.99)
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    public User registerUser(User user) {
        long startTime = System.nanoTime();
        try {
            user.setPassword(passwordEncoder.encode(user.getPassword()));
            User saved = userRepository.save(user);
            registrationCounter.increment();
            return saved;
        } finally {
            registrationTimer.record(System.nanoTime() - startTime, TimeUnit.NANOSECONDS);
        }
    }
}
