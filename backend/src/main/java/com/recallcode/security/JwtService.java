package com.recallcode.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final Pattern CLAIMS = Pattern.compile("\\\"sub\\\":\\\"([0-9a-fA-F-]{36})\\\".*?\\\"exp\\\":(\\d+).*?\\\"iss\\\":\\\"recallcode\\\"");
    private final byte[] secret;
    private final long ttl;

    public JwtService(@Value("${app.jwt-secret}") String secret, @Value("${app.access-ttl-seconds:900}") long ttl) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        if (this.secret.length < 32) throw new IllegalStateException("JWT_SECRET must be at least 32 bytes");
        this.ttl = ttl;
    }

    public String issue(UUID userId) {
        long now = Instant.now().getEpochSecond();
        String header = B64.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = B64.encodeToString(("{\"sub\":\"" + userId + "\",\"iat\":" + now + ",\"exp\":" + (now + ttl) + ",\"iss\":\"recallcode\"}").getBytes(StandardCharsets.UTF_8));
        String signing = header + "." + payload;
        return signing + "." + B64.encodeToString(sign(signing));
    }

    public UUID verify(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3 || !"{\"alg\":\"HS256\",\"typ\":\"JWT\"}".equals(new String(DECODER.decode(parts[0]), StandardCharsets.UTF_8))) return null;
            byte[] expected = sign(parts[0] + "." + parts[1]);
            if (!MessageDigest.isEqual(expected, DECODER.decode(parts[2]))) return null;
            String claims = new String(DECODER.decode(parts[1]), StandardCharsets.UTF_8);
            Matcher matcher = CLAIMS.matcher(claims);
            if (!matcher.find() || Long.parseLong(matcher.group(2)) <= Instant.now().getEpochSecond()) return null;
            return UUID.fromString(matcher.group(1));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private byte[] sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to sign access token", exception);
        }
    }
}
