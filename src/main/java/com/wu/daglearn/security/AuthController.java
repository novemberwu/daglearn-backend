package com.wu.daglearn.security;

import com.wu.daglearn.model.User;
import com.wu.daglearn.repository.UserRepository;
import com.wu.daglearn.security.dto.AuthResponse;
import com.wu.daglearn.security.dto.LoginRequest;
import com.wu.daglearn.security.dto.RegisterRequest;
import com.wu.daglearn.service.UserService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final JwtEncoder encoder;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final UserService userService;
    private final Counter loginCounter;

    @Value("${app.security.jwt.issuer}")
    private String jwtIssuer;

    public AuthController(JwtEncoder encoder, UserRepository userRepository, 
                          PasswordEncoder passwordEncoder, UserService userService, 
                          MeterRegistry meterRegistry) {
        this.encoder = encoder;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.userService = userService;
        this.loginCounter = meterRegistry.counter("daglearn_user_logins_total");
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody RegisterRequest registerRequest) {
        log.info("Registration attempt for email: {}", registerRequest.getEmail());

        if (userRepository.findById(registerRequest.getEmail()).isPresent()) {
            return ResponseEntity.status(400).body(java.util.Map.of("error", "Email already in use"));
        }

        User user = new User(registerRequest.getEmail(), registerRequest.getUsername(), registerRequest.getEmail());
        user.setPassword(registerRequest.getPassword());

        User savedUser = userService.registerUser(user);

        return ResponseEntity.ok(java.util.Map.of(
                "id", savedUser.getId(),
                "username", savedUser.getUsername(),
                "email", savedUser.getEmail()
        ));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest loginRequest) {
        log.info("Login attempt for email: {}", loginRequest.getEmail());
        
        // Try to find by ID (which we set as email in DataLoader)
        User user = userRepository.findById(loginRequest.getEmail())
                .orElse(null);

        if (user == null) {
            // Fallback: search all users for matching email field (if ID is different)
            user = userRepository.findAll().stream()
                    .filter(u -> loginRequest.getEmail().equalsIgnoreCase(u.getEmail()))
                    .findFirst()
                    .orElse(null);
        }

        if (user == null) {
            log.info("User not found: {}", loginRequest.getEmail());
            return ResponseEntity.status(401).body(java.util.Map.of("error", "Invalid credentials"));
        }

        if (!passwordEncoder.matches(loginRequest.getPassword(), user.getPassword())) {
            log.info("Password mismatch for user: {}", loginRequest.getEmail());
            return ResponseEntity.status(401).body(java.util.Map.of("error", "Invalid credentials"));
        }

        log.info("Login successful for user: {}", loginRequest.getEmail());
        loginCounter.increment();
        Instant now = Instant.now();
        long expiry = 3600L; // 1 hour

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtIssuer)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(expiry))
                .subject(user.getId())
                .claim("scope", "topic:read")
                .build();

        String token = this.encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();

        return ResponseEntity.ok(new AuthResponse(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                token
        ));
    }
}
