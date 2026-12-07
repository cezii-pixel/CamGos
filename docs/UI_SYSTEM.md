# CamGo’s UI System

## Design direction

A restrained professional camera interface inspired by dedicated camera equipment and minimalist camera apps. The design must be recognizably CamGo’s, not a reproduction of Leica trademarks, logos, proprietary icons, or exact screen layouts.

## Palette

| Token | Value | Use |
|---|---|---|
| `canvas` | `#101113` | Main app background |
| `surface` | `#191B1F` | Control trays |
| `surfaceRaised` | `#24272C` | Menus and selected surfaces |
| `graphite` | `#34383E` | Secondary controls |
| `line` | `#454A52` | Hairline separators |
| `textPrimary` | `#F2F3F4` | Main labels |
| `textSecondary` | `#A6ABB2` | Metadata |
| `accent` | `#D7D9DC` | Neutral active state |
| `record` | `#D94B4B` | Recording state only |

Avoid heavy gradients, decorative cards, oversized buttons, neon colors, and excessive borders.

## Viewfinder layout

The camera viewfinder is the product surface, not a background for a generic
control dashboard. Keep the sensor image dominant and let the controls sit
quietly at the edges.

- A restrained top fade supports the CamGo’s wordmark and current capture state.
- A lower fade protects the shutter and mode controls against bright scenes.
- The default camera layout places a compact graphite control rail on the right;
  the existing left/top placement remains available as an accessibility and
  orientation preference.
- Secondary mode and camera controls share the same 52dp sizing and surface
  treatment; the 90dp shutter remains the primary control.
- The primary shutter remains the only oversized control. Camera switch,
  gallery, settings and stabilizer controls stay secondary.
- The stabilizer icon appears only in Video mode. A short press toggles the
  camera's advertised hardware EIS before recording. The current state is
  mirrored in the viewfinder label and accessible description.
- A long press on the stabilizer opens the offline stabilizer for an existing
  video. The original file remains untouched.
- While recording, the EIS setting is read-only. High-speed capture reports
  that hardware EIS is unavailable for that mode instead of displaying a false
  active state.
- The UI uses no heavy blur, permanent card grid, animated decoration or
  high-cost overlays. It remains usable on API 23 and lower-memory devices.

## Capture format indicator

- In Video mode, show the selected output dimensions and configured video-profile FPS target beneath the mode and stabilization state.
- Read the value from the active `VideoProfile`, not from display refresh metadata. This is the requested profile target, not a capture-timestamp measurement; Auto Exposure may deliver a lower cadence within the selected AE range.
- Hide the line in Photo mode and when the camera has no valid video profile.
- Refresh it after camera setup, switching Photo/Video mode, and recording start/stop.

## Interaction

- Controls must be thumb reachable and maintain 48dp touch targets where
  practical.
- Active states must be obvious without relying only on color.
- Taps and transitions should be fast and restrained.
- Avoid blocking dialogs during capture.
- Show a concise explanation when a requested mode is deferred or emulated.
- A stabilizer request is not proof that every resolution/FPS session supports
  EIS. High-speed mode is explicitly handled as unavailable until a compatible
  session is implemented and device-verified.

## Accessibility and legacy performance

- Minimum 48dp touch targets where practical, without visually inflating the shutter UI.
- Dynamic type and Android accessibility labels.
- Avoid complex blur, live shader layers, and excessive animation on API 23 devices.
- Reduce nonessential animation under low-power or thermal pressure.
- Preserve contrast in bright outdoor conditions.



## On-device capability report

Settings > Video > **Device capabilities** opens a compact, scrollable report using the same charcoal palette and restrained type hierarchy. It lists each Camera2 camera's level, facing, focal lengths, video sizes, high-speed profiles, flash/focus, RAW, OIS/EIS and digital zoom, along with app memory class, available RAM, ABI, gyroscope and thermal state.

The report labels QHD/120 information as a **preflight candidate** only. It explicitly states that camera-session creation and sustained recording have not been validated. AI telephoto, 12K tiled super-resolution, live stabilization and GPU/NNAPI inference remain unavailable until their real processing paths are integrated and tested.


## Live Photo and FPS presentation

- Show the compact Live Photo toggle only in standard Camera2 Photo mode when the camera can report realtime sensor timestamps and the preview + JPEG + encoder stream combination passes capability preflight. External camera intents, Camera1, extensions and incompatible stream combinations hide the toggle.
- Show distinct Off, Warming, Ready, Capturing, Saving and Unavailable states. Disable the toggle while a shutter window or companion write is pending.
- The still remains the primary image at the highest supported photo size. The paired motion segment uses a separately selected HD video resolution and the highest validated camera/encoder frame rate for that resolution.
- Display capture rate and screen refresh as different facts. Do not label a 60 Hz screen as a 60 FPS camera. Example: on a device with 720p30 capture, show **720p · 30 FPS** even if its display refresh is 60 Hz.
- A mode that trades 1080p for 720p to obtain a higher FPS must communicate the resolution change before capture. Default priority is image quality, not maximum number at any cost.
- The preview may be paced to the panel refresh rate; the saved clip FPS follows the validated camera stream and encoder.
- The current Camera2 path collects an approximately 1.5-second pre-shutter and 1.5-second post-shutter window. It saves the full-resolution still plus a separate same-folder `_MOTION.mp4` sidecar; the two files are not yet exposed as one logical gallery item.
- Camera1 fallback and microphone audio are not implemented. Do not display either as available.
- Do not show fabricated FPS, frame interpolation, or AI enhancement labels for duplicated frames.

## Post-recording stabilization screen

The video settings entry **Stabilize a recorded video** opens a focused task screen, not a new camera mode:

- A clear source-video row with a document picker.
- A separate output destination picker. The output is a new MP4 copy; the original is never overwritten.
- A slim horizontal progress indicator, one concise status line, and a cancellation action during processing.
- A restrained graphite surface, neutral light primary action, compact sentence-case labels, and no decorative cards or animated chrome.
- The source and destination use Android's Storage Access Framework. File copying and codec work happen on a background executor.
- Failure messages name the actual limitation, such as an unsupported YUV codec path or insufficient memory, and leave the original file unchanged.

The offline screen exposes post-recording visual stabilization only. The viewfinder
control toggles the camera's advertised hardware EIS. Software optical-flow
stabilization is a separate deferred feature and must not be presented as a live
control until its real-time frame path is integrated and measured. The Camera2
Live Photo owner currently requests hardware EIS when the camera advertises it,
then restores the prior EIS state when Live Photo is disabled or the camera is
closed. Physical camera/encoder cadence and visual quality remain unverified.
