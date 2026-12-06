# CamGo's

**CamGo's** is an Android camera derivative based on Open Camera 1.56.2, with a graphite identity and a staged computational-imaging engine.

## Verified build

The latest CI run completed successfully on December 6, 2026:

- 12 JVM tests passed.
- Debug APK assembled with Java 17 and Android SDK 36.
- APK manifest verified as package ID `com.camgos.camera` and launcher label `CamGo’s`.
- APK uploaded as the `CamGos-debug` artifact.

[Open successful CI run and APK artifact](https://github.com/cezii-pixel/CamGos/actions/runs/47663840443)

## Implemented source-level foundations

- CamGo application ID, launcher label, vector camera mark, and charcoal/graphite resource tokens.
- `FeatureExecutionPlanner`: NATIVE, LIVE, DEFERRED, EMULATED, and UNSUPPORTED feature execution states.
- `CameraCapabilityProbe`: camera size/FPS and MediaCodec size/rate preflight check for QHD/120 requests.
- `SparseOpticalFlowTracker`: Shi-Tomasi features, pyramidal Lucas-Kanade flow, forward/backward validation, and RANSAC motion estimation.
- Bounded tracking input: frames are reduced to at most 640×480 and feature candidates are kept to a fixed grid budget; returned translation is scaled to original frame pixels.
- `MotionSmoothingFilter`: bounded-window trajectory smoothing and crop estimate.
- `Nv21FrameWarper`: offline NV21 luma/chroma warp with automatic border-safe crop and rejection of excessive motion.
- `OfflineVideoStabilizer`: source-level post-recording decode, visual tracking, warp, re-encode, audio remux, timestamp preservation, cancellation, and bounded-memory checks. It is not yet connected to a user-facing action or validated on physical video files.
- JVM tests for capability decisions, translation tracking, high-resolution coordinate scaling, blank-frame rejection, smoother reset, and NV21 warp boundaries.

## What is not complete yet

The source-level tracker and warp are **not yet connected** to the camera recorder or a post-recording video pipeline. The following remain open:

- MediaExtractor/MediaCodec decode, frame scheduling, warp, encode, audio remux, timestamp preservation, cancellation, and output metadata.
- Actual Camera2 constrained high-speed capture session configuration and recording validation for QHD/120.
- AI telephoto model, burst alignment/fusion, and tiled 12K super-resolution model runtime.
- Full viewfinder/UI redesign and settings integration.
- Physical-device smoke tests, including API 23 legacy devices and the requested low-end compatibility target.

An APK build and JVM tests do not prove camera operation on physical hardware. The current build is a CamGo-branded, test-passing development build, not a finished camera release.

## Product constraints

- Android minimum target: API 23 (Android 6.0), subject to device testing.
- Preserve Camera1 fallback and Camera2 where supported.
- Native QHD/120 is available only when camera stream, encoder, and actual capture session all support it.
- AI/digital zoom must never be represented as optical telephoto.
- 12K output is an upscaled file size, not guaranteed 12K optical detail.
- Low-end devices use bounded capture/tracking, deferred processing, or an explicit unsupported state.

## Repository branches

- `main`: CI workflows and stable repository entry.
- `develop`: project plan, architecture, and UI specification.
- `upstream/open-camera-1.56.2`: converted official upstream history.
- `camgos/base-1.56.2`: CamGo's application and implementation branch.

## Licensing

Open Camera is GPL-3.0-or-later. Preserve the upstream license and copyright notices. A distributed derivative must satisfy GPL corresponding-source requirements. All added dependencies, models, datasets, fonts, and visual assets require their own license audit.
