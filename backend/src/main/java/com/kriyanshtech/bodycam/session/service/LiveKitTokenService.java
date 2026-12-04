package com.kriyanshtech.bodycam.session.service;

import com.kriyanshtech.bodycam.config.AppProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class LiveKitTokenService {
    private static final Logger log = LoggerFactory.getLogger(LiveKitTokenService.class);

    private final AppProperties appProperties;

    public LiveKitTokenService(AppProperties appProperties) {
        this.appProperties = appProperties;
        validateLiveKitSecret();
    }

    public String createJoinToken(String participantName, String roomName, String participantRole) {
        Instant now = Instant.now();
        Instant expiry = now.plus(8, ChronoUnit.HOURS);
        boolean isOperator = "OPERATOR".equals(participantRole);
        boolean canPublish = "WORKER".equals(participantRole) || "BROWSER".equals(participantRole) || isOperator;
        Map<String, Object> videoGrant = new LinkedHashMap<>();
        videoGrant.put("room", roomName);
        videoGrant.put("roomJoin", true);
        videoGrant.put("canPublish", canPublish);
        videoGrant.put("canSubscribe", true);
        videoGrant.put("canPublishData", true);
        if (isOperator) {
            videoGrant.put("canPublishSources", List.of("microphone"));
        }
        log.info(
                "Preparing LiveKit token claims roomName={} participantName={} participantRole={} canPublish={} canPublishSources={} expiresAt={}",
                roomName,
                participantName,
                participantRole,
                canPublish,
                videoGrant.getOrDefault("canPublishSources", "all"),
                expiry
        );

        JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
                .issuer(appProperties.livekit().apiKey())
                .subject(UUID.randomUUID().toString())
                .issueTime(java.util.Date.from(now))
                .expirationTime(java.util.Date.from(expiry))
                .claim("name", participantName)
                .claim("video", videoGrant)
                .build();

        SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claimsSet);

        try {
            signedJwt.sign(new MACSigner(appProperties.livekit().apiSecret().getBytes(StandardCharsets.UTF_8)));
            log.info(
                    "Signed LiveKit token roomName={} participantName={} participantRole={} issuer={}",
                    roomName,
                    participantName,
                    participantRole,
                    appProperties.livekit().apiKey()
            );
            return signedJwt.serialize();
        } catch (JOSEException exception) {
            log.error(
                    "Failed to sign LiveKit token roomName={} participantName={} participantRole={}",
                    roomName,
                    participantName,
                    participantRole,
                    exception
            );
            throw new IllegalStateException("Failed to sign LiveKit token", exception);
        }
    }

    private void validateLiveKitSecret() {
        String apiSecret = appProperties.livekit().apiSecret();
        if (apiSecret == null || apiSecret.length() < 32) {
            throw new IllegalStateException(
                    "LIVEKIT_API_SECRET must be at least 32 characters for HS256 token signing"
            );
        }
    }
}
