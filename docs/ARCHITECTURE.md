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

## Legacy safety

- Camera1 must remain usable if Camera2 initialization fails.
- Optional native libraries must fail closed without crashing the camera app.
- API-specific calls must be guarded.
- No enhancement job may block the camera thread or UI thread.
- Use bounded buffers and release camera/image resources deterministically.
