package com.kriyanshtech.bodycam

import android.content.Context
import android.os.Environment
import androidx.work.Data
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File

data class PendingUploadManifest(
    val sessionId: String,
    val backendUrl: String,
    val filePath: String,
    val durationSeconds: Int,
    val cameraFacing: String,
    val capturedAt: String,
    val segmentSequence: Int,
    val segmentStartedAt: String? = null,
    val segmentEndedAt: String,
    val sessionElapsedStartMs: Long,
    val sessionElapsedEndMs: Long,
    val highQuality: Boolean = false,
    val captureTelemetryJson: String? = null
)

data class PendingManifestEntry(
    val segmentFile: File,
    val manifest: PendingUploadManifest
)

data class PendingSegmentsScan(
    val manifests: List<PendingManifestEntry>,
    val legacyOrphanFiles: List<File>,
    val totalBytes: Long
)

object PendingUploadStore {

    const val UPLOAD_WORK_TAG = "recording-upload"
    const val MANIFEST_SUFFIX = ".upload.json"
    private const val LEGACY_GRACE_PERIOD_MS = 15_000L
    private const val MIN_VALID_SEGMENT_BYTES = 1_024L

    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()
    private val manifestAdapter = moshi.adapter(PendingUploadManifest::class.java)

    fun segmentsDir(context: Context): File {
        return File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
            "segments"
        ).apply { mkdirs() }
    }

    fun manifestFileFor(segmentFile: File): File {
        return File(segmentFile.parentFile, "${segmentFile.name}$MANIFEST_SUFFIX")
    }

    fun writeManifest(segmentFile: File, manifest: PendingUploadManifest): File {
        val target = manifestFileFor(segmentFile)
        target.parentFile?.mkdirs()
        target.writeText(manifestAdapter.toJson(manifest))
        return target
    }

    fun readManifest(manifestFile: File): PendingUploadManifest? {
        if (!manifestFile.exists() || !manifestFile.isFile) {
            return null
        }
        return runCatching {
            manifestAdapter.fromJson(manifestFile.readText())
        }.getOrNull()
    }

    fun deleteManifestFor(segmentFile: File): Boolean {
        val manifestFile = manifestFileFor(segmentFile)
        return !manifestFile.exists() || manifestFile.delete()
    }

    fun scanSegmentsDir(
        segmentsDir: File?,
        activeRecordingPath: String?,
        nowMs: Long = System.currentTimeMillis()
    ): PendingSegmentsScan {
        if (segmentsDir == null || !segmentsDir.exists() || !segmentsDir.isDirectory) {
            return PendingSegmentsScan(emptyList(), emptyList(), 0L)
        }

        val allFiles = segmentsDir.listFiles().orEmpty()
        val manifests = mutableListOf<PendingManifestEntry>()
        val manifestedSegmentPaths = hashSetOf<String>()
        var totalBytes = 0L

        for (file in allFiles) {
            if (!file.isFile || !file.name.endsWith(MANIFEST_SUFFIX)) {
                continue
            }
            val segmentName = file.name.removeSuffix(MANIFEST_SUFFIX)
            val segmentFile = File(segmentsDir, segmentName)
            if (!segmentFile.exists() || !segmentFile.isFile || segmentFile.length() == 0L) {
                file.delete()
                continue
            }
            val parsed = readManifest(file) ?: continue
            val normalizedManifest = if (parsed.filePath == segmentFile.absolutePath) {
                parsed
            } else {
                parsed.copy(filePath = segmentFile.absolutePath)
            }
            manifests += PendingManifestEntry(segmentFile = segmentFile, manifest = normalizedManifest)
            manifestedSegmentPaths += segmentFile.absolutePath
            totalBytes += segmentFile.length()
        }

        val legacyOrphans = mutableListOf<File>()
        for (file in allFiles) {
            if (!file.isFile || !file.name.endsWith(".mp4", ignoreCase = true)) {
                continue
            }
            if (file.absolutePath == activeRecordingPath) {
                continue
            }
            if (file.absolutePath in manifestedSegmentPaths) {
                continue
            }
            if (file.length() <= MIN_VALID_SEGMENT_BYTES) {
                continue
            }
            if (nowMs - file.lastModified() < LEGACY_GRACE_PERIOD_MS) {
                continue
            }
            legacyOrphans += file
            totalBytes += file.length()
        }

        manifests.sortWith(compareBy({ it.manifest.capturedAt }, { it.manifest.segmentSequence }))
        legacyOrphans.sortBy { it.lastModified() }

        return PendingSegmentsScan(
            manifests = manifests,
            legacyOrphanFiles = legacyOrphans,
            totalBytes = totalBytes
        )
    }

    fun uniqueWorkName(sessionId: String, segmentSequence: Int): String {
        return "recording-upload-$sessionId-$segmentSequence"
    }

    fun buildWorkInputData(
        manifest: PendingUploadManifest,
        segmentFile: File,
        fallbackAuthToken: String? = null
    ): Data {
        val builder = Data.Builder()
            .putString(UploadRecordingWorker.KEY_BACKEND_URL, manifest.backendUrl)
            .putString(UploadRecordingWorker.KEY_SESSION_ID, manifest.sessionId)
            .putString(UploadRecordingWorker.KEY_FILE_PATH, segmentFile.absolutePath)
            .putInt(UploadRecordingWorker.KEY_DURATION_SECONDS, manifest.durationSeconds)
            .putString(UploadRecordingWorker.KEY_CAMERA_FACING, manifest.cameraFacing)
            .putString(UploadRecordingWorker.KEY_CAPTURED_AT, manifest.capturedAt)
            .putInt(UploadRecordingWorker.KEY_SEGMENT_SEQUENCE, manifest.segmentSequence)
            .putString(UploadRecordingWorker.KEY_SEGMENT_STARTED_AT, manifest.segmentStartedAt)
            .putString(UploadRecordingWorker.KEY_SEGMENT_ENDED_AT, manifest.segmentEndedAt)
            .putLong(UploadRecordingWorker.KEY_SESSION_ELAPSED_START_MS, manifest.sessionElapsedStartMs)
            .putLong(UploadRecordingWorker.KEY_SESSION_ELAPSED_END_MS, manifest.sessionElapsedEndMs)
            .putBoolean(UploadRecordingWorker.KEY_HIGH_QUALITY, manifest.highQuality)
            .putString(UploadRecordingWorker.KEY_CAPTURE_TELEMETRY_JSON, manifest.captureTelemetryJson)
        if (!fallbackAuthToken.isNullOrBlank()) {
            builder.putString(UploadRecordingWorker.KEY_AUTH_TOKEN, fallbackAuthToken)
        }
        return builder.build()
    }
}
