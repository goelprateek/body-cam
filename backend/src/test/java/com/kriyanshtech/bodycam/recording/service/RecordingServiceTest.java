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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyanshtech.bodycam.common.CreatedAtUuidCursorCodec;
import com.kriyanshtech.bodycam.recording.entity.RecordingAsset;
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
                            3);
                });
        when(recordingAssetRepository.save(any(RecordingAsset.class))).thenAnswer(invocation -> invocation.getArgument(0));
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
