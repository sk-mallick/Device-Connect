# 📱 Device Connect — Real-Time Two-App Android Sharing Ecosystem

<p align="center">
  <img src="images/banner.jpg" alt="Device Connect Banner" width="100%" />
</p>

<p align="center">
  <a href="distribution/Device-Connect-Admin.apk">
    <img src="https://img.shields.io/badge/Download-Device--Connect--Admin.apk-16A34A?style=for-the-badge&logo=android&logoColor=white" alt="Download Admin APK" />
  </a>
  &nbsp;&nbsp;
  <a href="distribution/Device-Connect-Client.apk">
    <img src="https://img.shields.io/badge/Download-Device--Connect--Client.apk-2563EB?style=for-the-badge&logo=android&logoColor=white" alt="Download Client APK" />
  </a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%207.0%2B%20(API%2024--35)-191919?style=flat-square&logo=android&logoColor=22C55E" />
  <img src="https://img.shields.io/badge/Language-Kotlin%202.0-191919?style=flat-square&logo=kotlin&logoColor=A78BFA" />
  <img src="https://img.shields.io/badge/Server-Embedded%20Ktor%20CIO-191919?style=flat-square&logo=ktor&logoColor=38BDF8" />
  <img src="https://img.shields.io/badge/Media-Native%20WebRTC-191919?style=flat-square&logo=webrtc&logoColor=22C55E" />
  <img src="https://img.shields.io/badge/UI-Dark%20Material%203-2563EB?style=flat-square" />
  <img src="https://img.shields.io/badge/Version-2.1.0-2563EB?style=flat-square" />
  <img src="https://img.shields.io/badge/License-MIT-191919?style=flat-square" />
</p>

---

## 📸 Application Interfaces

<p align="center">
  <img src="images/admin_dashboard.jpg" alt="Device Connect Admin Dashboard" width="210" />
  &nbsp;&nbsp;
  <img src="images/admin_live_camera.jpg" alt="Admin Live Camera & Controls" width="210" />
  &nbsp;&nbsp;
  <img src="images/client_dashboard.jpg" alt="Device Connect Client Dashboard" width="210" />
  &nbsp;&nbsp;
  <img src="images/client_onboarding.jpg" alt="Client Permissions Onboarding" width="210" />
</p>

<p align="center">
  <em>Left to Right: Admin Local Server Dashboard · Admin Live Camera &amp; Contextual Controls · Client Minimalistic Dashboard · Client Permission Onboarding</em>
</p>

---

## 🔄 How It Works & System Architecture

<p align="center">
  <img src="images/architecture.jpg" alt="How Device Connect Works — Architecture Diagram" width="680" />
</p>

---

## 🌟 Overview

**Device Connect** is a lightweight, consent-first, **two-application Android platform** for authorized real-time **Camera**, **Microphone**, and **GPS Location** sharing over your local Wi-Fi network — with **zero laptop, zero XAMPP, zero terminal commands, and zero external cloud server required**.

Built in the same crisp dark-charcoal Material 3 software ecosystem as [Free-OTP-Gateway](https://github.com/sk-mallick/Free-OTP-Gateway), it cleanly separates the **Admin Console** (which hosts its own embedded Ktor server, local SQLite database, and Client APK distributor right on Android) from the **Client App** (which puts permissions, explicit user session authorization, and an instant **Stop Sharing** button firmly under the device user's control).

### Key Highlights
- 📡 **Zero Laptop Required (Phase 1 Local Wi-Fi)**: `Device Connect Admin` runs an embedded **Ktor CIO HTTP + WebSocket** server (`:8448`), SQLite WAL database, and Android NSD mDNS broadcaster (`_deviceconnect._tcp.`) inside a foreground service right on your Admin Android phone.
- 📦 **Built-in Client APK Distribution**: The Admin app bundles a verified copy of `Device-Connect-Client.apk` — tap **Share APK** (Quick Share, WhatsApp, Bluetooth) or **Download** (`Downloads/`) to distribute directly to Client phones with no website needed.
- 📷 **Real-Time Native WebRTC Camera**: Low-latency encrypted DTLS-SRTP live video with front/rear camera switching, fullscreen mode, adaptive bitrate (`150–900 kbps`), and automatic frame cleanup (`clearImage()`) on stop.
- 🎙️ **Independent Live Microphone Audio**: Real-time Opus audio with Mute/Unmute and an activity bar driven by real WebRTC `inbound-rtp` `audioLevel` stats — microphone-only sharing **never** touches or opens the camera.
- 📍 **Adaptive Battery-Efficient GPS**: Authorized live coordinates (`Latitude`, `Longitude`, `Accuracy`, `Speed`, `Last Updated`) with automatic stationary power backoff (`5s` moving → `15s` stationary) and offline coordinate fallback when map tiles are unavailable.
- 🔒 **Privacy & Consent First**: Dedicated sequential Permission Onboarding, explicit **Ongoing User Authorization** (no forced 15-minute expiry, no silent sensor activation), persistent Android foreground notifications, PBKDF2 password hashing, SHA-256 device token hashing, and login brute-force lockout.
- 🌐 **Phase 2 Internet Ready**: Includes a complete, modular Node.js + Express + Socket.IO + Docker + Caddy Auto-HTTPS + Coturn STUN/TURN deployment stack for cross-network internet expansion.

---

## 🚀 Quick Start (Local Wi-Fi — 2 Minutes)

### 1. Install on Your Admin Phone
1. Download **[Device-Connect-Admin.apk](distribution/Device-Connect-Admin.apk)** (`com.deviceconnect.admin`, v2.1.0) and install it.
2. Open **Device Connect Admin** and sign in (local debug default password: **`454`** — change it under **Settings → Change Admin Password**; release builds require setting a strong 10+ character password on first run).
3. Ensure Wi-Fi (or Mobile Hotspot) is enabled and tap **`Start Server`**.

### 2. Share & Install on Client Phone(s)
1. In **Device Connect Admin**, scroll to **Client App Distribution** and tap **`Share APK`** (or download **[Device-Connect-Client.apk](distribution/Device-Connect-Client.apk)** directly).
2. Install on each Client phone (supports **20+ registered devices**).
3. Open **Device Connect Client** and complete **Permissions Setup** (Camera, Microphone, Location, Notifications).

### 3. Pair & Start Sharing
1. On the Admin phone, tap **`Pair Device`** to display the expiring one-time **QR code** and `XXXX-XXXX` code.
2. On the Client phone, tap **`Scan Pairing QR Code`** (or tap **`Use`** on the auto-discovered Wi-Fi server banner and enter the code manually).
3. Tap the online device in **Device Connect Admin** → tap **`Authorize`** → approve the desired resources on the Client phone → independently **Start / Stop Camera**, **Audio**, and **Location** from the contextual bottom bar.

---

## 🏗️ Project Structure

```text
Device-Connect/
├── shared-core/         # Shared WebSocket/REST protocol, PBKDF2/SHA-256 crypto, ZXing QR, dark theme tokens
├── local-server/        # Embedded Ktor CIO HTTP + WebSocket server, SQLite WAL DB, Android NSD broadcaster
├── admin-app/           # Device Connect Admin (com.deviceconnect.admin) + WebRTC receiver + APK distributor
├── client-app/          # Device Connect Client (com.deviceconnect.client) + onboarding + QR + WebRTC + GPS
├── distribution/        # Verified v2.1.0 APKs (Device-Connect-Admin.apk & Device-Connect-Client.apk)
├── images/              # Project banner, architecture diagram, and app interface screenshots
├── server/              # Phase 2 internet Node.js + Express + Socket.IO + SQLite backend
├── admin-dashboard/     # Phase 2 responsive web admin console (WebRTC + Leaflet OSM)
├── infrastructure/      # Phase 2 Dockerfile, Docker Compose (Caddy HTTPS + Coturn TURN), Nginx config
├── tests/               # Phase 2 automated E2E verification suite (18/18 tests)
├── docs/                # Architecture, API, Local Setup, Deployment, Changelog, Testing Report
├── build.gradle.kts     # Unified multi-module Gradle build with automated Client APK bundling
└── settings.gradle.kts
```

---

## 🔨 Building Both APKs from Source

Requires **JDK 17/21** and **Android SDK 35**:

```bash
git clone https://github.com/sk-mallick/Device-Connect.git
cd Device-Connect

# Builds Device-Connect-Client.apk, bundles it into admin-app assets,
# compiles Device-Connect-Admin.apk, and runs shared-core unit tests
./gradlew packageDistributionApks :shared-core:testDebugUnitTest
```

Output APKs:
- `distribution/Device-Connect-Client.apk`
- `admin-app/build/outputs/apk/debug/admin-app-debug.apk` (copy to `distribution/Device-Connect-Admin.apk`)

For release signing instructions (`apksigner` / `keystore`), see [docs/LOCAL_SETUP_AND_INSTALL.md](docs/LOCAL_SETUP_AND_INSTALL.md).

---

## 📚 Complete Documentation

- 🏛️ [Two-App Architecture & Phase 2 Migration](docs/ARCHITECTURE.md)
- 📲 [Installation & Local Wi-Fi Setup Guide](docs/LOCAL_SETUP_AND_INSTALL.md)
- 📡 [REST & WebSocket / Socket.IO API Reference](docs/API.md)
- 🌐 [Phase 2 Internet Deployment (VPS + Docker + Caddy + Coturn TURN)](docs/DEPLOYMENT.md)
- 📝 [Changelog (v2.0.0 → v2.1.0)](docs/CHANGELOG.md)
- 🧪 [Testing & Verification Report](docs/TESTING_REPORT.md)

---

## 👤 Author & License

Created and maintained by **Subham Kumar Mallick** ([@sk-mallick](https://github.com/sk-mallick)).

Distributed under the **MIT License**. See [LICENSE](LICENSE) for details.
