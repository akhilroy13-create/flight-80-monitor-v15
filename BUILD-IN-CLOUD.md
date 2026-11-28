# Build Flight-80 Monitor APK in GitHub Actions (no local installs)

This project includes `.github/workflows/android-build.yml`. GitHub Actions builds the Android APK on a hosted Linux runner, so Gradle, JDK, and Android SDK do not need to be installed on your Mac.

## Steps
1. Create a **private** GitHub repository (or use a private repository you control).
2. Upload the **contents** of this ZIP to the repository root. Keep the `.github` folder; if it is hidden in Finder, enable hidden files with Command+Shift+Period.
3. In the repository, open **Actions** and enable workflows if GitHub prompts you.
4. Select **Build Flight-80 Android APK** and click **Run workflow**. A push to `android/**` also triggers it.
5. When the run finishes, open it and download the artifact named `flight-80-monitor-debug-apk`.
6. Extract the artifact; it contains `app-debug.apk`.

The workflow generates the missing Gradle wrapper on the hosted runner, installs Android SDK 36 there, runs unit tests, and builds the debug APK. A successful workflow is still required before installing the APK.
