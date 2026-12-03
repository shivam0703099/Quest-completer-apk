# Discord Quest Bot (Android APK)

Native Android port of `discord-quest-selfbot` with multi-account support and background persistence.

## Features
- **Saved Multi-Account Manager**: Save multiple Discord account tokens (individually or one per line), toggle accounts on/off, and remove accounts anytime.
- **One-Tap Sequential Execution**: Press **Start All Quests** to complete all eligible quests (`WATCH_VIDEO`, `WATCH_VIDEO_ON_MOBILE`, `PLAY_ON_DESKTOP`, `PLAY_ON_XBOX`, `PLAY_ON_PLAYSTATION`, `PLAY_ACTIVITY`, `ACHIEVEMENT_IN_ACTIVITY`) across all enabled accounts one by one.
- **Always-On Background Running**: Prompts for Android's battery optimization exemption (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) and uses a Foreground Service + `PARTIAL_WAKE_LOCK` so quest runs are not killed mid-execution.
- **Real-Time Log Console**: Color-coded live logs with Copy and Clear buttons, plus optional Discord Webhook notifications tagged with the account username.
