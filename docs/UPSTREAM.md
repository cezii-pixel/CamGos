# Open Camera Upstream and License Policy

## Source of truth

- Official project: https://sourceforge.net/projects/opencamera/
- Official Git repository: https://git.code.sf.net/p/opencamera/code
- Source browser: https://sourceforge.net/p/opencamera/code/ci/master/tree/
- Pinned baseline: commit `0dd4cbe78872df2c6e4eb6cee3fb0d5637b0f52e`, release 1.56.2.
- GitHub mirror used for secondary inspection only: https://github.com/UDeedIt/Open-Camera

The import workflow clones the official SourceForge repository. The repository's SHA-256 Git object format is not accepted by GitHub's SHA-1 repository storage. To keep the complete source history instead of flattening it, the workflow converts Git objects with `git fast-export` and `git fast-import` into a fresh SHA-1 repository. File contents, commit messages, authorship, timestamps, parent relationships, branches, and tags are carried through the stream. Git object IDs are necessarily recalculated during conversion, so the pinned SourceForge commit is also recorded in the snapshot branch and import metadata.

This is a hash-format conversion, not a source-code rewrite. The source tree is still obtained directly from SourceForge.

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
- Build/test logs are attached to the commit or release notes.

A successful Gradle build is not the same as a physical-device smoke test.
