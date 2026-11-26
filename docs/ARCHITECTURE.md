# Device Connect — Two-Application Architecture & Phase 2 Readiness

## Phase 1: Laptop-Free Local Wi-Fi Ecosystem

```text
+-----------------------------------------------------------------------+
|                Device Connect Admin (com.deviceconnect.admin)         |
|  - Password-only Auth (PBKDF2 + EncryptedSharedPreferences + lockout) |
|  - Foreground Embedded Server (Ktor CIO HTTP + WebSocket on :8448)    |
|  - Local SQLite DB (devices, pairing codes, sessions, audit logs)     |
|  - Android NSD mDNS Broadcaster (_deviceconnect._tcp.)                |
|  - Native WebRTC Receiver (SurfaceViewRenderer + AudioTrack + stats)  |
|  - Bundled Client APK Distributor (MediaStore Downloads + FileProvider)|
+----------------------------------^------------------------------------+
                                   |
          Same Wi-Fi / Hotspot LAN |  HTTP (/api/pair) + WS (/ws/device)
                                   |  + WebRTC Direct LAN SRTP/DTLS
                                   v
+-----------------------------------------------------------------------+
|                Device Connect Client (com.deviceconnect.client)       |
|  - Dedicated Sequential Permission Onboarding                         |
|  - Offline QR Scanner (ZXing) + NSD Local Discovery + Manual Fallback |
|  - Ongoing Session Authorization (Camera / Mic / GPS checkboxes)      |
|  - Scoped Foreground Service (dataSync -> camera/microphone/location) |
|  - Independent WebRTC Camera (Front/Rear) & Mic (Opus) Senders        |
|  - Adaptive Battery-Efficient GPS (5s moving -> 15s stationary)       |
+-----------------------------------------------------------------------+
```

## Key Architectural Guarantees

1. **Embedded Android Server (`:local-server`)**:
   - Uses **Ktor CIO (`2.3.12`)** with `ktor-server-websockets` — pure Kotlin coroutines, single port (`8448` with automatic fallback `8448..8458` on port conflicts), zero JNI/Netty bloat, native WebSocket ping/pong heartbeats (`25s` ping / `40s` timeout).
   - Runs inside `AdminServerService` (`FOREGROUND_SERVICE_TYPE_DATA_SYNC`) so minimizing the Admin app keeps the server alive. Watches Wi-Fi/IP changes via `ConnectivityManager.NetworkCallback`.
   - Rejects unauthenticated WebSocket peers on the Wi-Fi LAN with `CloseReason.VIOLATED_POLICY` (`Unauthorized`) before opening a session.

2. **Separated System Permissions vs. Ongoing Sharing Authorization**:
   - System permissions (Camera, Microphone, Location, Notifications) are explained and configured once during Client onboarding.
   - Sharing authorization is requested explicitly per session (`admin:auth_request` -> `AuthorizationActivity`), allowing the Client user to choose which resources (`Camera`, `Microphone`, `GPS`) are approved for an **ongoing** session until manually stopped or disconnected (removing the old 15-minute hard cap).
   - Within that authorized session, Admin independently starts/stops Camera (and switches Front/Rear), Microphone, or GPS without repeated system permission dialogs.

3. **Strict Resource Independence & Privacy**:
   - Camera and Microphone use **separate WebRTC PeerConnections** keyed by feature (`camera` vs `microphone`). Starting Microphone-only never initializes or opens `Camera2Enumerator`.
   - Location uses `AdaptiveLocationTracker` (`FusedLocationProviderClient` + `LocationManager` fallback), slowing from 5s/5m to 15s/15m when stationary, and stopping completely when Location is stopped.
   - Zero idle wake locks on either app.

4. **Phase 2: Future Internet Connectivity**:
   - Client communicates over standard `HTTP(S)` (`/api/pair`) + `WS(S)` (`/ws/device`) with JSON envelopes defined in `:shared-core`.
   - The preserved `server/`, `admin-dashboard/`, and `infrastructure/` (Docker + Caddy HTTPS + Coturn TURN) provide the internet deployment path; migrating Client to an internet server only requires passing `https://connect.yourdomain.com` and configuring ICE servers (`STUN`/`TURN`) in `ClientWebRtcManager` / `AdminWebRtcReceiver`.
