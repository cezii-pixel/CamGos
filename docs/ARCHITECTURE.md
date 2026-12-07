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

### Capture FPS selection

For each video resolution, build one candidate from the camera's advertised AE FPS ranges and the minimum frame durations of every configured output stream. Intersect that with the encoder's exact `areSizeAndRateSupported(width, height, fps)` checks. Use the maximum common rate only as a preflight choice; validate the actual configured session and inspect output timestamps for dropped/late frames. If the display refresh is 60 Hz and camera/encoder support only 30 FPS, the saved video stays 30 FPS. The preview may repeat each camera frame across display refresh cycles. If the capture path can sustain 90 FPS while the screen is 60 Hz, the file may remain 90 FPS while preview presentation is limited to the display cadence.

`CONTROL_AE_TARGET_FPS_RANGE` and output stream minimum frame durations are both constraints. Do not set a 60 FPS request and assume a 60 FPS result if the configured stream durations only permit 30 FPS.

### Live Photo pipeline

1. Maintain a short rolling buffer of compressed encoder samples with their presentation timestamps and key-frame boundaries; keep memory bounded.
2. At shutter, capture the still at the selected photo resolution and snapshot the buffered pre-shutter window.
3. Continue encoding the post-shutter window for the remaining configured duration.
4. Finalize a short motion clip, remux optional user-enabled audio, preserve orientation and timestamps, and atomically pair it with the still in the media index.
5. If Camera2 cannot configure preview + encoder + still outputs together, use an explicitly labeled fallback or mark full Live Photo unsupported. Do not rely on constrained high-speed sessions unless their stream combination and still capture are verified.
6. On legacy Camera1, pre-shutter buffering is a separate validation path. A post-shutter-only fallback must be labeled as such.

#### Implemented buffer foundation

`LivePhotoSampleBuffer` is the first isolated part of this pipeline. It accepts already-encoded access units, requires a key frame at the head of the rolling window, enforces monotonic presentation timestamps, and trims old samples only when a later key frame is available. It creates one pre-/post-shutter capture window at a time, shares immutable sample payloads with the capture snapshot, enforces one combined byte budget, and exposes completion/failure/abort state.

This class is deliberately not a camera feature on its own. No Camera2 output surface feeds it yet; it does not own a MediaCodec encoder, MediaMuxer, still capture, MediaStore pairing, audio track, or UI toggle. The ten JVM tests use synthetic encoded sample payloads and validate the buffer contract only, including late encoder callback alignment and the combined pre-roll plus post-roll duration cap.

`LivePhotoEncoder` now configures an H.264 surface-input encoder and forwards encoded access units into the bounded buffer. It marks the still shutter with Camera2's sensor timestamp and delivers completed capture windows on the main thread. `LivePhotoVideoMuxer` writes a completed window into an MP4 sidecar with rebased monotonic timestamps, orientation hint, a same-directory temporary file, cancellation checks and no-overwrite commit semantics.

`CameraController2` now exposes a guarded surface attachment path. It configures preview + JPEG still + MediaCodec surface in one normal photo capture session, adds the encoder surface to the repeating request, and reports the sensor timestamp for standard still captures. The surface is rejected for Camera1, Camera2 extensions, constrained high-speed, RAW and burst states. If the camera rejects the three-output combination, the controller attempts to reconstruct the ordinary preview session.

The encoder and surface bridge remain library components only. No user-facing toggle owns their lifecycle yet, and no saved JPEG/MP4 pair is published to the gallery. Real camera session compatibility remains device-dependent and unverified.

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
- `camgos/capability/CameraCapabilityRegistry`: builds an on-device metadata snapshot for Camera2 cameras, standard AE FPS ranges, per-size video stream minimum frame durations, high-speed profiles, lens and stabilization characteristics, codecs, RAM/ABI, gyroscope, advertised NNAPI feature and thermal state. QHD/120 output is a preflight candidate only, not a validated capture session.
- `camgos/capability/CaptureFpsSelector`: preflight selector that chooses the highest compatible FPS at a selected resolution while keeping panel refresh rate separate. The selector is covered by unit tests but is not yet wired into Preview/recording.
- `camgos/capability/AdaptiveProcessingBudget`: deterministic memory/thermal policy that selects a maximum optical-flow work size or blocks offline processing when the device is under unsafe resource pressure.
- `camgos/capability/CaptureFpsSelector`: pure-Java preflight policy that intersects camera AE FPS ranges, the slowest minimum frame duration in the selected stream set, and the encoder's exact size/rate ceiling. Display refresh is returned as a separate preview pacing value and never raises capture FPS.
- `camgos/imaging/SparseOpticalFlowTracker`: grayscale Shi-Tomasi feature selection, pyramidal Lucas-Kanade tracking, forward/backward rejection, and RANSAC similarity-motion estimation.
- `camgos/imaging/MotionSmoothingFilter`: bounded-window path smoothing and a correction/crop estimate.
- `camgos/imaging/Nv21FrameWarper`: offline NV21 luma/chroma warp with minimum safe crop calculation; it rejects transforms that cannot preserve valid frame borders.
- `camgos/imaging/OfflineVideoStabilizer`: path-based post-recording decode, visual tracking, motion smoothing, border-safe frame warp, flexible-YUV encode, audio-track remux, timestamp preservation, cancellation checks, progress callbacks, temporary-output cleanup, and a heap-based frame memory guard. It is reachable from Settings > Video > Stabilize a recorded video; the user explicitly chooses the source and a separate destination.
- `camgos/CamGosCoreTest`: JVM tests for feature-mode honesty, low-memory fallback, visual translation tracking, blank-frame rejection, filter reset, adaptive tracking budgets and thermal/memory gating.
- `camgos/ui/CameraCapabilityReportActivity`: an in-app report reached from Settings > Video that separates advertised metadata from tested runtime capability, including standard AE FPS ranges and per-output stream-duration estimates.


### Offline stabilization safety invariants

- The previous decoded luma frame is retained and advanced after each encoded frame; feature tracking therefore receives consecutive frames, not a permanently null reference.
- Encoder selection requires flexible YUV input and a compatible width, height, and source FPS. An unsupported source FPS is rejected instead of silently changed.
- The user-selected destination must not already exist at the processor file-path boundary. The processor writes to a unique temporary file on the destination volume and only reports success after final rename.
- The SAF screen compares document IDs where available, rejects a source/destination alias, and checks available cache capacity before creating the encoded copy.
- Frame-buffer and storage arithmetic uses explicit overflow guards compatible with the API 23 minimum.
- These guards and the code path are compiled in CI; codec-specific behavior, audio synchronization, visual stabilization quality, and device memory pressure still require real-video tests.

The video stabilization path is now a post-recording copy workflow. It decodes recorded frames to flexible YUV, estimates visual motion, smooths the camera path, warps NV21 luma/chroma with a safe crop, re-encodes the video, and remuxes the original audio tracks. It includes cancellation checks, progress callbacks, a temporary output file, and a heap-based memory guard. This path has passed Android compilation and JVM tests, but it has not been validated against real video files on physical devices. It is not live stabilization and does not intercept Camera1/Camera2 preview frames.

The capability probe and registry are preflight checks, not guarantees that a configured camera capture session will start. The display refresh rate is a presentation property only; it does not increase sensor readout, ISP throughput, or encoder capacity. Actual session configuration and recording must still be attempted and failures reported. The current report is refreshed on demand and is not a persistent capability cache.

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
