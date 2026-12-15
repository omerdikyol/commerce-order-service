package com.commerce.orderservice.config;

import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates the admin that {@code make demo} logs in as. There is no API that grants ADMIN.
 * Funding and products are created by scripts/demo.py through the public API.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
public class DemoSandboxSeeder implements ApplicationRunner {

    private static final String DEMO_USERNAME = "demo";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String adminPassword;

    public DemoSandboxSeeder(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${app.demo.admin-password}") String adminPassword
    ) {
        if (adminPassword.isBlank()) {
            throw new IllegalArgumentException("app.demo.admin-password must not be blank");
        }
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminPassword = adminPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (userRepository.findByUsername(DEMO_USERNAME).isPresent()) {
            return;
        }
        userRepository.save(User.builder()
                .username(DEMO_USERNAME)
                .email("demo@example.com")
                .password(passwordEncoder.encode(adminPassword))
                .role(Role.ADMIN)
                .build());
        log.info("Created demo admin '{}'", DEMO_USERNAME);
    }
}
