package com.kriyanshtech.bodycam.recording.service;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.http.Method;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.kriyanshtech.bodycam.config.AppProperties;

import java.io.InputStream;

@Service
public class ObjectStorageService {
    private static final Logger log = LoggerFactory.getLogger(ObjectStorageService.class);

    private final AppProperties appProperties;
    private final MinioClient internalMinioClient;
    private final MinioClient publicMinioClient;

    public ObjectStorageService(
            AppProperties appProperties,
            @Qualifier("internalMinioClient") MinioClient internalMinioClient,
            @Qualifier("publicMinioClient") MinioClient publicMinioClient
    ) {
        this.appProperties = appProperties;
        this.internalMinioClient = internalMinioClient;
        this.publicMinioClient = publicMinioClient;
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
        try {
            ensureBucket();
            log.info(
                    "Uploading recording object to bucket={} key={} sizeBytes={} contentType={}",
                    appProperties.storage().bucket(),
                    objectKey,
                    size,
                    contentType
            );
            internalMinioClient.putObject(
                    PutObjectArgs.builder()
                            .bucket(appProperties.storage().bucket())
                            .object(objectKey)
                            .stream(inputStream, size, -1)
                            .contentType(contentType)
                            .build()
            );
            log.info(
                    "Uploaded recording object to bucket={} key={}",
                    appProperties.storage().bucket(),
                    objectKey
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to upload recording object to bucket={} key={}",
                    appProperties.storage().bucket(),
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
            internalMinioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(appProperties.storage().bucket())
                            .object(objectKey)
                            .build());
            return true;
        } catch (Exception exception) {
            return false;
        }
    }

    public String presignedDownloadUrl(String objectKey, int expirySeconds) {
        try {
            log.info(
                    "Generating download URL via public storage endpoint={} bucket={} key={} expirySeconds={} region={}",
                    appProperties.storage().publicUrl(),
                    appProperties.storage().bucket(),
                    objectKey,
                    expirySeconds,
                    appProperties.storage().region()
            );
            String playbackUrl = publicMinioClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(appProperties.storage().bucket())
                            .object(objectKey)
                            .expiry(expirySeconds)
                            .build()
            );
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
                    appProperties.storage().bucket(),
                    objectKey,
                    appProperties.storage().region(),
                    exception
            );
            throw new IllegalStateException("Failed to create recording download URL", exception);
        }
    }

    public InputStream download(String objectKey) {
        try {
            log.info(
                    "Downloading recording object from bucket={} key={}",
                    appProperties.storage().bucket(),
                    objectKey
            );
            return internalMinioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(appProperties.storage().bucket())
                            .object(objectKey)
                            .build()
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to download recording object from bucket={} key={}",
                    appProperties.storage().bucket(),
                    objectKey,
                    exception
            );
            throw new IllegalStateException("Failed to download recording segment", exception);
        }
    }

    public void delete(String objectKey) {
        try {
            log.info(
                    "Deleting recording object from bucket={} key={}",
                    appProperties.storage().bucket(),
                    objectKey
            );
            internalMinioClient.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(appProperties.storage().bucket())
                            .object(objectKey)
                            .build()
            );
            log.info(
                    "Deleted recording object from bucket={} key={}",
                    appProperties.storage().bucket(),
                    objectKey
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to delete recording object from bucket={} key={}",
                    appProperties.storage().bucket(),
                    objectKey,
                    exception
            );
            throw new IllegalStateException("Failed to delete recording segment", exception);
        }
    }

    private void ensureBucket() throws Exception {
        boolean exists = internalMinioClient.bucketExists(
                BucketExistsArgs.builder()
                        .bucket(appProperties.storage().bucket())
                        .build()
        );
        if (!exists) {
            log.info("Recording bucket {} not found. Creating it now.", appProperties.storage().bucket());
            internalMinioClient.makeBucket(
                    MakeBucketArgs.builder()
                            .bucket(appProperties.storage().bucket())
                            .build()
            );
            log.info("Created recording bucket {}", appProperties.storage().bucket());
        }
    }
}
