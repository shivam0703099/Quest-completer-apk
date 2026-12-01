# Discord Quest Bot (Android APK)

Native Android port of `discord-quest-selfbot`.

## Features
- Paste your Discord account token and optional Discord Webhook URL directly in the app.
- Tap **Start Quests** to run all eligible quests (`WATCH_VIDEO`, `WATCH_VIDEO_ON_MOBILE`, `PLAY_ON_DESKTOP`, `PLAY_ON_XBOX`, `PLAY_ON_PLAYSTATION`, `PLAY_ACTIVITY`, `ACHIEVEMENT_IN_ACTIVITY`).
- Runs inside an Android Foreground Service so quests keep progressing even when the screen turns off.
- Color-coded real-time log console with Copy and Clear buttons.
- Automatic Discord desktop build number fetching and HTTP 429 rate-limit backoff.

## Building with GitHub Actions
Add your `.github/workflows/build.yml` workflow file to the repository root, push to `main`, and download the generated APK from the workflow's **Artifacts** tab.
