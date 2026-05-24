package com.kriyanshtech.bodycam.recording.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

import com.kriyanshtech.bodycam.session.entity.LiveSession;

@Entity
@Table(name = "recording_asset")
public class RecordingAsset {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "session_id", nullable = false)
    private LiveSession session;

    @Column(name = "object_key", nullable = false)
    private String objectKey;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "playback_url")
    private String playbackUrl;

    @Column(name = "duration_seconds")
    private Integer durationSeconds;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "archive_after", nullable = false)
    private Instant archiveAfter;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "delete_after", nullable = false)
    private Instant deleteAfter;

    @Enumerated(EnumType.STRING)
    @Column(name = "retention_tier", nullable = false, length = 32)
    private RecordingRetentionTier retentionTier = RecordingRetentionTier.ACTIVE;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "deactivated_at")
    private Instant deactivatedAt;

    @OneToOne(mappedBy = "recording", fetch = FetchType.LAZY)
    private RecordingMetadata metadata;

    @OneToOne(mappedBy = "recording", fetch = FetchType.LAZY)
    private RecordingTranscript transcript;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public LiveSession getSession() {
        return session;
    }

    public void setSession(LiveSession session) {
        this.session = session;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public String getPlaybackUrl() {
        return playbackUrl;
    }

    public void setPlaybackUrl(String playbackUrl) {
        this.playbackUrl = playbackUrl;
    }

    public Integer getDurationSeconds() {
        return durationSeconds;
    }

    public void setDurationSeconds(Integer durationSeconds) {
        this.durationSeconds = durationSeconds;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getArchiveAfter() {
        return archiveAfter;
    }

    public void setArchiveAfter(Instant archiveAfter) {
        this.archiveAfter = archiveAfter;
    }

    public Instant getArchivedAt() {
        return archivedAt;
    }

    public void setArchivedAt(Instant archivedAt) {
        this.archivedAt = archivedAt;
    }

    public Instant getDeleteAfter() {
        return deleteAfter;
    }

    public void setDeleteAfter(Instant deleteAfter) {
        this.deleteAfter = deleteAfter;
    }

    public RecordingRetentionTier getRetentionTier() {
        return retentionTier;
    }

    public void setRetentionTier(RecordingRetentionTier retentionTier) {
        this.retentionTier = retentionTier;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public Instant getDeactivatedAt() {
        return deactivatedAt;
    }

    public void setDeactivatedAt(Instant deactivatedAt) {
        this.deactivatedAt = deactivatedAt;
    }

    public RecordingMetadata getMetadata() {
        return metadata;
    }

    public void setMetadata(RecordingMetadata metadata) {
        this.metadata = metadata;
    }

    public RecordingTranscript getTranscript() {
        return transcript;
    }

    public void setTranscript(RecordingTranscript transcript) {
        this.transcript = transcript;
    }
}
