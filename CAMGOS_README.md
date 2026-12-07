# CamGo's

**CamGo's** is an Android camera derivative based on Open Camera 1.56.2, with a graphite identity and staged computational-imaging features.

## Current implementation

- Application ID: `com.camgos.camera`
- Development version: `0.1.0-dev`
- Android minimum target: API 23, subject to device validation
- Camera1 fallback and Camera2 support are retained from the upstream base.
- Launcher identity uses the CamGo's wordmark label and a minimal vector camera icon.
- Main visual resources use charcoal, graphite, neutral white, and a restrained recording red.

## Post-recording video stabilization

The video settings screen includes **Stabilize a recorded video**.

1. Select a source video using Android's document picker.
2. Choose a separate MP4 destination.
3. CamGo copies the source to a temporary workspace, processes it on a background worker, and writes a new file.
4. Progress and cancellation are available. The source is never overwritten.

The processing path includes flexible-YUV decode, feature-point motion estimation, trajectory smoothing, border-safe NV21 warp, video encode, original audio-track remux, timestamp preservation, temporary-output cleanup, and a heap-based frame memory guard.

This is an **offline** stabilization workflow. It is not yet connected to live camera preview or the active recorder.

## Implemented source modules

- `FeatureExecutionPlanner`: NATIVE, LIVE, DEFERRED, EMULATED, and UNSUPPORTED execution states.
- `CameraCapabilityProbe`: camera size/FPS and MediaCodec size/rate preflight checks for QHD/120 requests.
- `CameraCapabilityRegistry`: per-camera Camera2 features, standard AE FPS ranges, per-video-size minimum frame duration estimates, advertised high-speed stream profiles, video encoder inventory, device memory, ABI, gyroscope and thermal inventory.
- `CaptureFpsSelector`: Java policy wired to standard Camera2 video-profile preparation. It only accepts a complete advertised AE range whose maximum fits both the configured preview/recorder stream durations and the exact-size encoder ceiling; display refresh remains separate from capture FPS.
- `CameraCapabilityReportActivity`: on-device report linked from Settings > Video > Device capabilities. High-speed support is shown as a candidate, not a validated capture mode.
- `AdaptiveProcessingBudget`: checks current memory and thermal conditions before offline stabilization and selects a lower optical-flow working size on constrained devices.
- `SparseOpticalFlowTracker`: Shi-Tomasi features, pyramidal Lucas-Kanade flow, forward/backward validation, and RANSAC similarity-motion estimation.
- Bounded tracking: input is reduced to a device-selected ceiling of 320×240, 480×360, or 640×480 with a fixed-grid feature budget; translation is scaled back to original-frame pixels.
- `MotionSmoothingFilter`: bounded-window path smoothing and crop estimate.
- `Nv21FrameWarper`: luma/chroma warp with safe crop; it rejects transforms that would expose invalid frame borders.
- `OfflineVideoStabilizer`: recorded-video decode, tracking, warp, re-encode, audio remux, cancellation, progress, and memory checks.
- `OfflineVideoStabilizationActivity`: document-picker workflow for source and destination, progress, and cancellation.

## Verification

The latest verified CI run on December 7, 2026 (run #32) passed the JVM unit-test task, Live Photo Camera2 bridge and save-recovery checks, CamGo UI checks, debug APK assembly, package identity verification, and artifact upload. The APK is a CI debug build, not physical-device certification.

[Open the latest passing CI run](https://github.com/cezii-pixel/CamGos/actions/runs/47808954114)

The offline processor retains consecutive frames for optical-flow tracking, checks encoder size/FPS support before export, rejects existing output paths, uses unique temporary files, checks SAF document identity and cache capacity, and uses API 23-compatible overflow guards. It also uses an entry-time RAM/thermal budget to choose a tracking working size or block unsafe work. The capability report includes normal camera AE FPS ranges and per-size stream-duration estimates. Automatic FPS selection is now connected to standard Camera2 H.264 video profiles when preview/recorder stream durations and exact encoder-size FPS metadata are available. The active selector accepts only a complete advertised AE range whose maximum fits the configured preview/recorder stream durations and exact encoder size-rate limits; it does not pretend a wider AE range has been clipped. Camera1 and unknown metadata remain on the existing CamcorderProfile path. The viewfinder shows the configured video dimensions and FPS target, and refreshes the EIS state as recording starts/stops. Auto Exposure may deliver a lower cadence within its advertised range, so the label is not a measurement of the resulting clip. See [CI run #32](https://github.com/cezii-pixel/CamGos/actions/runs/47808954114). Real cadence, dropped frames, codec/audio sync, thermal behavior and stabilization quality still require physical-device validation.

## Remaining work

- Real-video codec, audio-sync, and stabilization-quality tests on physical devices.
- Real-time software optical-flow stabilization for Camera1/Camera2 preview and recording. Hardware/ISP EIS is already exposed in the viewfinder where the camera reports support.
- Actual constrained high-speed capture-session validation for QHD/120.
- AI telephoto model, burst alignment/fusion, and tiled super-resolution runtime.
- Continue the complete viewfinder and capture-panel redesign; the current right-rail/HUD/graphite pass still retains several Open Camera layout and interaction structures.
- Full adaptive scheduler, including thermal monitoring while a job is running, cross-screen/process job serialization, resumable jobs and measured GPU/NNAPI execution.
- Live Photo: the Camera2 path now includes a bounded encoded-sample buffer, H.264 surface encoder, guarded preview+JPEG+encoder session, realtime shutter alignment, viewfinder toggle/state, still-save callback and a separate `_MOTION.mp4` sidecar. It is not yet a single logical gallery item, has no Camera1 fallback or audio, and has not been physically validated. See [the capture workflow](docs/WORKFLOW.md).
- API 23 legacy-device, low-memory, thermal, and storage-pressure validation.
- Release signing, privacy/security review, and GPL corresponding-source packaging.

A successful APK build and JVM tests do not prove the camera or offline codec path works on every physical device. CamGo's remains a development build, not a production release.

## Hardware truth

- Native QHD/120 requires camera stream support, encoder support, and a successful capture-session configuration.
- AI/digital zoom is not optical telephoto.
- A 12K output file is an upscale, not guaranteed 12K optical detail.
- Low-end devices must use deferred processing or show an explicit unsupported state when their memory, codec, or thermal budget is insufficient.

## Repository branches

- `main`: CI workflows and stable repository entry.
- `develop`: engineering plan, architecture, and UI specification.
- `upstream/open-camera-1.56.2`: converted official upstream history.
- `camgos/base-1.56.2`: CamGo's application and implementation branch.

## Licensing

Open Camera is GPL-3.0-or-later. Preserve upstream license and copyright notices. Distributed derivatives must meet GPL corresponding-source requirements. Audit all added dependencies, models, datasets, fonts, and assets independently.
