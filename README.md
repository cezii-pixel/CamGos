# CamGo’s

**CamGo’s** is an Android camera project based on the Open Camera codebase, with a charcoal/graphite minimal interface and an adaptive computational imaging pipeline.

> Current repository state: project scaffolding and engineering plan are being prepared. The upstream Open Camera source has **not yet been imported**, and no APK has been built or tested from this repository.

## Product direction

- Android legacy target: minimum API 23 (Android 6.0), subject to dependency/runtime verification.
- Camera1 fallback and Camera2 where supported.
- Feature-point tracking stabilizer with gyro assistance.
- AI-assisted digital telephoto and multi-frame super-resolution.
- Video capture profiles including QHD/120 FPS **only when the camera and encoder natively support the selected combination**.
- Deferred processing and adaptive resource budgets for low-memory devices.
- Charcoal, graphite, and black visual system inspired by dedicated camera interfaces, without copying protected branding or assets.

## Universal Feature Access

Features should remain discoverable across device classes. The runtime chooses an honest execution path:

- `NATIVE`: directly supported by camera/encoder hardware.
- `LIVE`: supported in real time within the current resource budget.
- `DEFERRED`: processed after capture.
- `EMULATED`: generated computationally (for example, frame interpolation).
- `UNSUPPORTED`: no safe or technically valid implementation on this device.

CamGo’s must never label interpolated video as native high-frame-rate capture or AI-generated detail as optical sensor detail.

## Repository workflow

- `main`: stable project documentation and release line.
- `develop`: active CamGo’s integration line.
- `upstream/open-camera-1.56.2`: clean upstream source snapshot (created by the import workflow).
- `camgos/base-1.56.2`: intended integration base after importing upstream and project documentation.

See [docs/PROJECT_PLAN.md](docs/PROJECT_PLAN.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/UI_SYSTEM.md](docs/UI_SYSTEM.md), and [docs/UPSTREAM.md](docs/UPSTREAM.md).

## Licensing

Open Camera is GPL-3.0-or-later. CamGo’s is planned as a GPL-compatible derivative unless a separate written licensing arrangement is obtained. Preserve upstream copyright and notices, and audit all additional libraries, models, datasets, fonts, and visual assets before distribution. See [docs/UPSTREAM.md](docs/UPSTREAM.md).

## Current status

- [x] Repository confirmed: `cezii-pixel/CamGos`
- [x] `develop` branch created
- [x] GPLv3 license file confirmed in repository
- [x] Project plan and architecture documented
- [ ] Import verified Open Camera upstream source
- [ ] Build upstream baseline
- [ ] Run device smoke tests
- [ ] Begin CamGo’s code modifications

A checked box means the action was actually completed. No build or device test is claimed yet.
