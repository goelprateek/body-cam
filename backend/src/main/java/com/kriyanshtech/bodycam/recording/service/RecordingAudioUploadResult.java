package com.kriyanshtech.bodycam.recording.service;

public record RecordingAudioUploadResult(
        String rawObjectKey,
        String chunkManifestKey,
        int chunkCount,
        long durationMs) {
}
