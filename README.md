# CleanTVPlayer

**CleanTVPlayer** (`com.frank.cleantvplayer`) is a modular, production-ready Android TV application built with **Kotlin**, **AndroidX Leanback**, and **AndroidX Media3 (ExoPlayer)**.

It provides a clean-room streaming client architecture with dynamic server configuration, Leanback D-pad optimized navigation, an Electronic Program Guide (EPG), scheduled offline DVR recording with a foreground service, bilingual voice search (Thai & English), open-source and local Thai subtitle importing with automatic encoding correction, and an automated 7-day storage retention policy.

---

## Key Features

1. **Configurable REST Authentication & Session Management**:
   - Zero hardcoded proprietary endpoints or service domains.
   - Provider settings loaded dynamically from `assets/provider_config.json` with in-app D-pad overrides via `SharedPreferences`.
   - Supports custom base URLs, custom `User-Agent` headers, and token-based authenticated endpoints.

2. **Leanback TV UI & Electronic Program Guide (EPG)**:
   - Built on `androidx.leanback:leanback:1.0.0` with `BrowseSupportFragment` and `DetailsSupportFragment`.
   - Structured navigation rows: **Featured Home**, **Movies**, **Shows & Series**, **Live TV / EPG Guide**, **DVR Recordings**, and **Settings & Logout**.
   - Dedicated EPG Guide activity with channel rows, scheduled program slots, and direct recording triggers.

3. **AndroidX Media3 (ExoPlayer) with Thai Subtitle Support**:
   - Native playback for both HLS (`.m3u8`) and progressive (`.mp4`) streams.
   - **Thai Subtitle Importer (`ThaiSubtitleManager`)**:
     - Scans local storage (`/sdcard/Download/` and app subtitles folder) for `.srt` and `.vtt`.
     - Automatically detects legacy Thai character sets (Windows-874 / TIS-620) and re-encodes to UTF-8 to eliminate mojibake on Android TV displays.
     - Live open-source subtitle search (SubDL / OpenSubtitles compatible API) filtered for Thai (`th`).
     - Dynamic attachment via `MediaItem.SubtitleConfiguration` without losing playback position.

4. **Scheduled Offline DVR & Foreground Recording Service**:
   - Immediate recording ("Record Now") and future scheduled recording via `AlarmManager.setExactAndAllowWhileIdle`.
   - Dedicated `DvrRecorderService` runs as an Android 14+ compliant foreground service (`foregroundServiceType="mediaPlayback"`).
   - Captures progressive streams (`.mp4`) and HLS media segments (`.ts`) to `getExternalFilesDir("DVR")` alongside companion `.json` metadata records.
   - Integrated DVR library row in the main browse screen for offline replay and deletion.

5. **Bilingual Voice Search (Thai & English)**:
   - `SearchSupportFragment` integration with `SpeechOrbView`.
   - Speech recognition configured for Thai (`th-TH`) with English fallback via `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`.

6. **Automated 7-Day Storage Retention Cleaner**:
   - Integrated with `androidx.work:work-runtime-ktx` via `RetentionWorker` scheduled every 12 hours.
   - Startup cleanup executed in `MainActivity.onCreate()`.
   - Automatically purges any media or subtitle files older than 7 days (`604,800,000L` ms) and deletes orphaned metadata.

---

## Project Structure

```
CleanTVPlayer/
├── app/
│   ├── build.gradle.kts
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/
│       │   └── provider_config.json
│       ├── java/com/frank/cleantvplayer/
│       │   ├── data/
│       │   │   ├── AuthRepository.kt
│       │   │   ├── MediaApiClient.kt
│       │   │   ├── Models.kt
│       │   │   └── ProviderConfig.kt
│       │   ├── dvr/
│       │   │   ├── DvrAlarmReceiver.kt
│       │   │   ├── DvrManager.kt
│       │   │   ├── DvrRecorderService.kt
│       │   │   ├── DvrScheduler.kt
│       │   │   └── RetentionWorker.kt
│       │   ├── subtitles/
│       │   │   └── ThaiSubtitleManager.kt
│       │   └── ui/
│       │       ├── CardPresenter.kt
│       │       ├── EpgActivity.kt
│       │       ├── LoginActivity.kt
│       │       ├── MainActivity.kt
│       │       ├── MainBrowseActivity.kt
│       │       ├── MainBrowseFragment.kt
│       │       ├── PlaybackActivity.kt
│       │       ├── TvSearchActivity.kt
│       │       ├── TvSearchFragment.kt
│       │       ├── VideoDetailsActivity.kt
│       │       └── VideoDetailsFragment.kt
│       └── res/
│           ├── drawable/
│           ├── layout/
│           └── values/
├── build.gradle.kts
├── gradle.properties
├── settings.gradle.kts
└── gradlew.bat
```

---

## Build & Test Instructions

### Build Debug APK
```bash
./gradlew assembleDebug
```
The compiled APK will be generated at:
`app/build/outputs/apk/debug/app-debug.apk`

### Install to Android TV Device or Emulator via ADB
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.frank.cleantvplayer/.ui.MainActivity
```
