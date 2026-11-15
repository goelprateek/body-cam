package com.kriyanshtech.bodycam.recording.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyanshtech.bodycam.config.AppProperties;
import com.kriyanshtech.bodycam.recording.transcript.RecordingTranscriptAudioExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class RecordingAudioStorageService {
    private static final Logger log = LoggerFactory.getLogger(RecordingAudioStorageService.class);
    private static final int DEFAULT_CHUNK_DURATION_SECONDS = 60;

    private final ObjectStorageService objectStorageService;
    private final RecordingTranscriptAudioExtractor audioExtractor;
    private final ObjectMapper objectMapper;
    private final AppProperties appProperties;

    public RecordingAudioStorageService(
            ObjectStorageService objectStorageService,
            RecordingTranscriptAudioExtractor audioExtractor,
            ObjectMapper objectMapper,
            AppProperties appProperties) {
        this.objectStorageService = objectStorageService;
        this.audioExtractor = audioExtractor;
        this.objectMapper = objectMapper;
        this.appProperties = appProperties;
    }

    public RecordingAudioUploadResult storeUploadedAudio(UUID sessionId, UUID recordingId, MultipartFile file) {
        Path sourcePath = null;
        Path normalizedWavPath = null;
        try {
            sourcePath = Files.createTempFile("bodycam-audio-upload-" + recordingId, extensionFor(file));
            try (InputStream inputStream = file.getInputStream()) {
                Files.copy(inputStream, sourcePath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            String rawObjectKey = rawObjectKey(sessionId, recordingId.toString(), extensionFor(file));
            log.info(
                    "Uploading raw audio source sessionId={} recordingId={} objectKey={} originalFilename={} sizeBytes={}",
                    sessionId,
                    recordingId,
                    rawObjectKey,
                    file.getOriginalFilename(),
                    file.getSize());
            try (InputStream inputStream = Files.newInputStream(sourcePath)) {
                objectStorageService.upload(
                        rawObjectKey,
                        inputStream,
                        Files.size(sourcePath),
                        contentType(file));
            }

            normalizedWavPath = audioExtractor.extractMonoPcmAudio(sourcePath, recordingId).wavPath();
            RecordingAudioChunkManifest manifest = splitNormalizedWav(sessionId, recordingId.toString(), rawObjectKey,
                    normalizedWavPath);
            String manifestKey = manifestKey(sessionId, storageIdFromRawObjectKey(rawObjectKey));
            byte[] manifestBytes = objectMapper.writeValueAsBytes(manifest);
            objectStorageService.upload(
                    manifestKey,
                    new ByteArrayInputStream(manifestBytes),
                    manifestBytes.length,
                    "application/json");

            log.info(
                    "Stored chunked audio sessionId={} recordingId={} rawObjectKey={} chunkManifestKey={} chunkCount={}",
                    sessionId,
                    recordingId,
                    rawObjectKey,
                    manifestKey,
                    manifest.chunks().size());
            return new RecordingAudioUploadResult(rawObjectKey, manifestKey, manifest.chunks().size(),
                    totalDurationMs(manifest));
        } catch (Exception exception) {
            log.error("Failed to store chunked audio sessionId={} recordingId={}", sessionId, recordingId, exception);
            throw new IllegalStateException("Failed to store uploaded audio", exception);
        } finally {
            deleteIfExists(normalizedWavPath);
            deleteIfExists(sourcePath);
        }
    }

    public Optional<RecordingAudioChunkManifest> loadChunkManifest(UUID sessionId, String rawObjectKey) {
        String manifestKey = manifestKey(sessionId, storageIdFromRawObjectKey(rawObjectKey));
        if (!objectStorageService.exists(manifestKey)) {
            return Optional.empty();
        }

        try (InputStream inputStream = objectStorageService.download(manifestKey)) {
            return Optional.of(objectMapper.readValue(inputStream, RecordingAudioChunkManifest.class));
        } catch (Exception exception) {
            log.warn("Failed to load chunk manifest sessionId={} rawObjectKey={} key={}", sessionId, rawObjectKey,
                    manifestKey, exception);
            throw new IllegalStateException("Failed to load uploaded audio chunk manifest", exception);
        }
    }

    private RecordingAudioChunkManifest splitNormalizedWav(
            UUID sessionId,
            String recordingStorageId,
            String rawObjectKey,
            Path normalizedWavPath) throws Exception {
        List<RecordingAudioChunkManifestEntry> chunks = new ArrayList<>();
        try (var audioInputStream = javax.sound.sampled.AudioSystem.getAudioInputStream(normalizedWavPath.toFile())) {
            javax.sound.sampled.AudioFormat audioFormat = audioInputStream.getFormat();
            int frameSize = audioFormat.getFrameSize();
            if (frameSize <= 0 || audioFormat.getSampleRate() <= 0) {
                throw new IllegalStateException("Unable to split normalized audio because the format is invalid");
            }

            long framesPerChunk = Math.max(1L, Math.round(audioFormat.getSampleRate() * chunkDurationSeconds()));
            long offsetFrames = 0L;
            int chunkIndex = 1;
            byte[] buffer = new byte[Math.toIntExact(Math.min(Integer.MAX_VALUE, framesPerChunk * frameSize))];
            while (true) {
                int bytesRead = readChunkBytes(audioInputStream, buffer, buffer.length);
                if (bytesRead <= 0) {
                    break;
                }

                long frameCount = bytesRead / frameSize;
                long startOffsetMs = Math.round((offsetFrames * 1000.0d) / audioFormat.getSampleRate());
                long durationMs = Math.round((frameCount * 1000.0d) / audioFormat.getSampleRate());
                Path chunkPath = Files.createTempFile("bodycam-audio-chunk-" + recordingStorageId + "-" + chunkIndex,
                        ".wav");
                try (var chunkInputStream = new javax.sound.sampled.AudioInputStream(
                        new ByteArrayInputStream(buffer, 0, bytesRead),
                        audioFormat,
                        frameCount)) {
                    javax.sound.sampled.AudioSystem.write(
                            chunkInputStream,
                            javax.sound.sampled.AudioFileFormat.Type.WAVE,
                            chunkPath.toFile());
                }

                String chunkObjectKey = chunkObjectKey(sessionId, recordingStorageId, chunkIndex);
                try (InputStream chunkStream = Files.newInputStream(chunkPath)) {
                    objectStorageService.upload(
                            chunkObjectKey,
                            chunkStream,
                            Files.size(chunkPath),
                            "audio/wav");
                }
                chunks.add(new RecordingAudioChunkManifestEntry(
                        chunkIndex,
                        chunkObjectKey,
                        startOffsetMs,
                        durationMs,
                        frameCount));
                offsetFrames += frameCount;
                deleteIfExists(chunkPath);
                chunkIndex++;
            }
        }

        if (chunks.isEmpty()) {
            throw new IllegalStateException("Unable to split uploaded audio into chunks");
        }

        return new RecordingAudioChunkManifest(
                UUID.fromString(recordingStorageId),
                sessionId,
                rawObjectKey,
                chunkDurationSeconds(),
                chunks);
    }

    private long totalDurationMs(RecordingAudioChunkManifest manifest) {
        return manifest.chunks().stream()
                .mapToLong(mapToLong -> mapToLong.durationMs())
                .sum();
    }

    private int chunkDurationSeconds() {
        if (appProperties == null || appProperties.transcript() == null) {
            return DEFAULT_CHUNK_DURATION_SECONDS;
        }
        int configured = appProperties.transcript().audioChunkDurationSeconds();
        return configured > 0 ? configured : DEFAULT_CHUNK_DURATION_SECONDS;
    }

    private int readChunkBytes(InputStream inputStream, byte[] buffer, int limit) throws IOException {
        int total = 0;
        while (total < limit) {
            int read = inputStream.read(buffer, total, limit - total);
            if (read < 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    private String rawObjectKey(UUID sessionId, String recordingStorageId, String extension) {
        return "sessions/%s/audio/raw/%s%s".formatted(sessionId, recordingStorageId, extension);
    }

    private String chunkObjectKey(UUID sessionId, String recordingStorageId, int chunkIndex) {
        return "sessions/%s/audio/chunks/%s/chunk-%05d.wav".formatted(sessionId, recordingStorageId, chunkIndex);
    }

    private String manifestKey(UUID sessionId, String recordingStorageId) {
        return "sessions/%s/audio/chunks/%s/manifest.json".formatted(sessionId, recordingStorageId);
    }

    private String storageIdFromRawObjectKey(String rawObjectKey) {
        if (rawObjectKey == null || rawObjectKey.isBlank()) {
            throw new IllegalArgumentException("Raw audio object key is required");
        }
        int slashIndex = rawObjectKey.lastIndexOf('/');
        String fileName = slashIndex >= 0 ? rawObjectKey.substring(slashIndex + 1) : rawObjectKey;
        int dotIndex = fileName.lastIndexOf('.');
        return dotIndex >= 0 ? fileName.substring(0, dotIndex) : fileName;
    }

    private String extensionFor(MultipartFile file) {
        String filename = file.getOriginalFilename();
        if (filename != null && !filename.isBlank()) {
            int dotIndex = filename.lastIndexOf('.');
            if (dotIndex >= 0) {
                return filename.substring(dotIndex);
            }
        }
        String contentType = contentType(file);
        if ("audio/mpeg".equals(contentType) || "audio/mp3".equals(contentType)) {
            return ".mp3";
        }
        if ("audio/mp4".equals(contentType) || "audio/x-m4a".equals(contentType)) {
            return ".m4a";
        }
        if ("audio/aac".equals(contentType)) {
            return ".aac";
        }
        if ("audio/wav".equals(contentType) || "audio/x-wav".equals(contentType) || "audio/wave".equals(contentType)) {
            return ".wav";
        }
        if ("audio/webm".equals(contentType)) {
            return ".webm";
        }
        if ("audio/ogg".equals(contentType)) {
            return ".ogg";
        }
        if ("audio/opus".equals(contentType)) {
            return ".opus";
        }
        if ("audio/flac".equals(contentType) || "audio/x-flac".equals(contentType)) {
            return ".flac";
        }
        return ".bin";
    }

    private String contentType(MultipartFile file) {
        String contentType = file.getContentType();
        if (contentType == null || contentType.isBlank()) {
            return "application/octet-stream";
        }
        return contentType.trim().toLowerCase(Locale.ROOT);
    }

    private void deleteIfExists(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            log.warn("Failed to delete temporary audio file {}", path, exception);
        }
    }
}
