# Device Connect — REST & Socket.IO API Reference

All REST endpoints return JSON (`{ "success": true|false, ... }`).
All state-changing admin endpoints (`POST`, `PATCH`, `DELETE`) require both a valid `dc_session` cookie and the `X-CSRF-Token` header obtained from `/api/auth/login` or `/api/auth/session`.

## Public Endpoints

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/health` | Service health check and TURN readiness flag. |
| `POST` | `/api/auth/login` | Password-only admin sign-in. Rate-limited (5 failed attempts / 15 min). Body: `{ "password": "..." }`. |
| `POST` | `/api/devices/pair` | Called by Android app to redeem a one-time pairing code. Body: `{ "pairingCode", "deviceName", "model", "androidVersion", "appVersion" }`. Returns `{ deviceId, deviceToken, deviceName, heartbeatIntervalMs }` **once**. |

## Authenticated Admin Endpoints

### Authentication
| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/auth/session` | Validate current cookie session, returns `{ authenticated, csrfToken, expiresAt, isDefaultPassword }`. |
| `POST` | `/api/auth/logout` | Revoke current admin session and clear cookie. |
| `POST` | `/api/auth/change-password` | Update admin password (min 10 chars, rejects `454`), rotates all sessions. Body: `{ "currentPassword", "newPassword" }`. |

### Device Management
| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/devices?search=` | List all registered devices (20+ supported without pagination) and summary stats. |
| `POST` | `/api/devices/pairing-codes` | Create a single-use, 10-minute pairing code (`XXXX-XXXX`). Body: `{ "label"?: "..." }`. |
| `GET` | `/api/devices/:id` | Get device metadata, active sessions, recent session history, and active ephemeral live location (if any). |
| `PATCH` | `/api/devices/:id` | Rename a device. Body: `{ "name": "New Name" }`. |
| `DELETE` | `/api/devices/:id` | Unpair device, revoke token, terminate active sessions, and disconnect socket immediately. |

### Sharing Sessions & ICE Config
| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/sessions/active` | List currently pending and active sharing sessions. |
| `GET` | `/api/sessions/ice-config` | Retrieve STUN + time-limited HMAC TURN ICE server list. |
| `POST` | `/api/sessions/request` | Request a sharing session on an online device. Body: `{ "deviceId", "type": "camera"|"microphone"|"location", "mode"?: "live"|"once", "cameraFacing"?: "front"|"rear", "durationMinutes"?: 15 }`. |
| `POST` | `/api/sessions/:id/terminate` | Immediately stop a pending or active session. |

### Audit Logs
| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/audit?limit=50&deviceId=` | Fetch recent security and session audit events. |

## Socket.IO Real-Time Protocol

### `/device` Namespace (Android Client)
- **Handshake Auth**: `{ deviceId, deviceToken, model, androidVersion, appVersion, networkType, batteryLevel, permCamera, permMicrophone, permLocation }`
- **Client -> Server**:
  - `device:heartbeat` `{ networkType, batteryLevel, permCamera, permMicrophone, permLocation }` (ack `{ ok, serverTime }`)
  - `session:response` `{ sessionId, decision: "accepted"|"declined"|"permission_unavailable", cameraFacing?, reason? }`
  - `session:terminate` `{ sessionId, reason? }`
  - `webrtc:offer` `{ sessionId, type, sdp }`
  - `webrtc:ice-candidate` `{ sessionId, candidate, sdpMid, sdpMLineIndex }`
  - `location:update` `{ sessionId, latitude, longitude, accuracy, altitude?, speed?, bearing?, provider, timestamp }`
- **Server -> Client**:
  - `device:welcome`, `device:renamed`, `device:revoked`
  - `session:request`, `session:approved` (includes `iceServers`), `session:terminate`
  - `webrtc:answer`, `webrtc:ice-candidate`

### `/admin` Namespace (Dashboard Browser)
- **Handshake Auth**: Valid `dc_session` HttpOnly cookie.
- **Server -> Client**: `stats:updated`, `device:updated`, `device:removed`, `device:heartbeat`, `session:updated`, `session:approved`, `session:ended`, `webrtc:offer`, `webrtc:ice-candidate`, `location:update`.
- **Client -> Server**: `webrtc:answer`, `webrtc:ice-candidate`.
