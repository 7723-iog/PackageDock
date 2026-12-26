# GitHub Actions CI

PackageDock uses a minimal GitHub Actions workflow to keep the open-source build reproducible.

## Workflow

Create `.github/workflows/android.yml` with:

```yaml
name: Android CI

on:
  push:
  pull_request:

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
      - run: chmod +x gradlew
      - run: ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --stacktrace
```

## Notes

- The workflow builds the debug APK, AndroidTest APK, and runs JVM tests.
- It does not sign or publish the release APK.
- Release APKs are built locally with the project’s signing keystore.
- If you want to add instrumented tests to CI, use an Android emulator job or a hosted device service.

## One-command enable

After granting the GitHub CLI token the `workflow` scope, run:

```powershell
./tools/enable-github-actions.ps1 -Commit
```

The script extracts the YAML block above, writes `.github/workflows/android.yml`, commits, and pushes it.
