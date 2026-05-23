# Video Quality Improvement Phased Plan

## Goal

Improve Android live video quality for field workers streaming through LiveKit while preserving the existing staged recording flow:

* record segmented MP4 clips on device
* upload those clips to the backend
* keep the live stream and recorded clips visually upright
* improve viewer adaptation without destabilizing capture

## Repo Constraint

This repository currently uses one CameraX session for two responsibilities at the same time:

* local segmented recording
* live frame publishing to LiveKit through the CameraX analysis pipeline

Because those paths share the same camera session, the safest changes are the ones that improve the shared pipeline in place. Bigger changes like moving the live stream to a separate native LiveKit camera capturer need a later architectural phase because they can interfere with local recording and upload behavior.

---

# Phase 1: Orientation Safety And Shared Pipeline Cleanup

## Scope

Make the current shared CameraX-plus-LiveKit path behave correctly when the device rotates, and remove avoidable quality loss in frame conversion.

## Covered In Code

* live frames are converted from `YUV_420_888` directly to `ARGB_8888` instead of using a JPEG round-trip
* live frames are rotated into an upright bitmap before they are pushed to LiveKit
* CameraX `targetRotation` is updated as the device orientation changes
* the active local recording segment is rolled when orientation changes so the next uploaded clip starts in the new orientation state

## Files

* `android-app/app/src/main/java/com/kriyanshtech/bodycam/ImageUtils.kt`
* `android-app/app/src/main/java/com/kriyanshtech/bodycam/LiveCaptureManager.kt`

## Visibility

This phase removes the most obvious stream-orientation defect while keeping staged recording intact.

## Remaining Gaps After Phase 1

* the live profile is still conservative and needs better shared-resolution targets
* capture tuning for autofocus, exposure, and stabilization is still limited
* the worker UI does not clearly show which live profile is active

---

# Phase 2: Safe Shared Live Profile Upgrade

## Scope

Raise the current live stream path to a better shared profile without redesigning capture ownership.

## Covered In Code

* standard live profile uses `720p / 15 FPS`
* high quality live profile uses `720p / 24 FPS`
* worker UI shows the active live profile for clearer operator visibility
* Camera2 interop applies continuous autofocus, auto exposure, auto white balance, and video stabilization requests where supported
* the existing local recording toggle still preserves the current `SD / FHD` recording behavior

## Files

* `android-app/app/src/main/java/com/kriyanshtech/bodycam/LiveCaptureManager.kt`
* `android-app/app/src/main/java/com/kriyanshtech/bodycam/MainActivity.kt`
* `android-app/app/src/main/java/com/kriyanshtech/bodycam/MainViewModel.kt`
* `android-app/app/src/main/java/com/kriyanshtech/bodycam/MainUiState.kt`
* `android-app/app/src/main/java/com/kriyanshtech/bodycam/CaptureRuntimeState.kt`
* `android-app/app/src/main/res/layout/activity_main.xml`
* `android-app/app/src/main/res/values/strings.xml`

## Visibility

This phase improves the current live feed while staying within the shared CameraX session design.

## Remaining Gaps After Phase 2

* no true network-driven adaptive bitrate or FPS switching yet
* no publisher-side simulcast or codec-tuned LiveKit publish options yet
* no runtime stream metrics panel for bitrate, packet loss, RTT, or dropped frames yet

---

# Phase 3: Viewer Adaptation

## Scope

Ensure viewers benefit from LiveKit’s adaptive delivery even while the Android publisher stays on the current shared capture model.

## Covered In Code

* `adaptiveStream` enabled for operator and browser LiveKit rooms
* `dynacast` enabled for operator and browser LiveKit rooms

## Files

* `frontend/src/app/features/operations/live-room.service.ts`
* `frontend/src/app/features/public/session-browser-join-page.component.ts`

## Visibility

This is a low-risk improvement because it helps subscribers adapt to network and layout conditions without changing the Android recording contract.

## Remaining Gaps After Phase 3

* subscriber adaptation is on, but the Android publisher still uses a single processed stream
* no end-to-end network quality dashboard is exposed to operators

---

# Phase 4: Safe Adaptive Controls On The Shared Pipeline

## Scope

Introduce adaptive live-profile decisions without changing camera ownership.

## Covered In Code

* monitor Android network capability changes on the device
* monitor thermal pressure already surfaced by the current capture flow
* downgrade the live branch safely to a constrained profile when bandwidth or thermal pressure degrades
* rebind the shared capture pipeline only across segment boundaries when a resolution downgrade is needed
* keep local MP4 recording and backend upload behavior intact while live quality adapts

## Remaining Gaps After Phase 4

* no direct LiveKit or WebRTC stats-driven policy yet
* no operator dashboard for packet loss, RTT, bitrate, or dropped frames
* no publisher-side simulcast ladder yet

---

# Phase 5: Runtime Telemetry And Richer Adaptation

## Not Covered Yet

This is still a gap and should be treated as a later PR or small PR series.

## Remaining Work

* capture and surface LiveKit or WebRTC metrics:
  * packet loss
  * RTT
  * effective FPS
  * bitrate
  * dropped frames
* define richer adaptive policies using those runtime stream signals
* expose those metrics clearly in the worker and operator experience

## Risk Note

This phase is medium risk because it starts tuning runtime behavior from media telemetry, not just device signals.

---

# Phase 6: Native Publisher Redesign

## Not Covered Yet

This is the largest remaining gap.

## Remaining Work

* evaluate whether the Android live stream should move from the bitmap analysis path to a native LiveKit camera capturer
* verify that any such redesign still preserves:
  * local segmented MP4 recording
  * backend upload staging
  * camera switching
  * orientation correctness
* only attempt this if Phase 4 telemetry shows the current shared pipeline is still insufficient

## Risk Note

This phase is high risk because it changes capture ownership and may affect the current staged recording/upload architecture.

---

# Current PR Coverage Summary

The current single-PR slice covers:

* Phase 1 in full
* Phase 2 safe shared-profile improvements
* Phase 3 viewer adaptation
* Phase 4 safe adaptive controls on the shared pipeline

The main gaps still left for future work are:

* media-stats-driven adaptive quality policies
* publisher-side simulcast and richer codec tuning
* operator-visible stream quality metrics
* a possible native LiveKit publisher redesign if the shared pipeline still proves insufficient
