package com.commerce.orderservice.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class WebhookCreateRequest {

    @NotBlank(message = "Webhook URL is required")
    @Pattern(regexp = "^https?://.+", message = "Webhook URL must start with http:// or https://")
    private String url;

    private List<String> events;
}
