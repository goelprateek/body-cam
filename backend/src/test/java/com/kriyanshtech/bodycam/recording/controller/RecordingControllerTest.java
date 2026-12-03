package com.kriyanshtech.bodycam.recording.controller;

import com.kriyanshtech.bodycam.config.JacksonConfig;
import com.kriyanshtech.bodycam.recording.dto.RecordingMetadataRequest;
import com.kriyanshtech.bodycam.recording.dto.RecordingResponse;
import com.kriyanshtech.bodycam.recording.entity.RecordingRetentionTier;
import com.kriyanshtech.bodycam.recording.service.RecordingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RecordingControllerTest {

    @Mock
    private RecordingService recordingService;

    @Test
    void uploadRecordingParsesAndroidMetadataAndBaselineSensorPayload() {
        ObjectMapper objectMapper = new JacksonConfig().objectMapper();
        RecordingController controller = new RecordingController(recordingService, objectMapper);

        UUID sessionId = UUID.randomUUID();
        UUID recordingId = UUID.randomUUID();
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "segment-1700000000000.mp4",
                "video/mp4",
                new byte[] { 1, 2, 3, 4 });

        String metadataJson = """
                {
                  "capturedAt": "2026-12-03T12:00:00Z",
                  "segmentSequence": 0,
                  "segmentStartedAt": "2026-12-03T12:00:00Z",
                  "segmentEndedAt": "2026-12-03T12:00:10Z",
                  "sessionElapsedStartMs": 0,
                  "sessionElapsedEndMs": 10000,
                  "latitude": -26.2041,
                  "longitude": 28.0473,
                  "cameraFacing": "BACK",
                  "sensorPayload": {
                    "source": "android-app",
                    "highQuality": false,
                    "captureMode": "low_light_boost",
                    "lowLightStrategy": "exposure_compensation",
                    "lightingScenario": "night",
                    "deviceBaseline": {
                      "manufacturer": "TestOEM",
                      "model": "BodyCam-X1",
                      "sdkInt": 35
                    }
                  }
                }
                """;

        when(recordingService.uploadRecording(eq(sessionId), eq(10), any(), eq(file)))
                .thenReturn(new RecordingResponse(
                        recordingId,
                        sessionId,
                        UUID.randomUUID(),
                        "Worker One",
                        "REF-1",
                        "room-1",
                        "sessions/%s/%s.mp4".formatted(sessionId, recordingId),
                        null,
                        10,
                        Instant.now(),
                        RecordingRetentionTier.ACTIVE,
                        null,
                        null,
                        null,
                        null,
                        null));

        var response = controller.uploadRecording(
                sessionId.toString(),
                "10",
                metadataJson,
                file);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        ArgumentCaptor<RecordingMetadataRequest> metadataCaptor = ArgumentCaptor.forClass(RecordingMetadataRequest.class);
        verify(recordingService).uploadRecording(eq(sessionId), eq(10), metadataCaptor.capture(), eq(file));

        RecordingMetadataRequest parsed = metadataCaptor.getValue();
        assertThat(parsed.segmentSequence()).isZero();
        assertThat(parsed.sessionElapsedStartMs()).isZero();
        assertThat(parsed.sessionElapsedEndMs()).isEqualTo(10_000L);
        assertThat(parsed.cameraFacing()).isEqualTo("BACK");
        assertThat(parsed.sensorPayload()).containsEntry("captureMode", "low_light_boost");
        assertThat(parsed.sensorPayload()).containsKey("deviceBaseline");
    }
}
