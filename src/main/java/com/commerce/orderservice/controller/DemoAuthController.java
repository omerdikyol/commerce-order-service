package com.commerce.orderservice.controller;

import com.commerce.orderservice.config.DemoSandboxSeeder;
import com.commerce.orderservice.dto.auth.AuthResponse;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
@Tag(name = "Authentication", description = "Sandbox demo authentication")
public class DemoAuthController {

    private final UserRepository userRepository;
    private final AuthService authService;

    @PostMapping("/demo")
    @Operation(summary = "One-click login as the seeded sandbox admin merchant (enabled only when APP_DEMO_ENABLED=true)")
    public ResponseEntity<AuthResponse> loginDemo() {
        User demo = userRepository.findByUsername(DemoSandboxSeeder.DEMO_USERNAME)
                .orElseThrow(() -> new ResourceNotFoundException("Demo sandbox user is not seeded"));
        return ResponseEntity.ok(authService.issueTokensForUser(demo));
    }
}
