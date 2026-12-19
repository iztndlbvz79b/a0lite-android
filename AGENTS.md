# a0lite-android agent notes

## Standing rule: every update ships a release APK

Whenever you change the app (UI, Android and/or Python side), do not stop at a
debug build and a commit. Ship a GitHub release too:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Add a `## vX.Y.Z (versionCode N) - title` entry to `docs/PROGRESS.md` (what
   changed, what was tested, the phone checklist that could not run here).
3. Run the checks: `python tools/emoji_lint.py`, the relevant
   `python tools/test_*.py` suites, `.\gradlew.bat :app:assembleDebug`.
4. Build the release APK: `.\gradlew.bat :app:assembleRelease --console=plain`.
5. Align and sign with the machine debug keystore (the project's usual key):
   - `C:\Android\android-sdk\build-tools\36.0.0\zipalign.exe -p -f 4 app\build\outputs\apk\release\app-release-unsigned.apk dist\a0lite-vX.Y.Z-release.apk`
   - `apksigner.bat sign --ks %USERPROFILE%\.android\debug.keystore --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out dist\a0lite-vX.Y.Z-release.apk dist\a0lite-vX.Y.Z-release.apk`
   - verify with `apksigner.bat verify --verbose dist\a0lite-vX.Y.Z-release.apk` and
     `aapt2.exe dump badging dist\a0lite-vX.Y.Z-release.apk` (versionCode/Name).
6. `dist/` tracks only the latest APK: `git rm` the previous one, add the new one.
7. Commit (repo has no git identity: `git -c user.name="a0lite dev" -c user.email="dev@a0lite.local" commit`),
   tag `vX.Y.Z`, push branch and tag to `origin`.
8. `gh release create vX.Y.Z dist/a0lite-vX.Y.Z-release.apk --title "..." --notes "..."`.
9. Report the release URL and anything only a phone can verify.
