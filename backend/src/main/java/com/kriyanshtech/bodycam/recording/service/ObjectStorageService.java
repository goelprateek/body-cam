package com.kriyanshtech.bodycam.recording.service;

import com.kriyanshtech.bodycam.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.InputStream;
import java.time.Duration;

@Service
public class ObjectStorageService {
    private static final Logger log = LoggerFactory.getLogger(ObjectStorageService.class);

    private final AppProperties appProperties;
    private final S3Client s3Client;
    private final S3Presigner s3Presigner;

    public ObjectStorageService(
            AppProperties appProperties,
            S3Client s3Client,
            S3Presigner s3Presigner
    ) {
        this.appProperties = appProperties;
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        if (appProperties != null && appProperties.storage() != null) {
            log.info(
                    "Initialized object storage endpoint={} publicUrl={} bucket={} region={}",
                    appProperties.storage().endpoint(),
                    appProperties.storage().publicUrl(),
                    appProperties.storage().bucket(),
                    appProperties.storage().region()
            );
        }
    }

    public void upload(String objectKey, InputStream inputStream, long size, String contentType) {
        String bucket = appProperties.storage().bucket();
        try {
            ensureBucket();
            RequestBody requestBody;
            long effectiveSize;
            if (size >= 0) {
                effectiveSize = size;
                requestBody = RequestBody.fromInputStream(inputStream, size);
            } else {
                byte[] bytes = inputStream.readAllBytes();
                effectiveSize = bytes.length;
                requestBody = RequestBody.fromBytes(bytes);
            }

            log.info(
                    "Uploading recording object to bucket={} key={} sizeBytes={} contentType={}",
                    bucket,
                    objectKey,
                    effectiveSize,
                    contentType
            );
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(objectKey)
                            .contentType(contentType)
                            .contentLength(effectiveSize)
                            .build(),
                    requestBody
            );
            log.info(
                    "Uploaded recording object to bucket={} key={}",
                    bucket,
                    objectKey
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to upload recording object to bucket={} key={}",
                    bucket,
                    objectKey,
                    exception
            );
            throw new IllegalStateException("Failed to upload recording segment", exception);
        }
    }

    public String presignedPlaybackUrl(String objectKey, int expirySeconds) {
        return presignedDownloadUrl(objectKey, expirySeconds);
    }

    public boolean exists(String objectKey) {
        try {
            s3Client.headObject(
                    HeadObjectRequest.builder()
                            .bucket(appProperties.storage().bucket())
                            .key(objectKey)
                            .build()
            );
            return true;
        } catch (NoSuchKeyException exception) {
            return false;
        } catch (Exception exception) {
            return false;
        }
    }

    public String presignedDownloadUrl(String objectKey, int expirySeconds) {
        String bucket = appProperties.storage().bucket();
        try {
            log.info(
                    "Generating download URL via public storage endpoint={} bucket={} key={} expirySeconds={} region={}",
                    appProperties.storage().publicUrl(),
                    bucket,
                    objectKey,
                    expirySeconds,
                    appProperties.storage().region()
            );
            GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .build();
            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofSeconds(expirySeconds))
                    .getObjectRequest(getObjectRequest)
                    .build();
            String playbackUrl = s3Presigner.presignGetObject(presignRequest).url().toString();
            log.info(
                    "Generated download URL for recording key={} expirySeconds={}",
                    objectKey,
                    expirySeconds
            );
            return playbackUrl;
        } catch (Exception exception) {
            log.error(
                    "Failed to generate download URL for endpoint={} bucket={} key={} region={}",
                    appProperties.storage().publicUrl(),
                    bucket,
                    objectKey,
                    appProperties.storage().region(),
                    exception
            );
            throw new IllegalStateException("Failed to create recording download URL", exception);
        }
    }

    public InputStream download(String objectKey) {
        String bucket = appProperties.storage().bucket();
        try {
            log.info(
                    "Downloading recording object from bucket={} key={}",
                    bucket,
                    objectKey
            );
            return s3Client.getObject(
                    GetObjectRequest.builder()
                            .bucket(bucket)
                            .key(objectKey)
                            .build()
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to download recording object from bucket={} key={}",
                    bucket,
                    objectKey,
                    exception
            );
            throw new IllegalStateException("Failed to download recording segment", exception);
        }
    }

    public void delete(String objectKey) {
        String bucket = appProperties.storage().bucket();
        try {
            log.info(
                    "Deleting recording object from bucket={} key={}",
                    bucket,
                    objectKey
            );
            s3Client.deleteObject(
                    DeleteObjectRequest.builder()
                            .bucket(bucket)
                            .key(objectKey)
                            .build()
            );
            log.info(
                    "Deleted recording object from bucket={} key={}",
                    bucket,
                    objectKey
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to delete recording object from bucket={} key={}",
                    bucket,
                    objectKey,
                    exception
            );
            throw new IllegalStateException("Failed to delete recording segment", exception);
        }
    }

    private void ensureBucket() {
        String bucket = appProperties.storage().bucket();
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException exception) {
            createBucket(bucket);
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                createBucket(bucket);
            } else {
                throw exception;
            }
        }
    }

    private void createBucket(String bucket) {
        log.info("Recording bucket {} not found. Creating it now.", bucket);
        try {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            log.info("Created recording bucket {}", bucket);
        } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException ignored) {
            log.info("Recording bucket {} already exists.", bucket);
        }
    }
}
