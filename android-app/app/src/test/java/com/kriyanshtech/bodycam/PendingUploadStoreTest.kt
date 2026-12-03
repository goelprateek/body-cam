package com.kriyanshtech.bodycam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PendingUploadStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeReadAndDeleteManifestRoundTripsCleanly() {
        val dir = tempFolder.newFolder("segments")
        val segmentFile = File(dir, "segment-1000.mp4").apply {
            writeBytes(ByteArray(2048) { 1 })
        }
        val manifest = PendingUploadManifest(
            sessionId = "session-123",
            backendUrl = "https://api.example.com/",
            filePath = segmentFile.absolutePath,
            durationSeconds = 10,
            cameraFacing = "BACK",
            capturedAt = "2026-12-03T12:00:00Z",
            segmentSequence = 2,
            segmentStartedAt = "2026-12-03T12:00:00Z",
            segmentEndedAt = "2026-12-03T12:00:10Z",
            sessionElapsedStartMs = 20_000L,
            sessionElapsedEndMs = 30_000L,
            highQuality = true,
            captureTelemetryJson = "{\"captureMode\":\"low_light_boost\"}"
        )

        val manifestFile = PendingUploadStore.writeManifest(segmentFile, manifest)
        assertTrue(manifestFile.exists())

        val readBack = PendingUploadStore.readManifest(manifestFile)
        assertNotNull(readBack)
        assertEquals(manifest, readBack)

        assertTrue(PendingUploadStore.deleteManifestFor(segmentFile))
        assertFalse(manifestFile.exists())
        assertNull(PendingUploadStore.readManifest(manifestFile))
    }

    @Test
    fun scanSegmentsDirRecoversManifestsCleansOrphansAndFiltersLegacyFiles() {
        val dir = tempFolder.newFolder("segments-scan")
        val nowMs = 1_700_000_000_000L

        // 1. Valid manifested segment
        val manifestedSegment = File(dir, "segment-1.mp4").apply {
            writeBytes(ByteArray(4096) { 2 })
            setLastModified(nowMs - 60_000L)
        }
        val manifest = PendingUploadManifest(
            sessionId = "sess-a",
            backendUrl = "https://api.example.com/",
            filePath = manifestedSegment.absolutePath,
            durationSeconds = 10,
            cameraFacing = "BACK",
            capturedAt = "2026-12-03T12:00:00Z",
            segmentSequence = 0,
            segmentStartedAt = "2026-12-03T12:00:00Z",
            segmentEndedAt = "2026-12-03T12:00:10Z",
            sessionElapsedStartMs = 0L,
            sessionElapsedEndMs = 10_000L
        )
        PendingUploadStore.writeManifest(manifestedSegment, manifest)

        // 2. Orphan manifest whose mp4 is missing (should be deleted)
        val missingSegment = File(dir, "segment-missing.mp4")
        val orphanManifestFile = PendingUploadStore.writeManifest(
            missingSegment,
            manifest.copy(filePath = missingSegment.absolutePath, segmentSequence = 1)
        )

        // 3. Legacy mp4 without manifest, old enough (>15s) and >1024 bytes -> should be detected
        val legacySegment = File(dir, "segment-legacy.mp4").apply {
            writeBytes(ByteArray(3072) { 3 })
            setLastModified(nowMs - 30_000L)
        }

        // 4. Active recording mp4 -> should be skipped even if old
        val activeSegment = File(dir, "segment-active.mp4").apply {
            writeBytes(ByteArray(3072) { 4 })
            setLastModified(nowMs - 30_000L)
        }

        // 5. Newly written mp4 (<15s) -> should be skipped
        val freshSegment = File(dir, "segment-fresh.mp4").apply {
            writeBytes(ByteArray(3072) { 5 })
            setLastModified(nowMs - 5_000L)
        }

        // 6. Tiny/empty legacy mp4 (<=1024 bytes) -> should be skipped
        val tinySegment = File(dir, "segment-tiny.mp4").apply {
            writeBytes(ByteArray(512) { 6 })
            setLastModified(nowMs - 30_000L)
        }

        val scan = PendingUploadStore.scanSegmentsDir(
            segmentsDir = dir,
            activeRecordingPath = activeSegment.absolutePath,
            nowMs = nowMs
        )

        assertFalse(orphanManifestFile.exists())
        assertEquals(1, scan.manifests.size)
        assertEquals(manifestedSegment.absolutePath, scan.manifests[0].segmentFile.absolutePath)
        assertEquals(1, scan.legacyOrphanFiles.size)
        assertEquals(legacySegment.absolutePath, scan.legacyOrphanFiles[0].absolutePath)
        assertEquals(4096L + 3072L, scan.totalBytes)
        assertTrue(freshSegment.exists() && tinySegment.exists())
    }

    @Test
    fun uniqueWorkNameIsScopedPerSessionAndSequence() {
        assertEquals(
            "recording-upload-sess1-0",
            PendingUploadStore.uniqueWorkName("sess1", 0)
        )
        assertEquals(
            "recording-upload-sess1-1",
            PendingUploadStore.uniqueWorkName("sess1", 1)
        )
    }
}
