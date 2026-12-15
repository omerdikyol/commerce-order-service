package com.commerce.orderservice.webhook.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class WebhookSigningService {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private final SecureRandom secureRandom = new SecureRandom();

    public String generateSecret() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return "whsec_" + HexFormat.of().formatHex(bytes);
    }

    public String signHeader(String payload, String secret, Instant timestamp) {
        long epochSeconds = timestamp.getEpochSecond();
        String signedPayload = epochSeconds + "." + payload;
        String macHex = computeHmacHex(signedPayload, secret);
        return "t=" + epochSeconds + ",v1=" + macHex;
    }

    public boolean verifyHeader(String payload, String signatureHeader, String secret, long toleranceSeconds) {
        if (signatureHeader == null || secret == null) {
            return false;
        }
        Long timestamp = null;
        String providedSig = null;
        for (String part : signatureHeader.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2) {
                if ("t".equals(kv[0])) {
                    timestamp = Long.parseLong(kv[1]);
                } else if ("v1".equals(kv[0])) {
                    providedSig = kv[1];
                }
            }
        }
        if (timestamp == null || providedSig == null) {
            return false;
        }
        long age = Math.abs(Instant.now().getEpochSecond() - timestamp);
        if (age > toleranceSeconds) {
            return false;
        }
        String expected = computeHmacHex(timestamp + "." + payload, secret);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSig.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String computeHmacHex(String data, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}
