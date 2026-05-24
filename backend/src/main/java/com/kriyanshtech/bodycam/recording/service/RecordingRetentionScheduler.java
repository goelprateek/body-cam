package com.kriyanshtech.bodycam.recording.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RecordingRetentionScheduler {
    private static final Logger log = LoggerFactory.getLogger(RecordingRetentionScheduler.class);

    private final RecordingRetentionService recordingRetentionService;

    public RecordingRetentionScheduler(RecordingRetentionService recordingRetentionService) {
        this.recordingRetentionService = recordingRetentionService;
    }

    @Scheduled(fixedDelayString = "${app.recording-retention.scheduler-delay-ms:21600000}")
    public void processRetentionPolicy() {
        RecordingRetentionService.RetentionProcessingResult result = recordingRetentionService.processRetentionPolicy();
        if (result.archivedCount() > 0 || result.purgedCount() > 0) {
            log.info(
                    "Processed recording retention scheduler archivedCount={} purgedCount={}",
                    result.archivedCount(),
                    result.purgedCount());
        }
    }
}
