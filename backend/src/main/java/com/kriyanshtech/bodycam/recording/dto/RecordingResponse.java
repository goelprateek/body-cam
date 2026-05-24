package com.kriyanshtech.bodycam.recording.dto;

import java.time.Instant;
import java.util.UUID;

import com.kriyanshtech.bodycam.recording.entity.RecordingRetentionTier;
import com.kriyanshtech.bodycam.recording.entity.RecordingTranscriptStatus;

public record RecordingResponse(
        UUID id,
        UUID sessionId,
        UUID workerId,
        String workerName,
        String referenceNumber,
        String roomName,
        String objectKey,
        String playbackUrl,
        Integer durationSeconds,
        Instant createdAt,
        RecordingRetentionTier retentionTier,
        Instant archiveAfter,
        Instant archivedAt,
        Instant deleteAfter,
        RecordingMetadataResponse metadata,
        RecordingTranscriptStatus transcriptStatus
) {
}
