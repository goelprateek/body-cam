package com.kriyanshtech.bodycam.recording.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kriyanshtech.bodycam.config.AppProperties;
import com.kriyanshtech.bodycam.recording.entity.RecordingAsset;
import com.kriyanshtech.bodycam.recording.entity.RecordingTranscript;
import com.kriyanshtech.bodycam.recording.entity.RecordingTranscriptStatus;
import com.kriyanshtech.bodycam.recording.repository.RecordingAssetRepository;
import com.kriyanshtech.bodycam.recording.repository.RecordingTranscriptRepository;
import com.kriyanshtech.bodycam.recording.transcript.ProcessedTranscriptResult;
import com.kriyanshtech.bodycam.recording.transcript.RecordingTranscriptEngine;
import com.kriyanshtech.bodycam.recording.transcript.RecordingTranscriptGenerationResult;
import com.kriyanshtech.bodycam.recording.transcript.TranscriptPostProcessingService;
import com.kriyanshtech.bodycam.recording.transcript.TranscriptRecoveryService;
import com.kriyanshtech.bodycam.recording.transcript.TranscriptSegmentPayload;
import com.kriyanshtech.bodycam.recording.transcript.TranscriptSummaryService;
import com.kriyanshtech.bodycam.session.entity.LiveSession;
import com.kriyanshtech.bodycam.session.repository.LiveSessionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ExtendWith(MockitoExtension.class)
class RecordingTranscriptServiceTest {

    @Mock
    private RecordingAssetRepository recordingAssetRepository;

    @Mock
    private RecordingTranscriptRepository recordingTranscriptRepository;

    @Mock
    private ObjectStorageService objectStorageService;

    @Mock
    private RecordingAudioStorageService recordingAudioStorageService;

    @Mock
    private LiveSessionRepository liveSessionRepository;

    @Mock
    private TranscriptPostProcessingService transcriptPostProcessingService;

    @Mock
    private TranscriptSummaryService transcriptSummaryService;

    @Test
    void processPendingTranscriptsUsesAudioPipelineWhenChunkManifestExists() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID recordingId = UUID.randomUUID();
        UUID transcriptId = UUID.randomUUID();
        LiveSession session = new LiveSession();
        session.setId(sessionId);

        RecordingAsset recording = new RecordingAsset();
        recording.setId(recordingId);
        recording.setSession(session);
        recording.setObjectKey("sessions/%s/audio/raw/%s.wav".formatted(sessionId, recordingId));
        recording.setCreatedAt(Instant.parse("2026-07-15T10:00:00Z"));

        RecordingTranscript transcript = new RecordingTranscript();
        transcript.setId(transcriptId);
        transcript.setRecording(recording);
        transcript.setStatus(RecordingTranscriptStatus.PENDING);
        transcript.setEngine("probe");
        transcript.setRetryCount(0);
        transcript.setCreatedAt(Instant.parse("2026-07-15T10:00:01Z"));
        transcript.setUpdatedAt(Instant.parse("2026-07-15T10:00:01Z"));
        recording.setTranscript(transcript);

        RecordingAudioChunkManifest manifest = new RecordingAudioChunkManifest(
                recordingId,
                sessionId,
                recording.getObjectKey(),
                20,
                List.of(new RecordingAudioChunkManifestEntry(
                        1,
                        "sessions/%s/audio/chunks/%s/chunk-00001.wav".formatted(sessionId, recordingId),
                        0,
                        1000,
                        16000)));

        ProbeTranscriptEngine engine = new ProbeTranscriptEngine();
        RecordingTranscriptService service = new RecordingTranscriptService(
                recordingAssetRepository,
                recordingTranscriptRepository,
                objectStorageService,
                recordingAudioStorageService,
                appProperties(),
                liveSessionRepository,
                transcriptPostProcessingService,
                transcriptSummaryService,
                new TranscriptRecoveryService(),
                transactionManager(),
                List.of(engine));

        when(recordingTranscriptRepository.findFirstByStatusOrderByCreatedAtAsc(RecordingTranscriptStatus.PENDING))
                .thenReturn(Optional.of(transcript))
                .thenReturn(Optional.empty());
        when(recordingTranscriptRepository.findById(transcriptId)).thenReturn(Optional.of(transcript));
        when(recordingTranscriptRepository.save(any(RecordingTranscript.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(recordingAudioStorageService.loadChunkManifest(sessionId, recording.getObjectKey()))
                .thenReturn(Optional.of(manifest));
        when(objectStorageService.download(manifest.chunks().getFirst().objectKey()))
                .thenReturn(new ByteArrayInputStream(new byte[] { 1, 2, 3, 4 }));
        when(transcriptPostProcessingService.punctuate(any(RecordingTranscriptGenerationResult.class)))
                .thenAnswer(invocation -> ((RecordingTranscriptGenerationResult) invocation.getArgument(0)).segments());
        when(transcriptPostProcessingService.finalizeTranscript(any(RecordingTranscriptGenerationResult.class), any()))
                .thenAnswer(invocation -> new ProcessedTranscriptResult(
                        "clear audio",
                        invocation.getArgument(1)));

        int processedCount = service.processPendingTranscripts();

        assertThat(processedCount).isEqualTo(1);
        assertThat(engine.audioGenerateCount).isEqualTo(1);
        assertThat(engine.videoGenerateCount).isZero();
        assertThat(transcript.getStatus()).isEqualTo(RecordingTranscriptStatus.READY);
        assertThat(transcript.getFullText()).isEqualTo("clear audio");
        verify(recordingAudioStorageService).loadChunkManifest(sessionId, recording.getObjectKey());
    }

    private PlatformTransactionManager transactionManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };
    }
    private AppProperties appProperties() {
        return new AppProperties(
                null,
                null,
                null,
                null,
                new AppProperties.Transcript(
                        true,
                        "probe",
                        "ws://localhost:2700",
                        "en-ZA",
                        5000,
                        0,
                        20,
                        new AppProperties.FasterWhisper(
                                "http://localhost:9005/v1/audio/transcriptions",
                                "medium",
                                "transcribe",
                                300),
                        new AppProperties.Summary(false, 4000)));
    }

    private static final class ProbeTranscriptEngine implements RecordingTranscriptEngine {
        private int videoGenerateCount;
        private int audioGenerateCount;

        @Override
        public String key() {
            return "probe";
        }

        @Override
        public RecordingTranscriptGenerationResult generate(Path sourceVideoPath, UUID recordingId, UUID transcriptId) {
            videoGenerateCount++;
            return result();
        }

        @Override
        public RecordingTranscriptGenerationResult generateAudio(Path sourceAudioPath, UUID recordingId, UUID transcriptId) {
            audioGenerateCount++;
            return result();
        }

        private RecordingTranscriptGenerationResult result() {
            return new RecordingTranscriptGenerationResult(
                    "probe",
                    "probe-model",
                    "en-ZA",
                    "clear audio",
                    List.of(new TranscriptSegmentPayload(
                            BigDecimal.ZERO.setScale(2),
                            BigDecimal.ONE.setScale(2),
                            "clear audio",
                            BigDecimal.valueOf(0.95))));
        }
    }
}



