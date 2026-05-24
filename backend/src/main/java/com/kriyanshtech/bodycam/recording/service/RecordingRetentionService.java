package com.kriyanshtech.bodycam.recording.service;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.kriyanshtech.bodycam.config.AppProperties;
import com.kriyanshtech.bodycam.recording.entity.RecordingAsset;
import com.kriyanshtech.bodycam.recording.entity.RecordingRetentionTier;
import com.kriyanshtech.bodycam.recording.repository.RecordingAssetRepository;

@Service
public class RecordingRetentionService {
    private static final Logger log = LoggerFactory.getLogger(RecordingRetentionService.class);

    private final AppProperties appProperties;
    private final RecordingAssetRepository recordingAssetRepository;
    private final ObjectStorageService objectStorageService;

    public RecordingRetentionService(
            AppProperties appProperties,
            RecordingAssetRepository recordingAssetRepository,
            ObjectStorageService objectStorageService) {
        this.appProperties = appProperties;
        this.recordingAssetRepository = recordingAssetRepository;
        this.objectStorageService = objectStorageService;
    }

    public void applyPolicyForNewRecording(RecordingAsset asset, Instant createdAt) {
        Instant archiveAfter = createdAt.plusSeconds(appProperties.recordingRetention().minimumActiveDays() * 86_400L);
        Instant deleteAfter = archiveAfter.plusSeconds(appProperties.recordingRetention().archivedRetentionDays() * 86_400L);
        asset.setRetentionTier(RecordingRetentionTier.ACTIVE);
        asset.setArchiveAfter(archiveAfter);
        asset.setArchivedAt(null);
        asset.setDeleteAfter(deleteAfter);
    }

    @Transactional
    public RetentionProcessingResult processRetentionPolicy() {
        if (!appProperties.recordingRetention().enabled()) {
            return new RetentionProcessingResult(0, 0);
        }

        Instant now = Instant.now();
        int archivedCount = archiveEligibleRecordings(now);
        int purgedCount = purgeExpiredRecordings(now);

        if (archivedCount > 0 || purgedCount > 0) {
            log.info(
                    "Processed recording retention policy archivedCount={} purgedCount={}",
                    archivedCount,
                    purgedCount);
        }

        return new RetentionProcessingResult(archivedCount, purgedCount);
    }

    private int archiveEligibleRecordings(Instant now) {
        List<RecordingAsset> recordings = recordingAssetRepository.findEligibleForArchival(now);
        if (recordings.isEmpty()) {
            return 0;
        }

        for (RecordingAsset recording : recordings) {
            recording.setRetentionTier(RecordingRetentionTier.ARCHIVED);
            recording.setArchivedAt(now);
        }

        recordingAssetRepository.saveAll(recordings);
        return recordings.size();
    }

    private int purgeExpiredRecordings(Instant now) {
        List<RecordingAsset> recordings = recordingAssetRepository.findEligibleForPurge(now);
        if (recordings.isEmpty()) {
            return 0;
        }

        int purgedCount = 0;
        for (RecordingAsset recording : recordings) {
            if (purgeRecording(recording, now)) {
                purgedCount++;
            }
        }
        return purgedCount;
    }

    private boolean purgeRecording(RecordingAsset recording, Instant now) {
        try {
            if (recording.getObjectKey() != null && !recording.getObjectKey().isBlank()) {
                objectStorageService.delete(recording.getObjectKey());
            }
            recording.setActive(false);
            recording.setDeactivatedAt(now);
            recordingAssetRepository.delete(recording);
            return true;
        } catch (Exception exception) {
            log.error(
                    "Failed to purge expired recording id={} objectKey={}",
                    recording.getId(),
                    recording.getObjectKey(),
                    exception);
            return false;
        }
    }

    public record RetentionProcessingResult(int archivedCount, int purgedCount) {
    }
}
