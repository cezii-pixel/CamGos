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
- Live Photo is integrated for compatible Camera2 photo sessions: the viewfinder toggle creates a bounded H.264 surface encoder, attaches it to the existing preview + JPEG capture session, and aligns the motion window to the Camera2 shutter timestamp. It is hidden for Camera1, external capture intents, extensions, video mode, and stream combinations without realtime sensor timestamps or complete duration/encoder metadata.
- Live Photo enables hardware EIS temporarily when the active camera advertises it, then restores the previous EIS state when the mode is disabled or camera is closed. This is distinct from the deferred software optical-flow stabilization runtime.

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

## 3. Live Photo: current Camera2 capture flow

### Default output

The current implementation captures a full-resolution still and a short H.264 motion window (about three seconds total, with 1.5 seconds before and after the shutter). It writes the still through the normal photo path and saves the motion clip as a separate `_MOTION.mp4` sidecar beside the still. The pair is timestamp-aligned, but it is not yet represented as one logical gallery item with embedded pairing metadata.

The still image does not inherit the motion clip's HD resolution. The still uses the highest validated photo output; the motion clip uses a separately selected HD video mode.

### Capture sequence

1. User enables Live Photo when the active Camera2 stream combination passes preflight. The viewfinder shows Warming until the keyframe-aligned buffer has a full pre-roll window, then Ready.
2. CamGo keeps a bounded rolling buffer of already-encoded H.264 samples, trims on GOP/keyframe boundaries and never retains full-resolution raw YUV seconds in memory.
3. On shutter press, the Camera2 realtime sensor timestamp marks the motion window while the standard photo path captures the still.
4. The encoder collects the post-shutter window until its target duration is complete.
5. Once both outputs exist, the MP4 muxer finalizes a sidecar using a temporary file and no-overwrite commit; the writer saves it beside the still through File, SAF or MediaStore.
6. If the still cannot be saved, the pending motion pair is reset. If the MP4 write fails, the still remains intact and the UI reports that only the still was saved.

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

- Place a compact Live Photo toggle in the Photo viewfinder header; only show it for compatible Camera2 sessions.
- State is explicit: Off, Warming, Ready, Capturing, Saving or Unavailable.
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
- Unit tests: the FPS suite covers display/capture separation, stream and encoder ceilings, unknown metadata, rejection of wider AE ranges, and selection of a separate full advertised range that fits the limits. The Gradle JVM unit-test task passed in CI run #32.
- Passed in CI run #32: the JVM unit-test task, all static workflow checks, debug APK assembly, package identity verification, and artifact upload. The workflow also verifies the Live Photo Capturing/Saving states and recovery from a failed still save.
- Partially integrated: automatic FPS selection is connected to the standard Camera2 video profile and AE request path when stream and encoder metadata are complete. Camera1 and unknown-metadata fallbacks retain the original CamcorderProfile. Physical-device cadence and thermal validation remain outstanding.
- Implemented and unit-tested: `LivePhotoSampleBuffer` stores encoded samples inside duration/byte budgets, trims only at GOP/keyframe boundaries, snapshots the 1.5-second pre-shutter window, collects the 1.5-second post-shutter window, and fails closed on memory/timestamp violations. Its JVM tests use synthetic encoded samples, not camera-produced access units.
- Integrated, CI-built: `LivePhotoEncoder` creates a surface-input H.264 encoder; `CameraController2` tries the existing preview + JPEG + encoder session and rolls back when rejected; Camera2 shutter timestamps start the ring-buffer capture; `Preview` owns the encoder and temporarily requests/restores hardware EIS; the viewfinder exposes Off/Warming/Ready/Capturing/Saving states; `ImageSaver` calls back only after a standard still is committed; `LivePhotoMediaPairWriter` writes a separate `_MOTION.mp4` sidecar.
- Still outstanding: a single logical gallery object/pairing metadata and in-gallery motion playback, Camera1 fallback, audio opt-in, and named-device validation of session compatibility, shutter alignment, actual FPS, thermal behavior and visual quality.
- Not device-verified: real camera FPS, simultaneous stream combinations, sustained frame cadence, audio sync, thermal behavior and Live Photo quality. The buffer tests use synthetic encoded samples, not camera-produced access units.
