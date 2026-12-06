# Open Camera Upstream and License Policy

## Source of truth

- Official project: https://sourceforge.net/projects/opencamera/
- Git repository: https://git.code.sf.net/p/opencamera/code
- Source browser: https://sourceforge.net/p/opencamera/code/ci/master/tree/
- Current baseline selected for import: commit `0dd4cbe78872df2c6e4eb6cee3fb0d5637b0f52e`, release 1.56.2.
- GitHub mirror used for browsing only: https://github.com/UDeedIt/Open-Camera

The mirror is not the upstream project owner. Import directly from the official SourceForge Git repository to preserve original history.

## License

Open Camera is GPL-3.0-or-later. The repository currently contains a GPLv3 license text. Before distributing a derivative:
- preserve all original copyright and license notices;
- include the complete GPL text;
- mark modified files and document material changes;
- provide corresponding source under GPL-compatible terms;
- audit all bundled dependencies and assets individually;
- verify source distribution obligations for each release.

This project does not claim that the current repository is already a complete Open Camera derivative. The upstream source import is a separate, pending step.

## Import target

The import workflow will create a clean branch:
`upstream/open-camera-1.56.2`

The intended integration branch after merging project docs is:
`camgos/base-1.56.2`

Do not overwrite `main` or `develop` during source import.

## Baseline acceptance

- Upstream source tree and history are present.
- Original package/application identity remains unchanged for baseline validation.
- Build uses upstream toolchain and dependency versions.
- Baseline APK installs and launches.
- Photo, video, permissions, lifecycle, and media saving are smoke-tested.
- Build/test logs are attached to the commit or release notes.
