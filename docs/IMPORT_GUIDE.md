# CamGo's upstream import

The import workflow is stored on the default `main` branch. A one-time automatic trigger is attached to the workflow update commit, so no manual workflow dispatch is needed for this import attempt.

## Pinned source

- Official upstream: https://git.code.sf.net/p/opencamera/code
- Release: Open Camera 1.56.2
- SourceForge commit: `0dd4cbe78872df2c6e4eb6cee3fb0d5637b0f52e`

## Why the import converts Git objects

The SourceForge source repository uses SHA-1 object IDs. The CamGo's GitHub repository uses SHA-256 object IDs. A direct Git push is rejected when the object formats differ, so the workflow converts the full Git history into a new SHA-256 repository using `git fast-export` and `git fast-import`. Commit IDs are recalculated, while the source history and file contents are retained.

## What the workflow does

1. Clones the official SourceForge repository.
2. Checks out and verifies the pinned source commit.
3. Converts the upstream Git history to SHA-256 format for the CamGo's repository.
4. Pushes the converted source history to `upstream/open-camera-1.56.2`, with its tip set to the pinned upstream commit.
5. Creates `camgos/base-1.56.2` from the imported source and adds CamGo's `docs/` plus `CAMGOS_README.md` without overwriting the upstream README.
6. Installs Java 17 and Android SDK platform 36.
7. Runs the unchanged upstream `assembleDebug` build.

The workflow refuses to overwrite either target branch and never pushes to `main` or `develop`.

## Results and validation

A successful source import proves that the pinned source tree and its converted history reached GitHub. A successful baseline build proves that Gradle assembled the debug APK. Neither result proves camera behavior on a physical phone.

Device smoke tests remain required for preview, photo, video, storage, permissions, app lifecycle, and camera contention. No device-test result should be claimed without actual device evidence.

Workflow runs:
https://github.com/cezii-pixel/CamGos/actions/workflows/import-open-camera.yml
