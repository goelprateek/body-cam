package com.kriyanshtech.bodycam.recording.service;

public record RecordingAudioChunkManifestEntry(
        int chunkIndex,
        String objectKey,
        long startOffsetMs,
        long durationMs,
        long frameCount) {
}
