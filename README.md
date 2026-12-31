# Glass Launcher 2.0 – HMD Skyline

An iOS 26 / Liquid Glass style launcher written in Kotlin + Jetpack Compose (min Android 12, tailored for Android 14 on the HMD Skyline).

## What's New in 2.0
- **Exact iPhone Pro Home Spacing:** Generous outer screen margins (`26 dp`), equal horizontal column distribution, 1:1 square `2×2` widgets with labels underneath, compact centered `"🔍 Search / بحث"` capsule, top clearance below the Dynamic Island, and a snug Dock aligned directly with the 4 grid columns (plus fine-grained sliders & a 1-tap iPhone Spacing Preset in Settings).
- **Interactive Dynamic Island + Portrait/Landscape Camera Lock:**
  - Automatically tracks and hugs the physical punch-hole camera across all 4 rotations (Portrait top center, Landscape-Left bezel, Landscape-Right bezel).
  - Interactive **Control Hub** (real Camera Flashlight toggle, Silent/Vibrate/Ring switch, built-in **Live Countdown Timer** with live orange Island activity, Lock/Quick Settings) + **Scrubbable Music Player** (`seekTo` progress bar, tap album art/title to open music app) + tap Notification banner to open its action + automatic popups for Silent/Ring/Focus & Headphones connected.
- **100% Transparent System-Wide Status Bar + Game Auto-Hide:**
  - Completely transparent everywhere in the system and inside apps by default, with subtle adaptive contrast.
  - Automatically fades out and hides when you open any **Game** (auto-detected via Android game category, Unity/Godot/Unreal engines, and customizable in Settings → Status Bar → Detected Game apps) or enter **Fullscreen** video/immersive mode.
- **iOS SpringBoard & Navigation Animations:**
  - App launch rounded `clipReveal` + `sourceBounds` paired with directional SpringBoard outward zoom anchored at the tapped icon, and smooth SpringBoard settle-in bounce whenever returning Home.
  - Spring-physics Home pager, smooth Dock & Search glide-out into App Library, spring-animated App Library folders & long-press Context Menu, directional iOS push/pop parallax in Settings, and live hold-for-Recents haptic trigger on the gesture navigation bar.

## Install / Update
1. Download `GlassLauncher.apk` and install it directly over v1.0 (signed with the same key, so your layout and permissions are preserved).
2. Long-press empty space on Home → **Settings → Setup & Permissions**:
   - **Default Home app** → Glass Launcher.
   - **Allow restricted settings** (App info → ⋮ → Allow restricted settings) if enabling Accessibility for the first time on Android 14.
   - **Accessibility service** → "Glass Island & Navigation" → On.
   - **Notification access** → On.

## Build
```bash
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
```
