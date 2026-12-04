package com.kriyanshtech.bodycam.session.service;

import com.kriyanshtech.bodycam.config.AppProperties;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveKitTokenServiceTest {

    private final LiveKitTokenService service = new LiveKitTokenService(
            new AppProperties(
                    new AppProperties.Jwt("issuer", "jwt-secret-key-at-least-32-chars!!", 60),
                    new AppProperties.LiveKit(
                            "ws://localhost:7880",
                            "ws://localhost:7880",
                            "devkey",
                            "livekit-secret-key-at-least-32-characters!!"
                    ),
                    null,
                    null,
                    null
            )
    );

    @Test
    void operatorTokenAllowsMicrophoneOnlyPublishing() throws Exception {
        String token = service.createJoinToken("Operator Console", "session-room", "OPERATOR");
        Map<String, Object> video = SignedJWT.parse(token).getJWTClaimsSet().getJSONObjectClaim("video");

        assertEquals("session-room", video.get("room"));
        assertEquals(Boolean.TRUE, video.get("roomJoin"));
        assertEquals(Boolean.TRUE, video.get("canPublish"));
        assertEquals(Boolean.TRUE, video.get("canSubscribe"));
        assertEquals(List.of("microphone"), video.get("canPublishSources"));
    }

    @Test
    void workerAndBrowserTokensAllowFullPublishingWithoutSourceRestriction() throws Exception {
        for (String role : List.of("WORKER", "BROWSER")) {
            String token = service.createJoinToken("Field Unit", "session-room", role);
            Map<String, Object> video = SignedJWT.parse(token).getJWTClaimsSet().getJSONObjectClaim("video");

            assertTrue((Boolean) video.get("canPublish"));
            assertTrue((Boolean) video.get("canSubscribe"));
            assertNull(video.get("canPublishSources"));
        }
    }

    @Test
    void viewerTokenRemainsSubscribeOnly() throws Exception {
        String token = service.createJoinToken("Observer", "session-room", "VIEWER");
        Map<String, Object> video = SignedJWT.parse(token).getJWTClaimsSet().getJSONObjectClaim("video");

        assertFalse((Boolean) video.get("canPublish"));
        assertTrue((Boolean) video.get("canSubscribe"));
        assertNull(video.get("canPublishSources"));
    }
}
