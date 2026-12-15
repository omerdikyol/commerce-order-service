package com.commerce.orderservice.config;

import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import java.math.BigDecimal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
public class DemoSandboxSeeder implements ApplicationRunner {

    public static final String DEMO_USERNAME = "demo";
    public static final String DEMO_EMAIL = "demo@commerce.dev";

    private final UserRepository userRepository;
    private final ProductRepository productRepository;
    private final PasswordEncoder passwordEncoder;
    private final LedgerService ledgerService;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        User demoUser = userRepository.findByUsername(DEMO_USERNAME).orElseGet(() ->
                userRepository.save(User.builder()
                        .username(DEMO_USERNAME)
                        .email(DEMO_EMAIL)
                        .password(passwordEncoder.encode("DemoSandbox123!"))
                        .role(Role.ADMIN)
                        .build())
        );

        ledgerService.topUpWallet(
                demoUser.getId(),
                new BigDecimal("2500.00"),
                "demo-initial-seed-funding",
                "Initial sandbox funding"
        );

        if (productRepository.count() == 0) {
            productRepository.saveAll(List.of(
                    Product.builder().name("Mechanical Keyboard").description("Hot-swap tactile 75%").price(new BigDecimal("149.00")).stockQuantity(40).build(),
                    Product.builder().name("4K Studio Display").description("27-inch IPS USB-C monitor").price(new BigDecimal("599.00")).stockQuantity(15).build(),
                    Product.builder().name("Broadcast Microphone").description("Dynamic XLR/USB-C mic").price(new BigDecimal("199.00")).stockQuantity(25).build(),
                    Product.builder().name("Thunderbolt 4 Dock").description("96W charging hub").price(new BigDecimal("249.00")).stockQuantity(30).build(),
                    Product.builder().name("ANC Headphones").description("Over-ear wireless headphones").price(new BigDecimal("329.00")).stockQuantity(20).build(),
                    Product.builder().name("Flash Sale GPU (Low Stock)").description("Only 2 units — great for testing saga compensation").price(new BigDecimal("799.00")).stockQuantity(2).build()
            ));
            log.info("Seeded demo sandbox user '{}' and 6 catalog products", DEMO_USERNAME);
        }
    }
}
