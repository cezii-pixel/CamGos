# CamGo's

**CamGo's** is an Android camera project based on the Open Camera codebase, with a charcoal/graphite minimal interface and an adaptive computational imaging pipeline.

> Current status: the pinned Open Camera 1.56.2 source history has been imported into the dedicated upstream branch, and the CamGo's integration branch has been created. The baseline APK build is pending. CamGo-specific imaging features have not yet been implemented or device-tested.

## Product direction

- Android legacy target: minimum API 23 (Android 6.0), subject to dependency/runtime verification.
- Camera1 fallback and Camera2 where supported.
- Feature-point tracking stabilizer with gyro assistance.
- AI-assisted digital telephoto and multi-frame super-resolution.
- QHD/120 FPS only when the camera and encoder natively support the selected combination.
- Deferred processing and adaptive resource budgets for low-memory devices.
- Charcoal, graphite, and black visual system inspired by dedicated camera interfaces, without copying protected branding or assets.

## Universal Feature Access

Features should remain discoverable across device classes. The runtime chooses an honest execution path: NATIVE, LIVE, DEFERRED, EMULATED, or UNSUPPORTED. CamGo's must never label interpolated video as native high-frame-rate capture or AI-generated detail as optical sensor detail.

## Repository workflow

- main: stable project documentation and CI workflow.
- develop: active CamGo's documentation and engineering plan.
- upstream/open-camera-1.56.2: imported Open Camera 1.56.2 source history.
- camgos/base-1.56.2: upstream source plus CamGo's docs and a separate project README.

See docs/PROJECT_PLAN.md, docs/ARCHITECTURE.md, docs/UI_SYSTEM.md, and docs/UPSTREAM.md.

## Licensing

Open Camera is GPL-3.0-or-later. CamGo's is planned as a GPL-compatible derivative unless a separate written licensing arrangement is obtained. Preserve upstream copyright and notices, provide corresponding source for distributed derivatives, and audit all additional libraries, models, datasets, fonts, and visual assets before distribution.

## Current status

- [x] Repository and develop branch confirmed
- [x] Project plan, architecture, UI system, and upstream policy documented
- [x] Official Open Camera 1.56.2 history imported into the dedicated upstream branch
- [x] CamGo's integration branch created without replacing the upstream README
- [ ] Build unchanged upstream baseline APK
- [ ] Verify install, launch, preview, photo, video, media saving, permissions, and lifecycle
- [ ] Implement CamGo's rebrand and feature modules
- [ ] Run unit, integration, and device tests

A checked box means the action was actually completed. Import success is not a build or device-test result.
