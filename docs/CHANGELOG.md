# Changelog

## v2.1.0 — Permission Management, UI/UX & Performance Update (2026-11-26)
- **Centralized Permission Manager (`ClientPermissions`)**: Always reads live Android OS grant status, persists only `asked_*` request history to detect permanently-denied/restricted permissions across restarts, requests Fine + Coarse location together on Android 12+, never re-requests granted permissions, and checks system `LocationManagerCompat.isLocationEnabled()`.
- **Upgraded Initial Permission Onboarding (`OnboardingActivity`)**: Shows concise grant summary (`X of 4 granted`), hides Grant button once all requestable permissions are granted, and shows **Enable Device Location** when GPS service is turned off.
- **Minimalistic Client Dashboard (`MainActivity`)**: Strictly separates **Permission Readiness** (`Granted` / `Not Granted` / `Unavailable`) from **Sharing Status** (`Idle` / `Connecting` / `Active` / `Stopping` / `Unavailable` / `Error`); moves Device ID, Server URL, Diagnostics, and Unpair into the top-right **Settings** menu; shows red Stop Sharing card only during authorized/active sessions.
- **Admin Device Details & Contextual Action Bar Redesign (`DeviceDetailActivity`)**:
  - Compact top header with Back icon, Device Name, Online/Offline pill, and `⋮` Overflow menu.
  - Icon + text segmented tabs (**Camera**, **Audio**, **Location**) with `#2563EB` selected accent.
  - Replaced three equal rectangular buttons with a contextual bottom bar: **1 prominent primary toggle** (blue Start → red Stop only when active) + **compact 48dp secondary icon buttons** (Switch Camera / Fullscreen, Mute / Unmute, Center / Open Map).
  - Compact rounded `176dp` idle video placeholder expanding cleanly when live, calling `SurfaceViewRenderer.clearImage()` on stop/disconnect so stale frames never linger.
- **Refined Dark Theme & Spacing (`shared-core`)**: Updated surfaces (`#101010` bg, `#191919` card, `#222222` elevated, `#303030` border, `#F5F5F5` primary text, `#A3A3A3` muted), `16dp` screen horizontal padding, `12dp` card radius, `48dp` touch targets, refined QR pairing dialog, and eliminated duplicate server status headings on Admin dashboard.
- **Battery & Reliability**: Cancels WebRTC stats polling immediately when no peers are active; adds `stopping` transition state and 450ms button debounce; converts raw exceptions to concise user-facing error messages.

## v2.0.0 — Two-Application Local Wi-Fi Architecture
- Added `:shared-core`, `:local-server` (Ktor CIO + SQLite + NSD), `:admin-app` (with bundled Client APK distribution), and `:client-app` (QR pairing, ongoing session authorization, independent WebRTC camera/mic + adaptive GPS).
