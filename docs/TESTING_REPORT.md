# Device Connect v2.1.0 — Final Testing & Audit Report

**Release Date:** 2026-11-26  
**Version:** `2.1.0` (`versionCode = 3`, in-place upgrade compatible with `v2.0.0` — same package IDs `com.deviceconnect.admin` & `com.deviceconnect.client`)  
**Environment:** Windows 11, JDK 21.0.7, Android SDK 35 (AGP 8.10.0, Kotlin 2.0.21, Gradle 8.11.1), `adb` (0 physical Android devices attached in this workspace).

---

## 1. Root Causes Identified & Fixed

1. **Repeated / Misclassified Permission Prompts**:
   - *Root Cause*: `OnboardingActivity` kept `requestedSet` only in RAM, losing request history on restart; `ACCESS_FINE_LOCATION` was requested without `ACCESS_COARSE_LOCATION` (required together on Android 12+); system Location Service toggle (`isLocationEnabled`) was not distinguished from Android location permission.
   - *Fix*: Centralized `ClientPermissions` manager always reads live Android OS grant status as source of truth, persists only `asked_*` hints to classify permanently-denied permissions accurately as `Unavailable`, requests Fine + Coarse location together on Android 12+, never re-requests granted permissions, and detects disabled system Location Services cleanly.
2. **Permission Readiness vs. Active Sharing Confusion on Client Home Screen**:
   - *Root Cause*: Single "Sharing Status" card blended missing permissions and active streaming states, and technical Device ID / Server URL / Unpair cluttered the main screen.
   - *Fix*: Separated **Permission Readiness** (`Granted` / `Not Granted` / `Unavailable`) from **Sharing Status** (`Idle` / `Connecting` / `Active` / `Stopping` / `Unavailable` / `Error`) and moved Device ID, Server URL, Diagnostics, and Unpair into the Header Settings menu.
3. **Admin Device Details Controls & Stale Video Frame Risk**:
   - *Root Cause*: Three equally prominent rectangular buttons on every tab (showing red `Stop` even when idle), large empty black video box when idle, no `SurfaceViewRenderer.clearImage()` on stop, and no rapid-tap debounce or `stopping` state transition.
   - *Fix*: Replaced with a contextual bottom action bar (1 primary blue/red toggle + compact 48dp secondary icon actions per tab), compact rounded `176dp` idle video placeholder expanding cleanly to `300dp`/fullscreen when live, `clearImage()` on stop/disconnect, `stopping` transition guard + 450ms button debounce, and immediate cancellation of WebRTC stats polling when idle.

---

## 2. Verified Build & Automated Regression Results

| Check | Status | Verified Result |
| --- | --- | --- |
| Multi-module Gradle build (`packageDistributionApks`) | **PASS** | `BUILD SUCCESSFUL in 1m 56s` across `:shared-core`, `:local-server`, `:client-app`, `:admin-app` |
| `:shared-core:testDebugUnitTest` | **PASS** | 5/5 JUnit tests passed (PBKDF2 auth, pairing code, SHA-256 token hashing, QR payload, protocol envelopes) |
| `Device-Connect-Client.apk` (`aapt2 dump badging`) | **PASS** | `com.deviceconnect.client` · `v2.1.0` (`versionCode 3`) · `49.79 MB` (`52,206,340 bytes`) · `sha256=0e3738f8d9a6...` |
| `Device-Connect-Admin.apk` (`aapt2 dump badging`) | **PASS** | `com.deviceconnect.admin` · `v2.1.0` (`versionCode 3`) · `79.03 MB` (`82,869,534 bytes`) · bundles fresh `v2.1.0` Client APK |
| `Free-OTP-Gateway` Reference Repository | **PASS** | Unmodified (`git status` clean) |

---

## 3. Physical Hardware Tests Not Executed Here (Requires Two Android Handsets)

Because `adb devices` reported 0 attached physical handsets in this workspace, live two-phone hardware tests could not be run here and should be verified on your two Android phones over Wi-Fi:

- Live WebRTC camera rendering (portrait/landscape aspect ratio, lens switch, fullscreen, stale-frame clearing on stop)
- Live WebRTC microphone playback, Mute/Unmute, and real `audioLevel` progress bar
- Live GPS lock, stationary backoff (`5s` → `15s`), disabled Location Services prompt, and offline coordinate fallback
- Admin Download APK (`Downloads/Device-Connect-Client.apk`) and Share APK (`FileProvider`)
- Actual idle vs. streaming battery & memory telemetry on physical devices

---

## 4. Remaining Android OS Limitations (By Design & Platform Policy)
- **Android 14/15 Background Camera/Mic Restriction**: Starting camera or microphone foreground services from background requires an active user-visible foreground/authorized lifecycle; Android privacy dots (green camera/mic status bar icons) and foreground notifications remain visible as mandated by the OS.
- **One-Time / Auto-Reset Permissions**: Android allows users to grant "Only this time" permissions or auto-revoke unused permissions; `ClientPermissions` re-checks actual Android grant status on every resume and feature start rather than caching a grant boolean.
- **System Location Switch**: Android prohibits apps from silently toggling device GPS on; when disabled, both Client and Admin report `"Location services are disabled."` and offer a direct **Location Settings** action.
