# CamGo's

**CamGo's** is an Android camera derivative based on the Open Camera 1.56.2 source, with a charcoal/graphite identity and an adaptive computational imaging roadmap.

## Current verified state

- Official Open Camera 1.56.2 source history is present on `upstream/open-camera-1.56.2`.
- `camgos/base-1.56.2` contains the source and CamGo's integration documents.
- A baseline upstream debug APK was built successfully in GitHub Actions.
- A separate CamGo application ID, launcher label, vector mark, and graphite color tokens have been committed to the integration branch.
- Initial capability-planning and visual-motion-estimation classes plus unit tests are committed.
- The latest CamGo test/build workflow is rerunning against the rebranded branch. The first test run stopped at a resource-linking error caused by an incomplete theme-resource snapshot; the missing colors and icon have since been committed. The next complete run is the acceptance check.

## Product direction

- Android API 23 minimum target, subject to dependency/runtime compatibility tests.
- Preserve Camera1 fallback and Camera2 where available.
- Feature-point visual stabilization with path smoothing and adaptive crop.
- AI-assisted digital telephoto and multi-frame super-resolution.
- QHD/120 FPS only when camera stream and encoder capabilities both validate the native mode.
- Deferred processing and bounded memory budgets for low-end devices.
- Minimal viewfinder-first interface using charcoal, graphite, neutral whites, and a restrained recording red.

## Universal Feature Access

A feature can be discoverable even when the device cannot execute it natively. Every request must disclose one of:

- `NATIVE`: camera/encoder hardware supports the requested capture mode.
- `LIVE`: real-time computation is measured to fit the device budget.
- `DEFERRED`: capture first, process after recording.
- `EMULATED`: synthesized output, such as interpolated frames, clearly labeled.
- `UNSUPPORTED`: no safe or technically valid execution path.

Do not label interpolated footage as native high-frame-rate capture or AI-generated detail as optical sensor detail.

## Repository branches

- `main`: workflow and stable project documentation.
- `develop`: active product plan, architecture, and UI specification.
- `upstream/open-camera-1.56.2`: converted official upstream history.
- `camgos/base-1.56.2`: CamGo's integration and implementation branch.

See `docs/PROJECT_PLAN.md`, `docs/ARCHITECTURE.md`, `docs/UI_SYSTEM.md`, and `docs/UPSTREAM.md`.

## Licensing

Open Camera is GPL-3.0-or-later. Keep upstream copyright and license notices intact. Any distributed derivative must comply with GPL source-availability and corresponding-source requirements. Audit every added dependency, model, font, dataset, and visual asset independently before release.

## Remaining acceptance work

- [ ] Complete latest CamGo unit-test run and fix any failing algorithm tests.
- [ ] Pass a rebranded debug build and retain its APK artifact.
- [ ] Integrate the optical-flow estimator into an actual offline video decode/warp/encode pipeline.
- [ ] Add adaptive crop, edge handling, frame timestamps, bounded queues, cancellation, and metadata.
- [ ] Build and validate AI telephoto and tiled super-resolution pipelines with properly licensed models.
- [ ] Test camera preview, photo, video, media saving, permissions, lifecycle, thermal behavior, and memory pressure on physical devices.
- [ ] Validate API 23 legacy behavior and newer Camera2 devices.
- [ ] Complete license, privacy, security, and release audits.

A class existing in the repository does not mean its feature is integrated into the capture pipeline. A successful CI build does not replace physical-device testing.
