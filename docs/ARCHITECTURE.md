# CamGo’s Architecture

## Architecture rule

Keep the upstream camera compatibility layer stable first. Add new behavior behind small interfaces and avoid rewriting the large preview/capture classes in one step.

## Proposed modules

```
CamGo’s
├── app/
│   ├── ui/
│   ├── viewfinder/
│   ├── settings/
│   └── navigation/
├── camera/
│   ├── capability/
│   ├── controller/
│   ├── capture/
│   └── video/
├── imaging/
│   ├── tracker/
│   ├── stabilization/
│   ├── telephoto/
│   ├── superresolution/
│   └── computational/
├── runtime/
│   ├── deviceprofile/
│   ├── memory/
│   ├── thermal/
│   └── scheduler/
├── storage/
└── diagnostics/
```

This is a target logical architecture. It is not yet the physical Gradle module layout; module boundaries will be finalized after upstream import and dependency inspection.

## Upstream components to preserve initially

- `CameraController`: compatibility contract.
- `CameraController1`: legacy backend.
- `CameraController2`: modern backend.
- `CameraControllerManager*`: camera enumeration.
- `Preview`: preserve behavior initially; extract responsibilities gradually.
- `VideoQualityHandler` and `VideoProfile`: baseline video profiles.
- `ImageSaver`: existing save pipeline.
- `HDRProcessor`: existing HDR reference implementation.
- `GyroSensor`: sensor orientation/gyro source, not a visual tracker.

## New interfaces

### CameraCapabilityProvider
Returns a per-camera immutable snapshot:
- backend and hardware level;
- supported output sizes and FPS ranges;
- high-speed stream combinations;
- stabilization modes;
- sensor and lens metadata;
- encoder compatibility result;
- tested/native/emulated/deferred availability.

### FeatureExecutionPlanner
Input: requested feature, device capability snapshot, current resource budget.

Output: one of NATIVE, LIVE, DEFERRED, EMULATED, UNSUPPORTED, with a reason code and user-facing explanation.

### FrameSource / FrameSink
Use timestamped frames, explicit pixel format, dimensions, row stride, and ownership/lifetime contract. Do not let frame buffers escape their valid lifetime.

### StabilizationEngine
Consumes timestamped frames and optional gyro samples. Produces a motion path, confidence, crop region, and stabilized frames. Must support offline processing independently from the camera UI.

### ProcessingScheduler
Bounded work queues, cancellation, thermal pause, and memory budget. Capture has higher priority than enhancement work.

## Data flow

1. Camera backend opens and publishes capability snapshot.
2. UI requests a mode.
3. FeatureExecutionPlanner validates the request.
4. Capture pipeline acquires media.
5. Optional processing job is scheduled.
6. Output is saved with metadata indicating native or computational processing.
7. Diagnostics record performance and any fallback.


## Implemented source-level components

The first implementation pass is committed on `camgos/base-1.56.2`:

- `camgos/capability/FeatureExecutionPlanner`: maps feature requests to NATIVE, LIVE, DEFERRED, EMULATED, or UNSUPPORTED with a human-readable reason.
- `camgos/capability/CameraCapabilityProbe`: checks camera video sizes/FPS ranges and MediaCodec size/rate compatibility before a native QHD/120 request is offered.
- `camgos/capability/CameraCapabilityRegistry`: builds an on-device metadata snapshot for Camera2 cameras, video/high-speed profiles, lens and stabilization characteristics, codecs, RAM/ABI, gyroscope, advertised NNAPI feature and thermal state. QHD/120 output is a preflight candidate only, not a validated capture session.
- `camgos/capability/AdaptiveProcessingBudget`: deterministic memory/thermal policy that selects a maximum optical-flow work size or blocks offline processing when the device is under unsafe resource pressure.
- `camgos/imaging/SparseOpticalFlowTracker`: grayscale Shi-Tomasi feature selection, pyramidal Lucas-Kanade tracking, forward/backward rejection, and RANSAC similarity-motion estimation.
- `camgos/imaging/MotionSmoothingFilter`: bounded-window path smoothing and a correction/crop estimate.
- `camgos/imaging/Nv21FrameWarper`: offline NV21 luma/chroma warp with minimum safe crop calculation; it rejects transforms that cannot preserve valid frame borders.
- `camgos/imaging/OfflineVideoStabilizer`: path-based post-recording decode, visual tracking, motion smoothing, border-safe frame warp, flexible-YUV encode, audio-track remux, timestamp preservation, cancellation checks, progress callbacks, temporary-output cleanup, and a heap-based frame memory guard. It is reachable from Settings > Video > Stabilize a recorded video; the user explicitly chooses the source and a separate destination.
- `camgos/CamGosCoreTest`: JVM tests for feature-mode honesty, low-memory fallback, visual translation tracking, blank-frame rejection, filter reset, adaptive tracking budgets and thermal/memory gating.
- `camgos/ui/CameraCapabilityReportActivity`: an in-app report reached from Settings > Video that separates advertised metadata from tested runtime capability.


### Offline stabilization safety invariants

- The previous decoded luma frame is retained and advanced after each encoded frame; feature tracking therefore receives consecutive frames, not a permanently null reference.
- Encoder selection requires flexible YUV input and a compatible width, height, and source FPS. An unsupported source FPS is rejected instead of silently changed.
- The user-selected destination must not already exist at the processor file-path boundary. The processor writes to a unique temporary file on the destination volume and only reports success after final rename.
- The SAF screen compares document IDs where available, rejects a source/destination alias, and checks available cache capacity before creating the encoded copy.
- Frame-buffer and storage arithmetic uses explicit overflow guards compatible with the API 23 minimum.
- These guards and the code path are compiled in CI; codec-specific behavior, audio synchronization, visual stabilization quality, and device memory pressure still require real-video tests.

The video stabilization path is now a post-recording copy workflow. It decodes recorded frames to flexible YUV, estimates visual motion, smooths the camera path, warps NV21 luma/chroma with a safe crop, re-encodes the video, and remuxes the original audio tracks. It includes cancellation checks, progress callbacks, a temporary output file, and a heap-based memory guard. This path has passed Android compilation and JVM tests, but it has not been validated against real video files on physical devices. It is not live stabilization and does not intercept Camera1/Camera2 preview frames.

The capability probe and registry are preflight checks, not guarantees that a configured camera capture session will start. Actual session configuration and recording must still be attempted and failures reported. The current report is refreshed on demand and is not a persistent capability cache.

The adaptive processing policy currently runs at offline stabilization start. It selects the feature-tracking working resolution from current memory and thermal state and blocks the job at severe thermal or very low memory thresholds. It is not yet a general-purpose scheduler, does not listen for thermal changes during a running job, and does not provide resumable work or GPU/NNAPI model execution.

## Current integration boundaries

- The upstream camera controller, preview, image saver, and recorder remain the source of truth for capture compatibility.
- New CamGo packages do not replace or fork the camera backends.
- Rebranding changes application identity and resource tokens only; it does not claim a full viewfinder redesign.
- Offline visual stabilization is available from Settings > Video; it does not run automatically after capture and is not wired into the live recorder or preview.
- AI telephoto, 12K tiled upscaling, GPU warping, and model runtime are planned, not implemented.

## Legacy safety

- Camera1 must remain usable if Camera2 initialization fails.
- Optional native libraries must fail closed without crashing the camera app.
- API-specific calls must be guarded.
- No enhancement job may block the camera thread or UI thread.
- Use bounded buffers and release camera/image resources deterministically.
