package com.kriyanshtech.bodycam.recording.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import tools.jackson.databind.ObjectMapper;
import com.kriyanshtech.bodycam.common.CreatedAtUuidCursorCodec;
import com.kriyanshtech.bodycam.recording.entity.RecordingAsset;
import com.kriyanshtech.bodycam.recording.entity.RecordingMetadata;
import com.kriyanshtech.bodycam.recording.repository.RecordingAssetRepository;
import com.kriyanshtech.bodycam.recording.repository.RecordingMetadataRepository;
import com.kriyanshtech.bodycam.session.entity.LiveSession;
import com.kriyanshtech.bodycam.session.repository.LiveSessionRepository;

@ExtendWith(MockitoExtension.class)
class RecordingServiceTest {

    @Mock
    private RecordingAssetRepository recordingAssetRepository;

    @Mock
    private RecordingMetadataRepository recordingMetadataRepository;

    @Mock
    private LiveSessionRepository liveSessionRepository;

    @Mock
    private ObjectStorageService objectStorageService;

    @Mock
    private RecordingAudioStorageService recordingAudioStorageService;

    @Mock
    private RecordingRetentionService recordingRetentionService;

    @Mock
    private CreatedAtUuidCursorCodec cursorCodec;

    @InjectMocks
    private RecordingService recordingService;

    @Test
    void uploadAudioRecordingStoresFileUnderAudioPrefix() {
        UUID sessionId = UUID.randomUUID();
        LiveSession session = session(sessionId);
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "evidence.wav",
                "audio/wav",
                new byte[] { 1, 2, 3, 4 });

        when(liveSessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
        when(recordingAudioStorageService.storeUploadedAudio(any(UUID.class), any(UUID.class), any()))
                .thenAnswer(invocation -> {
                    UUID storageId = invocation.getArgument(1);
                    return new RecordingAudioUploadResult(
                            "sessions/%s/audio/raw/%s.wav".formatted(sessionId, storageId),
                            "sessions/%s/audio/chunks/%s/manifest.json".formatted(sessionId, storageId),
                            3,
                            25_000L);
                });
        when(recordingAssetRepository.save(any(RecordingAsset.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(recordingMetadataRepository.save(any(RecordingMetadata.class))).thenAnswer(invocation -> invocation.getArgument(0));
        recordingService = new RecordingService(
                recordingAssetRepository,
                recordingMetadataRepository,
                liveSessionRepository,
                objectStorageService,
                recordingAudioStorageService,
                recordingRetentionService,
                cursorCodec,
                new ObjectMapper());

        var response = recordingService.uploadAudioRecording(sessionId, 25, null, file);

        ArgumentCaptor<UUID> storageIdCaptor = ArgumentCaptor.forClass(UUID.class);
        verify(recordingAudioStorageService).storeUploadedAudio(eq(sessionId), storageIdCaptor.capture(), eq(file));
        assertThat(response.id()).isEqualTo(storageIdCaptor.getValue());
        assertThat(response.objectKey()).startsWith("sessions/" + sessionId + "/audio/raw/" + response.id());
        assertThat(response.durationSeconds()).isEqualTo(25);
        assertThat(response.metadata()).isNotNull();
        assertThat(response.metadata().segmentSequence()).isZero();
        assertThat(response.metadata().sessionElapsedStartMs()).isZero();
        assertThat(response.metadata().sessionElapsedEndMs()).isEqualTo(25_000L);
    }

    @Test
    void uploadAudioRecordingRejectsNonAudioFiles() {
        UUID sessionId = UUID.randomUUID();
        LiveSession session = session(sessionId);
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "evidence.mp4",
                "video/mp4",
                new byte[] { 1, 2, 3, 4 });

        when(liveSessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
        recordingService = new RecordingService(
                recordingAssetRepository,
                recordingMetadataRepository,
                liveSessionRepository,
                objectStorageService,
                recordingAudioStorageService,
                recordingRetentionService,
                cursorCodec,
                new ObjectMapper());

        assertThatThrownBy(() -> recordingService.uploadAudioRecording(sessionId, 25, null, file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Audio upload only accepts supported audio files");
        verifyNoInteractions(objectStorageService);
    }


    @Test
    void sessionTimelineInfersTimingForAudioUploadWithoutMetadata() {
        UUID sessionId = UUID.randomUUID();
        UUID recordingId = UUID.randomUUID();
        LiveSession session = session(sessionId);
        session.setEndedAt(Instant.parse("2026-06-13T10:27:29Z"));

        RecordingAsset recording = new RecordingAsset();
        recording.setId(recordingId);
        recording.setSession(session);
        recording.setObjectKey("sessions/%s/audio/raw/%s.aac".formatted(sessionId, recordingId));
        recording.setDurationSeconds(719);
        recording.setCreatedAt(Instant.parse("2026-06-13T10:15:30Z"));
        recording.setActive(true);

        when(liveSessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
        when(recordingAssetRepository.findActiveBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(java.util.List.of(recording));
        when(objectStorageService.presignedPlaybackUrl(recording.getObjectKey(), 300))
                .thenReturn("http://minio/playback/audio.aac");
        recordingService = new RecordingService(
                recordingAssetRepository,
                recordingMetadataRepository,
                liveSessionRepository,
                objectStorageService,
                recordingAudioStorageService,
                recordingRetentionService,
                cursorCodec,
                new ObjectMapper());

        var timeline = recordingService.sessionTimeline(sessionId);

        assertThat(timeline.integrityStatus().name()).isEqualTo("COMPLETE");
        assertThat(timeline.segmentsMissingTimingCount()).isZero();
        assertThat(timeline.gaps()).isEmpty();
        assertThat(timeline.totalDurationMs()).isEqualTo(719_000L);
        assertThat(timeline.segments()).hasSize(1);
        assertThat(timeline.segments().getFirst().segmentSequence()).isZero();
        assertThat(timeline.segments().getFirst().sessionElapsedStartMs()).isZero();
        assertThat(timeline.segments().getFirst().sessionElapsedEndMs()).isEqualTo(719_000L);
    }

    @Test
    void sessionTimelineDoesNotInferTimingForVideoUploadWithoutMetadata() {
        UUID sessionId = UUID.randomUUID();
        UUID recordingId = UUID.randomUUID();
        LiveSession session = session(sessionId);
        session.setEndedAt(Instant.parse("2026-06-13T10:27:29Z"));

        RecordingAsset recording = new RecordingAsset();
        recording.setId(recordingId);
        recording.setSession(session);
        recording.setObjectKey("sessions/%s/recordings/%s.mp4".formatted(sessionId, recordingId));
        recording.setDurationSeconds(30);
        recording.setCreatedAt(Instant.parse("2026-06-13T10:15:30Z"));
        recording.setActive(true);

        when(liveSessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
        when(recordingAssetRepository.findActiveBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(java.util.List.of(recording));
        when(objectStorageService.presignedPlaybackUrl(recording.getObjectKey(), 300))
                .thenReturn("http://minio/playback/video.mp4");
        recordingService = new RecordingService(
                recordingAssetRepository,
                recordingMetadataRepository,
                liveSessionRepository,
                objectStorageService,
                recordingAudioStorageService,
                recordingRetentionService,
                cursorCodec,
                new ObjectMapper());

        var timeline = recordingService.sessionTimeline(sessionId);

        assertThat(timeline.integrityStatus().name()).isEqualTo("PARTIAL");
        assertThat(timeline.segmentsMissingTimingCount()).isEqualTo(1);
        assertThat(timeline.gaps()).hasSize(1);
        assertThat(timeline.segments()).hasSize(1);
        assertThat(timeline.segments().getFirst().segmentSequence()).isNull();
        assertThat(timeline.segments().getFirst().sessionElapsedStartMs()).isNull();
        assertThat(timeline.segments().getFirst().sessionElapsedEndMs()).isNull();
        assertThat(timeline.segments().getFirst().metadata()).isNull();
    }

    @Test
    void sessionTimelineIncludesCaptureModeAndBaselineSensorPayload() {
        UUID sessionId = UUID.randomUUID();
        UUID recordingId = UUID.randomUUID();
        LiveSession session = session(sessionId);
        session.setEndedAt(Instant.parse("2026-06-13T10:27:29Z"));

        ObjectMapper mapper = new ObjectMapper();
        var sensorPayload = mapper.createObjectNode();
        sensorPayload.put("captureMode", "low_light_boost");
        sensorPayload.put("lowLightStrategy", "exposure_compensation");
        sensorPayload.put("lightingScenario", "night");
        var deviceBaseline = sensorPayload.putObject("deviceBaseline");
        deviceBaseline.put("manufacturer", "TestOEM");
        deviceBaseline.put("model", "BodyCam-X1");
        deviceBaseline.put("hardwareLevel", "FULL");

        RecordingMetadata metadata = new RecordingMetadata();
        metadata.setRecordingId(recordingId);
        metadata.setSegmentSequence(0);
        metadata.setSessionElapsedStartMs(0L);
        metadata.setSessionElapsedEndMs(10_000L);
        metadata.setCameraFacing("BACK");
        metadata.setSensorPayload(sensorPayload);

        RecordingAsset recording = new RecordingAsset();
        recording.setId(recordingId);
        recording.setSession(session);
        recording.setObjectKey("sessions/%s/%s.mp4".formatted(sessionId, recordingId));
        recording.setDurationSeconds(10);
        recording.setCreatedAt(Instant.parse("2026-06-13T10:15:30Z"));
        recording.setActive(true);
        recording.setMetadata(metadata);

        when(liveSessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
        when(recordingAssetRepository.findActiveBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(java.util.List.of(recording));
        when(objectStorageService.presignedPlaybackUrl(recording.getObjectKey(), 300))
                .thenReturn("http://rustfs/playback/video.mp4");
        recordingService = new RecordingService(
                recordingAssetRepository,
                recordingMetadataRepository,
                liveSessionRepository,
                objectStorageService,
                recordingAudioStorageService,
                recordingRetentionService,
                cursorCodec,
                mapper);

        var timeline = recordingService.sessionTimeline(sessionId);

        assertThat(timeline.segments()).hasSize(1);
        var segmentMetadata = timeline.segments().getFirst().metadata();
        assertThat(segmentMetadata).isNotNull();
        assertThat(segmentMetadata.cameraFacing()).isEqualTo("BACK");
        assertThat(segmentMetadata.sensorPayload().path("captureMode").asText()).isEqualTo("low_light_boost");
        assertThat(segmentMetadata.sensorPayload().path("lowLightStrategy").asText()).isEqualTo("exposure_compensation");
        assertThat(segmentMetadata.sensorPayload().path("lightingScenario").asText()).isEqualTo("night");
        assertThat(segmentMetadata.sensorPayload().path("deviceBaseline").path("model").asText()).isEqualTo("BodyCam-X1");
    }

    private LiveSession session(UUID sessionId) {
        LiveSession session = new LiveSession();
        session.setId(sessionId);
        session.setWorkerId(UUID.randomUUID());
        session.setWorkerName("Officer Demo");
        session.setReferenceNumber("REF-1");
        session.setRoomName("room-1");
        session.setCreatedAt(Instant.parse("2026-06-13T10:15:30Z"));
        session.setStartedAt(Instant.parse("2026-06-13T10:15:30Z"));
        return session;
    }
}
