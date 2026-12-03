package com.kriyanshtech.bodycam.config;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import javax.sql.DataSource;

@Component
public class ShutdownCoordinator {

    private static final Logger log = LoggerFactory.getLogger(ShutdownCoordinator.class);

    private final DataSource dataSource;
    private final S3Client s3Client;
    private final S3Presigner s3Presigner;

    public ShutdownCoordinator(DataSource dataSource, S3Client s3Client, S3Presigner s3Presigner) {
        this.dataSource = dataSource;
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
    }

    @PreDestroy
    public void shutdownResources() {
        log.info("Shutting down backend resources");
        shutdownStorageClients();
        shutdownDataSource();
    }

    private void shutdownStorageClients() {
        try {
            s3Client.close();
        } catch (Exception exception) {
            log.warn("Failed to close S3Client cleanly", exception);
        }
        try {
            s3Presigner.close();
        } catch (Exception exception) {
            log.warn("Failed to close S3Presigner cleanly", exception);
        }
    }

    private void shutdownDataSource() {
        if (dataSource instanceof HikariDataSource hikariDataSource && !hikariDataSource.isClosed()) {
            hikariDataSource.close();
            log.info("Closed datasource connection pool");
        }
    }
}
