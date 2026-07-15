package com.kriyanshtech.bodycam.recording.service;

import java.util.List;
import java.util.UUID;

public record RecordingAudioChunkManifest(
        UUID recordingId,
        UUID sessionId,
        String rawObjectKey,
        int chunkDurationSeconds,
        List<RecordingAudioChunkManifestEntry> chunks) {
}
