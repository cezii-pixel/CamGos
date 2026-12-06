# Open Camera Upstream and License Policy

## Source of truth

- Official project: https://sourceforge.net/projects/opencamera/
- Official Git repository: https://git.code.sf.net/p/opencamera/code
- Source browser: https://sourceforge.net/p/opencamera/code/ci/master/tree/
- Pinned baseline: commit `0dd4cbe78872df2c6e4eb6cee3fb0d5637b0f52e`, release 1.56.2.
- GitHub mirror used for secondary inspection only: https://github.com/UDeedIt/Open-Camera

The official SourceForge repository uses Git SHA-1 object IDs, while the CamGo's GitHub repository uses Git SHA-256 object IDs. A direct push between these repositories is rejected by Git. The import workflow therefore converts the complete upstream history with `git fast-export` and `git fast-import` into a fresh SHA-256 repository before pushing.

The conversion preserves source files, commit messages, authorship, timestamps, parent relationships, branches, and tags. Git object IDs are recalculated as part of the hash-format conversion. The original SourceForge commit remains recorded as the import pin. This changes Git object identifiers, not source code.

## License

Open Camera is GPL-3.0-or-later. The repository contains a GPLv3 license text. Before distributing a derivative:

- preserve all original copyright and license notices;
- include the complete GPL text;
- mark modified files and document material changes;
- provide corresponding source under GPL-compatible terms;
- audit all bundled dependencies and assets individually;
- verify source distribution obligations for each release.

This project does not claim that the current `develop` branch is already a complete Open Camera derivative. The upstream source import is a separate step.

## Import targets

- `upstream/open-camera-1.56.2`: converted upstream history, with its tip set to the pinned release commit.
- `camgos/base-1.56.2`: upstream source plus CamGo's documentation, added in a separate integration commit.

The workflow must not overwrite `main` or `develop`. Existing target branches are treated as a hard stop.

## Baseline acceptance

- Pinned upstream source tree and converted source history are present.
- Upstream license and copyright notices are preserved.
- Original package/application identity remains unchanged for baseline validation.
- Build uses upstream toolchain and dependency versions unless a documented compatibility fix is necessary.
- Baseline APK assembles successfully.
- Photo, video, permissions, lifecycle, and media saving are smoke-tested on physical devices.

A successful Gradle build is not the same as a physical-device smoke test.
