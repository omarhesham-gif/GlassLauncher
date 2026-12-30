# Glass Launcher – HMD Skyline

An iOS 26 / Liquid Glass style launcher written in Kotlin + Jetpack Compose (min Android 12, built for Android 14 on the HMD Skyline).

## Install
1. Copy `GlassLauncher.apk` to the phone and install it (allow "Install unknown apps").
2. Open it → long-press empty space → **Settings → Setup & Permissions**:
   - **Default Home app** → choose Glass Launcher.
   - **Allow restricted settings**: App info → ⋮ → Allow restricted settings (Android 14 requires this for sideloaded apps).
   - **Accessibility service** → "Glass Island & Navigation" → On (Dynamic Island, status bar and nav bar over all apps).
   - **Notification access** → On (music and notifications in the island).
3. Recommended: Android Settings → System → Gestures → System navigation → **Gesture navigation**.

## Features
- Liquid Glass surfaces (blurred wallpaper sampled behind each element + tint + specular rim), with blur/tint/highlight/saturation controls.
- Dynamic Island centred automatically on the punch-hole camera: idle, now playing (art + waveform), charging, notification banners, expanded player with progress and controls, expanded clock/battery. Width/height/offsets are adjustable.
- Hand-drawn iOS status icons: signal bars, Wi-Fi, battery (percentage inside/beside, green when charging, yellow in battery saver, red when low), bolt, Focus moon, silent bell. Optional over all apps.
- Gesture nav bar: swipe up = Home, swipe up & pause = Recents, side swipe = Back / last app, double tap & long press configurable. Pill, glass pill or buttons styles.
- Home: pages, glass dock (3–5), calendar and battery widgets, edit (jiggle) mode with tap-to-swap, remove, hide, context menu, App Library with smart folders, Spotlight (swipe down).
- Icons: Squircle / circle / rounded / drop / square shapes; Default / Dark / Tinted / Clear styles; size, labels, 3–6 columns, 4–8 rows.
- Wallpapers: 8 built-in mesh gradients or your own photo, dimming, light/dark/auto theme, accent colour.
- Arabic & English.

## Build
```
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
```
