# Device Connect — Hosting & Deployment Guide

## Why Not PHP Shared Hosting?
Device Connect requires persistent WebSocket connections (Socket.IO), an in-memory real-time session hub, and STUN/TURN UDP/TCP relay traversal for WebRTC across mobile networks and CGNAT. Standard PHP shared hosting terminates scripts per HTTP request and cannot host persistent Socket.IO or Coturn TURN servers. A lightweight Node.js VPS or container host is required.

---

## Development vs. Production Infrastructure

| Component | Free Local / Dev Setup | Reliable Production Setup | Est. Monthly Cost |
| --- | --- | --- | --- |
| **App Server + SQLite** | Local Node.js 22+ (`http://localhost:3000`) | Linux VPS (1–2 vCPU, 1–2 GB RAM: Hetzner, DigitalOcean, Linode, Oracle Free Tier) | \$0 (Oracle Always Free) – \$5/mo |
| **HTTPS / WSS** | Cloudflare Quick Tunnel (`cloudflared tunnel`) or ngrok | Custom domain + Caddy (auto Let's Encrypt) or Nginx + Certbot | ~\$10/yr domain, \$0 TLS |
| **STUN / TURN (WebRTC)** | Public Google STUN (works on open Wi-Fi, fails on strict CGNAT) | Self-hosted **Coturn** on the same VPS (or Metered/Cloudflare Calls TURN) | \$0 on same VPS (bandwidth within VPS quota) |
| **Android Builds** | Local Gradle Debug APK | Signed Release APK (`keystore.properties` kept offline) | \$0 |

---

## 1. Local Development Quick Start

```bash
cd Device-Connect
cp .env.example .env
cd server
npm install
npm run migrate
npm start
```

Open `http://localhost:3000` and sign in with the local development password `454`.

To test from an Android phone on mobile data during development without deploying to a VPS:
```bash
cloudflared tunnel --url http://localhost:3000
```
Use the generated `https://*.trycloudflare.com` URL in the Android app's **Server URL** field.

---

## 2. Production VPS Deployment (Docker Compose + Caddy HTTPS + Coturn TURN)

### Prerequisites
- Ubuntu/Debian VPS with a public IPv4 address.
- DNS `A` records:
  - `connect.yourdomain.com` -> `<VPS_PUBLIC_IP>`
  - `turn.yourdomain.com` -> `<VPS_PUBLIC_IP>`
- Firewall ports open:
  - `80/tcp`, `443/tcp` (HTTPS + WSS)
  - `3478/udp`, `3478/tcp` (STUN/TURN)
  - `5349/tcp` (TURNS over TLS, optional)
  - `49152-65535/udp` (TURN media relay ports)

### Steps
1. Clone / upload `Device-Connect/` to your VPS.
2. Create production `.env`:
   ```bash
   cp .env.example .env
   ```
   Edit `.env` and set:
   - `NODE_ENV=production`
   - `ADMIN_INITIAL_PASSWORD=<strong-16+-char-password>` (server refuses to start in production with `454`)
   - `PUBLIC_URL=https://connect.yourdomain.com`
   - `TRUST_PROXY=1`
   - `COOKIE_SECURE=true`
   - `TURN_URLS=turn:turn.yourdomain.com:3478?transport=udp,turn:turn.yourdomain.com:3478?transport=tcp`
   - `TURN_SECRET=<32-byte-random-hex>`
3. Update `infrastructure/caddy/Caddyfile` with `connect.yourdomain.com`.
4. Update `infrastructure/coturn/turnserver.conf` with your `external-ip`, `realm=turn.yourdomain.com`, and the exact same `static-auth-secret` as `TURN_SECRET`.
5. Launch the stack:
   ```bash
   cd infrastructure
   docker compose up -d --build
   ```
6. Verify health:
   ```bash
   curl https://connect.yourdomain.com/api/health
   ```
   Confirm `"turnConfigured": true`.

### Alternative: Bare-Metal Node.js + Nginx + systemd
Use `infrastructure/nginx/device-connect.conf` with Certbot (`certbot --nginx -d connect.yourdomain.com`), run `server/src/index.js` under `systemd` or `pm2`, and install `coturn` via `apt install coturn`.

---

## 3. Android Release APK Signing Instructions

Never commit signing keystores or passwords to Git.

1. Generate a private release keystore:
   ```bash
   keytool -genkey -v -keystore device-connect-release.jks \
     -keyalg RSA -keysize 2048 -validity 10000 -alias deviceconnect
   ```
2. Build release APK in `Device-Connect/android-app`:
   ```bash
   ./gradlew assembleRelease
   ```
3. Sign with `apksigner` (from Android SDK build-tools) or configure a gitignored `signingConfigs` block reading from `keystore.properties`:
   ```bash
   apksigner sign --ks device-connect-release.jks \
     --out app-release-signed.apk \
     app/build/outputs/apk/release/app-release-unsigned.apk
   ```
