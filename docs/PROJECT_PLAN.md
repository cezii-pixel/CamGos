# CamGo’s Engineering Plan

## 1. Product goal

Build one Android camera application that exposes the same feature set across device classes while selecting an execution path appropriate to each device. This is **universal feature access**, not a promise that all hardware can perform all capture modes natively.

Primary visual direction: minimal professional camera UI, charcoal/graphite/black palette, high-contrast controls, restrained typography, and viewfinder-first layout.

## 2. Platform baseline

- Minimum target: Android API 23 (Android 6.0).
- Camera compatibility: Camera1 fallback; Camera2 when available.
- Preserve legacy capture functionality even if optional modern modules cannot load.
- Keep native libraries optional and ABI-aware.
- New dependencies must be checked for minSdk, size, license, and runtime cost before adoption.

## 3. Feature execution contract

Every feature reports one of these states:

| State | Meaning |
|---|---|
| NATIVE | Hardware capture path supports the requested mode |
| LIVE | Real-time processing meets measured frame-time and thermal budget |
| DEFERRED | Capture first, process later |
| EMULATED | Computationally synthesized output, explicitly labeled |
| UNSUPPORTED | No valid implementation for this hardware/API combination |

No feature may silently change a native capture request into an emulated output.

## 4. Work breakdown

### Phase 0: Upstream import and baseline
- Pin the official Open Camera SourceForge commit.
- Import the clean source into a dedicated upstream branch.
- If the upstream Git object format differs from GitHub's, convert the complete history using Git's fast-export/fast-import stream. Preserve source content, commit metadata, parent graph, branches, and tags; document that object IDs are rewritten by the conversion.
- Preserve original copyright and license notices.
- Add project docs to a separate CamGo's integration branch without overwriting upstream files.
- Build unchanged source and record toolchain/output.
- Verify camera preview, photo, video, media saving, permissions, and lifecycle.

**Exit gate:** reproducible baseline build and smoke-test report. Device verification is a separate gate.

### Phase 1: Product shell and rebrand
- Change application ID, namespace, display name, launcher assets, and app metadata in a dedicated commit.
- Keep all original camera behavior unchanged during rebrand.
- Implement charcoal design tokens and a new viewfinder-first shell.
- Keep legacy UI fallbacks simple and lightweight.

**Exit gate:** rebranded app builds and capture regression tests pass.

### Phase 2: Capability registry
Create a centralized capability model for each physical/logical camera:
- Camera1/Camera2 availability and Camera2 hardware level.
- Photo/video output sizes and frame-rate ranges.
- High-speed video sizes/ranges.
- Encoder MIME types, profiles, sizes, and achievable frame rates.
- Focus, flash, zoom ratio, RAW, stabilization, sensor orientation.
- RAM class, ABI, GPU support, available NNAPI delegates, and thermal state.

The registry must distinguish advertised capability from a mode that has passed a real capture validation. Include Camera2 AE FPS ranges, per-output minimum frame durations, Camera1 preview FPS ranges, CamcorderProfile video sizes/rates, encoder exact size/rate support, and display refresh as a separate preview-only property.

**Exit gate:** no unsupported mode is advertised as native.

### Phase 3: Video engine
- Enumerate supported size/FPS combinations and validate each selected output size against the camera's AE range, stream minimum frame duration, and encoder's exact size/rate capability.
- Choose the highest compatible and validated FPS **at the selected output resolution**. A panel's refresh rate must never be used as a source of camera FPS capability.
- Read display refresh only to pace preview rendering. A 60 Hz panel may display a 30 FPS camera stream with repeated frames; it cannot turn that stream into 60 FPS capture.
- Measure actual timestamp cadence and dropped frames after session startup; lower the selected rate if the real session or thermal budget cannot sustain the advertised maximum.
- Validate camera stream configuration and encoder compatibility before recording.
- Add bounded frame queues and backpressure.
- Track dropped frames, encoder failures, recording startup latency, and thermal throttling.
- Add native high-speed capture first; add interpolation as a separately labeled post-process option.

QHD/120 FPS is available natively only where the sensor/ISP, camera stream configuration, encoder, and thermal budget support it.

### Phase 3A: Live Photo and adaptive frame rate
- Save one full-resolution still photo and a paired short motion clip as one logical gallery item.
- Initial product target: approximately 3 seconds of motion, with a pre-shutter segment and a post-shutter segment. The final duration is configurable after latency and memory tests.
- Maintain a bounded rolling buffer of compressed video samples/GOPs with monotonic timestamps. Do not keep multiple seconds of full-resolution YUV frames in unbounded RAM.
- Keep the still-photo capture path independent from the motion clip's video resolution. The still may use the camera's highest validated photo size while the motion clip uses an HD video mode.
- Select the highest common stable FPS from the chosen camera output size, camera AE FPS ranges/stream durations, and exact encoder size-rate support. Resolution quality has priority by default; expose an explicit smoothness-priority trade-off only when a lower resolution is needed to obtain a higher validated FPS.
- The screen's 60/90/120 Hz refresh rate controls preview pacing only. It cannot create sensor frames or raise the saved clip's FPS.
- Audio is off by default for the motion clip; enabling it requires an explicit user choice and microphone permission.
- Camera2 pre-shutter capture uses a validated repeating session with preview, encoder output, and still-capture stream only where the camera supports that stream combination. Constrained high-speed sessions are a separate path and must not be assumed compatible with still capture.
- Camera1 compatibility is a separate milestone. If pre-shutter buffering cannot be maintained without interrupting capture, expose a clearly labeled post-shutter-only fallback or mark the full Live Photo mode unavailable. Never pretend it contains pre-shutter frames.
- Pair the still and clip using stable media identifiers/metadata, preserve orientation/timestamps, and clean up partial media if either side fails.
- No fake FPS through frame duplication/interpolation. Any future interpolation is a separate, clearly labeled computational feature.

**Exit gate:** verify the requested resolution/FPS combination on a real camera session, sustain the clip without material frame drops or thermal throttling, capture a correctly paired still, and verify the pre-/post-shutter window on Camera2 and the declared Camera1 fallback.

### Phase 3B: Viewfinder stabilization controls

- Keep hardware EIS enabled by default on fresh installs when the active camera advertises support. Preserve the user's explicit Off choice.
- Expose an in-viewfinder Video-mode control with a confirmed state read-back, a locked state while recording, and a clear unavailable state for constrained high-speed capture.
- Short press toggles hardware EIS before a recording session. Long press opens the existing-video offline stabilizer.
- EIS in a future Live Photo motion stream must be requested only after the complete preview/encoder/still stream combination is validated.
- Keep software optical-flow stabilization separate. It remains deferred until a real-time frame source, scheduler, warp path and device measurements exist.

**Exit gate:** EIS state is correct on Camera1 and Camera2, survives camera reopen, is off in unsupported high-speed sessions, and never claims live software stabilization. Physical-device validation remains required.

### Phase 3C: Active Camera2 FPS selection

- The standard Camera2 Video path now checks the configured preview and MediaRecorder output durations together with exact H.264 encoder size/rate support.
- Use only a complete camera-advertised AE range whose maximum fits the configured stream and encoder limits. Reject a wider range rather than synthesizing a clipped AE range. Camera AE may still choose a lower actual cadence within the range in response to exposure conditions.
- Keep Camera1, unknown metadata, extensions, explicit manual FPS, timelapse/slow motion, and constrained high-speed modes on their separate existing paths.
- Display the current video resolution and profile FPS target in the viewfinder. Do not use panel refresh as a capture-rate source or present the target as measured frame cadence.

**Exit gate:** build and unit tests pass; named physical devices verify the real encoded cadence, AE/session compatibility, dropped frames, and sustained thermal behavior.

### Phase 4: Tracker stabilizer
Implement a standalone processing module:
1. Timestamped frame input.
2. Feature detection (FAST or Shi-Tomasi).
3. Pyramidal Lucas-Kanade optical flow.
4. Forward/backward track validation.
5. RANSAC outlier rejection.
6. Motion estimation and confidence scoring.
7. Trajectory smoothing.
8. Adaptive crop and border policy.
9. GPU warp path with CPU/deferred fallback.
10. Optional gyro fusion after visual tracking is validated.
11. Implement post-recording decode, frame warp, re-encode, audio remux, cancellation, and bounded-memory handling.

Start with offline clips, then post-recording stabilization, then live stabilization on devices that meet measured budgets.

### Phase 5: AI telephoto
- Subject detection/tracking.
- Short burst/frame sequence acquisition.
- Frame sharpness and occlusion scoring.
- Subpixel alignment and outlier rejection.
- Multi-frame fusion.
- Quantized super-resolution models with tiled inference.
- Label output as AI-enhanced/digital zoom.

AI can infer plausible detail; it cannot recover guaranteed optical detail that the sensor never captured.

### Phase 6: Computational photography
- Multi-frame denoise.
- HDR refinement and ghost rejection.
- Night capture.
- Tone mapping and color pipeline.
- RAW/DNG workflow.
- Memory-bounded tiled processing.

### Phase 7: Adaptive runtime
- Per-feature memory budgets.
- Lazy model loading.
- Ring buffers and bounded queues.
- Thermal-aware scheduling.
- CPU/GPU/NNAPI delegate selection.
- Deferred processing and resumable jobs.
- Graceful degradation without hiding the feature.

### Phase 8: QA and release
- Unit and instrumentation tests.
- Camera1/Camera2 regression tests.
- API 23, 26, 29, 32, 34, and latest available device coverage.
- Low RAM, low storage, thermal, permission denial, camera contention, and missing-sensor tests.
- License and third-party asset audit.
- Source offer and corresponding source distribution checks.

## 5. Low-end policy

For legacy/low-end devices:
- Keep preview and capture path lightweight.
- Do not hold full-resolution frame stacks in RAM.
- Use small ring buffers and downsampled tracking frames.
- Process heavy stabilization after recording.
- Use small quantized AI models or mark the AI mode unavailable if memory/compute requirements cannot be met safely.
- Never allow an enhancement job to block camera capture.
- Cancel or pause background processing when thermal/memory limits are exceeded.

J2 Prime-class devices are compatibility targets for basic camera access and deferred/lightweight features, not a promise of native QHD/120 FPS.

## 7. Verified implementation ledger (December 7, 2026)

### Built and tested in CI
- Official Open Camera 1.56.2 source imported into its own upstream branch.
- CamGo integration branch created without overwriting the upstream README.
- CamGo application ID, launcher label, vector camera icon, and graphite color resources.
- Feature execution planner and camera/encoder QHD120 preflight probe.
- Sparse visual motion tracker using Shi-Tomasi, pyramidal Lucas-Kanade, forward/backward validation, and RANSAC.
- Tracking workload bounded to a device-selected maximum working frame (320×240, 480×360, or 640×480) and fixed-grid feature candidate budget; translation is mapped back to original-frame pixels.
- Motion path smoothing and crop estimate.
- NV21 luma/chroma frame warper with automatic safe crop and a hard rejection when borders cannot be preserved.
- CI run #32 passed the JVM unit-test task, viewfinder/EIS/FPS checks, Live Photo buffer, Camera2 surface bridge, still-save failure recovery and CamGo UI checks, debug APK assembly, package identity and artifact upload.
- Post-recording stabilization workflow added to Settings > Video, with Storage Access Framework source/output selection, background processing, progress, and cancellation. The original video is kept unchanged.
- Offline visual tracking now advances the previous-frame reference on every decoded frame, so the optical-flow estimator receives consecutive frames.
- Export refuses an existing destination, uses a unique same-volume temporary file, and marks success only after final rename; a failed export cannot delete a pre-existing user file.
- SAF source/destination comparison checks document IDs, and processing checks available cache space before allocating the encoded copy.
- Encoder selection validates both frame dimensions and source frame rate; it no longer silently clamps export FPS to 120. Buffer overflow checks in CamGo modules are compatible with API 23.
- `CameraCapabilityRegistry` reads per-camera facing, Camera2 level, normal AE FPS ranges, per-video-size minimum frame durations, constrained high-speed size/FPS profiles, focal lengths, zoom, flash, autofocus, RAW, OIS/EIS, plus device ABI, memory, gyroscope, advertised NNAPI feature and thermal state.
- `CaptureFpsSelector` is wired to standard Camera2 H.264 video profiles when exact preview/recorder stream durations and encoder size/rate metadata are available. It only sends a full AE range that fits the two ceilings. This has passed source/CI validation only; no physical camera cadence has been verified.
- Settings > Video > Device capabilities opens an on-device report. QHD/120 is presented only as a camera + H.264 encoder preflight candidate; it is not marked Native until a real constrained high-speed session and sustained recording pass.
- `AdaptiveProcessingBudget` samples available RAM, app memory class, low-RAM status and thermal state before offline stabilization. It selects a 320×240, 480×360 or 640×480 tracking ceiling, permits one queued heavy task per workflow, and blocks when memory or thermal status is unsafe.
- `SparseOpticalFlowTracker` and `OfflineVideoStabilizer` accept the adaptive tracking ceiling without changing output video dimensions.
- `FeatureExecutionPlanner` no longer infers live AI telephoto, 12K super-resolution, frame interpolation or live stabilization from GPU/NPU/RAM alone; unfinished runtimes return UNSUPPORTED.

CI evidence (run #32): https://github.com/cezii-pixel/CamGos/actions/runs/47808954114

Run #32 passed the Gradle JVM unit-test task, all static workflow checks, debug APK assembly, and package identity verification; it uploaded artifact `16054762114`. APK size: `6,111,185` bytes. APK SHA-256: `7683bbc4cb5caaef4000cec485ff40bff139b0d1a6705d515578c703eb82a4e2`. Package ID: `com.camgos.camera`; label: `CamGo’s`; version: `0.1.0-dev`. This run is a CI source/build result, not physical-device certification.

This run passed capability/adaptive-runtime, active Camera2 FPS, viewfinder state, Live Photo buffer and surface bridge, still-save recovery, right-rail UI and graphite theme checks, the JVM unit-test task, debug APK assembly, package identity verification and artifact upload. It is a CI build result, not physical-device validation.

### Still not integrated or device-verified
- The offline pipeline has only passed CI compilation and JVM tests; codec combinations, audio remux, output sync, and visual quality still need real-file and physical-device testing.
- Hardware/ISP EIS is exposed through the viewfinder control for standard video and the compatible Camera2 Live Photo path. The real-time software optical-flow stabilizer is not connected to Camera1/Camera2 preview or recording; it remains deferred.
- QHD/120 has only a camera/encoder preflight probe; no constrained high-speed capture session or physical recording test is implemented.
- AI telephoto and tiled 12K super-resolution models/runtime are not included.
- Live Photo now has a viewfinder toggle and state owner, bounded H.264 sample buffer, Camera2 preview+JPEG+encoder session attach/rollback, realtime shutter timestamp, automatic EIS request/restore, still-save callback, and a separate `_MOTION.mp4` sidecar writer. Still outstanding: one logical gallery item with pairing metadata/playback, Camera1 fallback, audio opt-in, and named-device stream validation.
- A first CamGo viewfinder pass now adds the brand/status HUD, default right-side quick-control rail, uniform graphite surfaces, compact mode controls, Live Photo state and EIS control. The capture pipeline, zoom/focus/exposure overlays and many preference pages still reuse Open Camera layout/interaction structures; the full redesign remains open.
- The capability registry is a metadata/preflight inventory, not a completed camera session validator. Standard AE FPS ranges and per-size stream duration are now inventoried; high-speed candidates still require a constrained Camera2 session, compatible encoder configuration and sustained capture testing.
- Automatic FPS is integrated only for standard Camera2 H.264 video with complete metadata. Camera1, unknown stream duration, extensions, manual FPS, slow-motion/timelapse and constrained high-speed remain on separate existing paths. Live Photo camera-session integration is now present for supported Camera2 combinations, but remains unverified on physical devices; Camera1 fallback is unsupported.
- Adaptive runtime is an initial entry-time RAM/thermal guard and tracking-resolution selector. It is not yet a process-wide scheduler, thermal callback controller, resumable job queue, or GPU/NNAPI execution manager.
- No physical-device test has been run from this environment. API 23 legacy devices and low-memory hardware remain unverified.

These are explicit remaining tasks, not claims of completed behavior. A development APK passing CI is not a production-ready release.

## 6. Definition of done

- PLANNED: scoped, not implemented.
- IMPLEMENTED: code exists, not necessarily validated.
- BUILT: compilation succeeded.
- TESTED: relevant tests passed on stated environment.
- DEVICE-VERIFIED: tested on a named physical device.
- BLOCKED: dependency or hardware prevents completion.

Never report IMPLEMENTED as TESTED.
