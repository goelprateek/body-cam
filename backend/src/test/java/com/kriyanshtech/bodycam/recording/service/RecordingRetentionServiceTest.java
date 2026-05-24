package com.kriyanshtech.bodycam.recording.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.kriyanshtech.bodycam.config.AppProperties;
import com.kriyanshtech.bodycam.recording.entity.RecordingAsset;
import com.kriyanshtech.bodycam.recording.entity.RecordingRetentionTier;
import com.kriyanshtech.bodycam.recording.repository.RecordingAssetRepository;

@ExtendWith(MockitoExtension.class)
class RecordingRetentionServiceTest {

    @Mock
    private RecordingAssetRepository recordingAssetRepository;

    @Mock
    private ObjectStorageService objectStorageService;

    @InjectMocks
    private RecordingRetentionService recordingRetentionService;

    @Test
    void applyPolicyForNewRecordingSetsArchiveAndDeleteWindows() {
        recordingRetentionService = new RecordingRetentionService(properties(true), recordingAssetRepository, objectStorageService);
        RecordingAsset asset = new RecordingAsset();
        Instant createdAt = Instant.parse("2026-05-24T10:15:30Z");

        recordingRetentionService.applyPolicyForNewRecording(asset, createdAt);

        assertThat(asset.getRetentionTier()).isEqualTo(RecordingRetentionTier.ACTIVE);
        assertThat(asset.getArchiveAfter()).isEqualTo(Instant.parse("2026-06-23T10:15:30Z"));
        assertThat(asset.getDeleteAfter()).isEqualTo(Instant.parse("2027-06-23T10:15:30Z"));
        assertThat(asset.getArchivedAt()).isNull();
    }

    @Test
    void processRetentionPolicyArchivesAndPurgesEligibleRecordings() {
        recordingRetentionService = new RecordingRetentionService(properties(true), recordingAssetRepository, objectStorageService);
        RecordingAsset archivable = recordingWithObjectKey("sessions/a/clip.mp4");
        archivable.setRetentionTier(RecordingRetentionTier.ACTIVE);
        RecordingAsset purgeable = recordingWithObjectKey("sessions/b/clip.mp4");
        purgeable.setRetentionTier(RecordingRetentionTier.ARCHIVED);

        when(recordingAssetRepository.findEligibleForArchival(any())).thenReturn(List.of(archivable));
        when(recordingAssetRepository.findEligibleForPurge(any())).thenReturn(List.of(purgeable));

        RecordingRetentionService.RetentionProcessingResult result = recordingRetentionService.processRetentionPolicy();

        assertThat(result.archivedCount()).isEqualTo(1);
        assertThat(result.purgedCount()).isEqualTo(1);
        assertThat(archivable.getRetentionTier()).isEqualTo(RecordingRetentionTier.ARCHIVED);
        assertThat(archivable.getArchivedAt()).isNotNull();
        verify(objectStorageService).delete("sessions/b/clip.mp4");
        verify(recordingAssetRepository).delete(purgeable);
    }

    @Test
    void processRetentionPolicySkipsWhenDisabled() {
        recordingRetentionService = new RecordingRetentionService(properties(false), recordingAssetRepository, objectStorageService);

        RecordingRetentionService.RetentionProcessingResult result = recordingRetentionService.processRetentionPolicy();

        assertThat(result.archivedCount()).isZero();
        assertThat(result.purgedCount()).isZero();
        verify(recordingAssetRepository, never()).findEligibleForArchival(any());
        verify(recordingAssetRepository, never()).findEligibleForPurge(any());
    }

    @Test
    void processRetentionPolicySavesArchivedRecordings() {
        recordingRetentionService = new RecordingRetentionService(properties(true), recordingAssetRepository, objectStorageService);
        RecordingAsset archivable = recordingWithObjectKey("sessions/c/clip.mp4");
        archivable.setRetentionTier(RecordingRetentionTier.ACTIVE);
        when(recordingAssetRepository.findEligibleForArchival(any())).thenReturn(List.of(archivable));
        when(recordingAssetRepository.findEligibleForPurge(any())).thenReturn(List.of());

        recordingRetentionService.processRetentionPolicy();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RecordingAsset>> saveAllCaptor = ArgumentCaptor.forClass(List.class);
        verify(recordingAssetRepository).saveAll(saveAllCaptor.capture());
        assertThat(saveAllCaptor.getValue()).containsExactly(archivable);
    }

    private AppProperties properties(boolean enabled) {
        return new AppProperties(
                null,
                null,
                null,
                new AppProperties.RecordingRetention(enabled, 30, 365, 21600000L),
                null);
    }

    private RecordingAsset recordingWithObjectKey(String objectKey) {
        RecordingAsset asset = new RecordingAsset();
        asset.setId(UUID.randomUUID());
        asset.setObjectKey(objectKey);
        return asset;
    }
}
