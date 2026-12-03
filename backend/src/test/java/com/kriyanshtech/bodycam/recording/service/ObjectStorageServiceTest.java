package com.kriyanshtech.bodycam.recording.service;

import com.kriyanshtech.bodycam.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ObjectStorageServiceTest {

    @Mock
    private S3Client s3Client;

    private S3Presigner s3Presigner;
    private AppProperties appProperties;
    private ObjectStorageService objectStorageService;

    @BeforeEach
    void setUp() {
        appProperties = new AppProperties(
                null,
                null,
                new AppProperties.Storage(
                        "http://rustfs:9000",
                        "https://rustfs-bodycam.karebo.online",
                        "us-east-1",
                        "recordings",
                        "test-access-key",
                        "test-secret-key"
                ),
                null,
                null
        );
        s3Presigner = S3Presigner.builder()
                .endpointOverride(URI.create(appProperties.storage().publicUrl()))
                .region(Region.of(appProperties.storage().region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(
                                appProperties.storage().accessKey(),
                                appProperties.storage().secretKey()
                        )
                ))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
        objectStorageService = new ObjectStorageService(appProperties, s3Client, s3Presigner);
    }

    @Test
    void uploadCreatesMissingBucketAndPutsObject() {
        when(s3Client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(NoSuchBucketException.builder().message("missing").build());

        byte[] bytes = "video-segment-bytes".getBytes(StandardCharsets.UTF_8);
        String key = "sessions/cb22c21c/clip.mp4";

        objectStorageService.upload(key, new ByteArrayInputStream(bytes), bytes.length, "video/mp4");

        ArgumentCaptor<CreateBucketRequest> createCaptor = ArgumentCaptor.forClass(CreateBucketRequest.class);
        verify(s3Client).createBucket(createCaptor.capture());
        assertThat(createCaptor.getValue().bucket()).isEqualTo("recordings");

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(putCaptor.capture(), any(RequestBody.class));
        assertThat(putCaptor.getValue().bucket()).isEqualTo("recordings");
        assertThat(putCaptor.getValue().key()).isEqualTo(key);
        assertThat(putCaptor.getValue().contentType()).isEqualTo("video/mp4");
        assertThat(putCaptor.getValue().contentLength()).isEqualTo(bytes.length);
    }

    @Test
    void existsReturnsTrueWhenPresentAndFalseWhenMissing() {
        String key = "sessions/cb22c21c/clip.mp4";
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().build())
                .thenThrow(NoSuchKeyException.builder().message("not found").build());

        assertThat(objectStorageService.exists(key)).isTrue();
        assertThat(objectStorageService.exists(key)).isFalse();
    }

    @Test
    void presignedDownloadUrlUsesPathStylePublicRustFsUrl() {
        String url = objectStorageService.presignedDownloadUrl("sessions/cb22c21c/clip.mp4", 600);

        assertThat(url).startsWith("https://rustfs-bodycam.karebo.online/recordings/sessions/cb22c21c/clip.mp4");
        assertThat(url).contains("X-Amz-Signature=");
    }

    @Test
    void deleteRemovesObjectFromConfiguredBucket() {
        String key = "sessions/cb22c21c/clip.mp4";

        objectStorageService.delete(key);

        ArgumentCaptor<DeleteObjectRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client).deleteObject(deleteCaptor.capture());
        assertThat(deleteCaptor.getValue().bucket()).isEqualTo("recordings");
        assertThat(deleteCaptor.getValue().key()).isEqualTo(key);
    }
}
