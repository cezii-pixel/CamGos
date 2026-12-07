# CamGo’s Capture Workflow

This document defines the intended capture flow for the camera app. It is an implementation contract, not a claim that every step has shipped.

## 1. Open camera and build a capability snapshot

1. Keep the existing Open Camera Camera1 fallback and Camera2 path intact.
2. Enumerate each camera's facing, output sizes, photo sizes, supported video profiles, normal AE FPS ranges, high-speed size/FPS pairs, stabilization features, focus, flash, RAW, focal lengths and zoom.
3. Read each relevant output stream's minimum frame duration. For a session with multiple outputs, use the slowest configured stream duration as one of the frame-rate limits.
4. Enumerate hardware video encoders and test the exact output dimensions and candidate FPS against the selected encoder. A broad codec range is not proof that a particular resolution/FPS pair works.
5. Read display refresh rate separately. It is presentation metadata for preview pacing, not a camera capability.
6. Refresh resource information before expensive work: available RAM, app memory class, low-RAM state and thermal state.

## 1A. Video stabilization behavior

- Fresh installs request hardware EIS by default when the active camera advertises it. An explicit user choice to turn EIS off is preserved.
- A compact stabilizer control lives on the camera viewfinder in Video mode. Short press toggles EIS before recording; long press opens the offline stabilizer for a saved clip.
- The control reads back the camera controller's applied state. A stored preference alone is not displayed as proof that EIS is active.
- The toggle is locked during recording because the Camera2 stabilization request may be a session-level setting.
- Constrained high-speed video is treated separately. CamGo clears the EIS request before that session and labels hardware stabilization unavailable; it does not leave a misleading active indicator.
- Hardware EIS is distinct from CamGo's deferred software optical-flow stabilizer. The offline processor remains an export workflow, not live stabilization.
- Live Photo is not camera-integrated yet. A bounded encoded-sample buffer foundation now exists in `LivePhotoSampleBuffer`; it handles keyframe-aligned pre-roll and bounded post-roll collection. The Camera2 encoder surface, still-output session, muxer, paired media save and Camera1 fallback are still outstanding. EIS may be requested only after the actual preview + encoder + still-output combination is validated.

## 1B. Active automatic FPS selection

- Standard Camera2 video sessions now calculate a capture ceiling from the currently configured preview output duration, the chosen MediaRecorder output duration, and an exact H.264 encoder size/rate query.
- The selector uses the camera's reported AE ranges. The requested range remains the exact original range advertised by the camera; the selected capture cadence is separately capped by stream duration and encoder support.
- The selected profile FPS target is written to the active VideoProfile. The Camera2 request uses only a complete advertised AE range whose maximum fits both the configured stream-duration ceiling and exact encoder-size rate ceiling. It does not invent or clip an AE range. Auto Exposure may choose a lower cadence inside the range to preserve exposure, so the profile value is a target, not a measured output.
- The policy runs only for standard Camera2 H.264 video with complete stream and encoder metadata. Camera1, unknown stream durations, extensions, explicit manual FPS, timelapse/slow motion, and constrained high-speed sessions keep their existing behavior.
- This is a real request-path integration, not proof of sustained hardware output. Device capture timestamps, dropped frames, session failures, and thermal behavior still require physical-device validation.

## 2. Choose a capture mode and frame rate

For a chosen resolution, the preflight selection is the intersection of:

- The camera's advertised FPS/AE range for that output mode.
- The minimum frame duration of every configured camera output stream.
- The encoder's exact support for the selected dimensions and FPS.
- The application's current memory/thermal policy.

Choose the highest compatible candidate at that resolution, then validate the actual camera session. Read captured frame timestamps and encoded presentation timestamps to measure real cadence and dropped frames. If sustained capture is below target or thermal pressure rises, step down to the next compatible candidate and explain the change.

### Display refresh is a different clock

- The saved clip FPS follows the camera sensor/ISP pipeline, configured stream combination and encoder.
- Display refresh controls how often the preview can be presented.
- A 60 Hz screen cannot turn a 30 FPS camera into a 60 FPS camera. The same camera frame may be presented across multiple display refresh cycles.
- A camera/encoder combination that truly supports 90 FPS may save a 90 FPS clip even when the screen refreshes at 60 Hz; preview presentation is then paced to the panel.
- Never duplicate frames or interpolate them silently to claim a higher native capture rate.

Example: if a legacy device's validated video mode is 1280×720 at 30 FPS, CamGo’s records that motion at 720p30 even if the panel runs at 60 Hz. A higher refresh display does not change the recording mode.

## 3. Live Photo: intended user flow

### Default output

A Live Photo is one logical gallery item containing:

1. A full-resolution still image captured by the photo path.
2. A paired short motion clip, initially targeted at about three seconds.
3. A timestamp/orientation relationship so the still and motion segment remain synchronized.

The still image does not inherit the motion clip's HD resolution. The still uses the highest validated photo output; the motion clip uses a separately selected HD video mode.

### Capture sequence

1. User enables Live Photo. Show a quiet active indicator and buffer warm-up state.
2. CamGo starts a bounded rolling buffer of compressed video samples with monotonic timestamps and key-frame boundaries. Never retain seconds of full-resolution raw YUV frames in an unbounded in-memory array.
3. On shutter press, mark the shutter timestamp, capture the full-resolution still, and preserve the configured pre-shutter portion of the rolling buffer.
4. Continue recording the post-shutter portion until the target motion duration is reached.
5. Finalize the motion clip, preserve timestamps and orientation, pair it with the still, and commit both atomically to the media index.
6. If either the still or motion segment fails, remove partial companion output or preserve the still as an ordinary photo with a clear status. Never leave a broken pair that looks like a completed Live Photo.

Initial target: approximately 1.5 seconds before and 1.5 seconds after shutter. Duration and encoder GOP strategy must be validated for shutter latency, first-frame accuracy, memory use and file size before the default is locked.

### Image quality and FPS policy

- Default priority is quality: keep the chosen HD motion resolution (prefer a supported 1080p profile; use 720p as the HD baseline on constrained hardware), then select its highest compatible stable FPS.
- Offer a clearly named smoothness-priority option only when the user accepts a lower resolution for a higher validated FPS. Show the chosen resolution and FPS before capture.
- If the camera/encoder only support 720p30, Live Photo motion stays 720p30. Do not promote it to 60 FPS because the screen is 60 Hz.
- If the camera can sustain 60 FPS at the selected resolution and the encoder also supports it, use the matching camera request and encoder configuration after capture-session validation.
- If the camera can sustain a rate above the screen refresh, save the true supported clip rate and pace preview independently.
- Runtime frame-drop and thermal monitoring may lower the selected rate to the next compatible mode. The UI must disclose that the rate changed.
- No hidden frame interpolation, duplicated-frame padding or AI-enhancement label.

### Audio and privacy

- Motion-clip audio is off by default.
- Audio capture starts only when a user explicitly enables it and grants microphone permission.
- If audio is unavailable or denied, the motion clip may remain silent; do not block a still photo.

## 4. Camera backend support and fallback rules

### Camera2

Full pre-shutter Live Photo requires a capture session that can keep preview, a rolling encoder output and a still-photo output configured together. Verify the actual stream combination per camera and device.

Constrained high-speed capture is a separate mode. Do not assume it is interchangeable with the normal recording session or compatible with concurrent still capture. Use it only after its stream combination and shutter behavior pass device tests.

### Camera1

Legacy support is a separate milestone. Investigate a bounded encoded ring/segment strategy without opening the camera twice or interrupting the active preview. If reliable pre-shutter frames are not available, either:

- Expose a clearly named post-shutter-only motion fallback, or
- Mark full Live Photo unsupported on that backend.

Never call a post-shutter-only clip a full pre-/post-shutter Live Photo.

## 5. UI contract

- Place a compact Live Photo toggle near the photo shutter controls.
- State is explicit: Off, Buffering, Ready, Capturing, Saving, Complete, or Unavailable.
- Show motion resolution and the configured profile FPS target as separate facts. Do not present the target as a measured sensor cadence.
- Show preview refresh rate only in diagnostics, not as a substitute for recording FPS.
- When smoothness-priority changes resolution, display the actual resolution/FPS combination.
- Keep Live Photo controls out of the video high-speed mode rail unless that separate recording mode is also implemented.
- Audio is opt-in, not silently captured.

## 6. Validation workflow

1. Unit-test the FPS selection intersection: camera range, configured stream duration, encoder exact size/rate ceiling, and independent display refresh.
2. Verify Camera1 and Camera2 capability snapshots on named physical devices.
3. Configure the real preview + encoder + still output session. Record session creation failures as unsupported combinations rather than silently guessing.
4. Verify timestamps and actual encoded frame cadence at each output resolution.
5. Verify Live Photo pre-shutter window, shutter alignment, post-shutter duration and paired still quality.
6. Verify storage cleanup after cancellation, permission denial, encoder failure, camera contention and process interruption.
7. Run long-duration/thermal tests, low-memory tests and battery/temperature checks.
8. Test audio-off and explicit audio-on flows separately.
9. Do not mark a backend or resolution/FPS pair DEVICE-VERIFIED until it passes on a named physical device.

## 7. Current implementation status

- Implemented: capability report reads Camera2 standard AE FPS ranges, per-video-size output minimum frame duration estimates, high-speed profiles, encoder declarations and device resource data.
- Implemented: `CaptureFpsSelector` active policy is wired into standard Camera2 H.264 video-profile preparation. It combines preview + recorder output durations with exact encoder-size FPS support, then chooses only a complete camera-advertised AE range whose maximum fits both limits. It rejects wider AE ranges rather than inventing a clipped one. Panel refresh remains independent from saved capture FPS.
- Unit tests: the FPS suite covers display/capture separation, stream and encoder ceilings, unknown metadata, rejection of wider AE ranges, and selection of a separate full advertised range that fits the limits. The Gradle JVM unit-test task passed in CI run #25.
- Passed in CI run #25: the JVM unit-test task, all static workflow checks, debug APK assembly, package identity verification, and artifact upload.
- Partially integrated: automatic FPS selection is connected to the standard Camera2 video profile and AE request path when stream and encoder metadata are complete. Camera1 and unknown-metadata fallbacks retain the original CamcorderProfile. Physical-device cadence and thermal validation remain outstanding.
- Implemented foundation only: `LivePhotoSampleBuffer` stores already-encoded samples within duration/byte budgets, trims only at GOP/keyframe boundaries, snapshots a keyframe-aligned pre-shutter window, collects post-shutter samples, and fails closed on memory-budget or timestamp violations. Ten JVM tests cover this behavior, including API 23-safe timestamp overflow, single-window memory ownership, delayed encoder callbacks, and the total pre-roll plus post-roll duration cap.
- Implemented components: `LivePhotoEncoder` configures a surface-input H.264 encoder and aligns shutter using a Camera2 sensor timestamp; `LivePhotoVideoMuxer` writes a completed encoded window to a new MP4 sidecar using a same-directory temporary file and no-overwrite finalization. `CameraController2` now has a guarded surface attach/detach hook that attempts preview + JPEG + encoder in one standard session, forwards the still shutter timestamp, and restores the prior preview when the stream combination fails. `Preview` exposes this hook; Camera1 returns unsupported.
- Not integrated/device-verified: a user-facing Live Photo toggle/owner that creates and disposes the encoder, connects its surface through `Preview`, starts the buffer from the Camera2 shutter callback, and exports the MP4 beside the saved still; gallery pairing, audio option, Camera1 fallback, physical device stream-combination validation and full shutter-to-media workflow.
- Not device-verified: real camera FPS, simultaneous stream combinations, sustained frame cadence, audio sync, thermal behavior and Live Photo quality. The buffer tests use synthetic encoded samples, not camera-produced access units.
