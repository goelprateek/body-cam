package com.kriyanshtech.bodycam.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        LiveKit livekit,
        Storage storage,
        RecordingRetention recordingRetention,
        Transcript transcript
) {

    public record Jwt(
            String issuer,
            String secret,
            long accessTokenMinutes
    ) {
    }

    public record LiveKit(
            String url,
            String publicUrl,
            String apiKey,
            String apiSecret
    ) {
    }

    public record Storage(
            String endpoint,
            String publicUrl,
            String region,
            String bucket,
            String accessKey,
            String secretKey
    ) {
    }

    public record RecordingRetention(
            boolean enabled,
            int minimumActiveDays,
            int archivedRetentionDays,
            long schedulerDelayMs
    ) {
    }

    public record Transcript(
            boolean enabled,
            String engine,
            String voskUrl,
            String languageCode,
            long pollDelayMs,
            int maxRetryCount,
            int audioChunkDurationSeconds,
            FasterWhisper fasterWhisper,
            Summary summary
    ) {
    }

    public record FasterWhisper(
            String url,
            String model,
            String task,
            long timeoutSeconds
    ) {
    }

    public record Summary(
            boolean aiEnabled,
            int aiMaxInputChars
    ) {
    }
}
