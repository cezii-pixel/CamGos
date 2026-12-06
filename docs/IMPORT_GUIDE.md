# Run the CamGo’s upstream import

The import workflow is committed on the repository's default `main` branch.

## Run from GitHub mobile or web

1. Open https://github.com/cezii-pixel/CamGos
2. Open the **Actions** tab.
3. Select **Import Open Camera upstream**.
4. Tap **Run workflow**.
5. Keep the default upstream commit:
   `0dd4cbe78872df2c6e4eb6cee3fb0d5637b0f52e`
6. Keep the default branch names:
   - `upstream/open-camera-1.56.2`
   - `camgos/base-1.56.2`
7. Start the workflow and wait for the job to finish.

The workflow:
- clones the official SourceForge Git repository;
- checks out the pinned upstream commit;
- pushes a clean upstream-history branch;
- creates an integration branch by merging the CamGo’s `develop` documentation;
- installs Java 17 and Android SDK platform 36;
- attempts an unchanged `assembleDebug` baseline build.

## Expected results

After a successful run, the repository should contain:
- `upstream/open-camera-1.56.2`: clean upstream snapshot and original history;
- `camgos/base-1.56.2`: upstream source plus CamGo’s project docs.

The workflow does not change the default branch. It refuses to overwrite either target branch.

## If the workflow fails

Open the failed run, expand the failed step, and copy the complete error log. Common failure categories include SourceForge availability, GitHub Actions write permission, Android SDK package availability, and upstream build incompatibilities.

Do not report the import or APK build as complete unless the workflow run confirms success. A pushed source branch can exist even if the later APK build step fails.
