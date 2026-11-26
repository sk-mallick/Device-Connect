-- Device-Connect SQLite Schema
-- Stores only necessary control-plane, authentication, session, and audit metadata.
-- Raw camera streams, raw audio streams, plaintext passwords, and plaintext tokens are NEVER stored.

PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;

CREATE TABLE IF NOT EXISTS admin_config (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  password_hash TEXT NOT NULL,
  is_default_password INTEGER NOT NULL DEFAULT 1,
  password_updated_at INTEGER NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS admin_sessions (
  session_hash TEXT PRIMARY KEY,
  csrf_token TEXT NOT NULL,
  ip_address TEXT,
  user_agent TEXT,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  last_active_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_admin_sessions_expires ON admin_sessions(expires_at);

CREATE TABLE IF NOT EXISTS pairing_codes (
  code_hash TEXT PRIMARY KEY,
  label TEXT,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  used_at INTEGER,
  used_by_device_id TEXT
);

CREATE INDEX IF NOT EXISTS idx_pairing_codes_expires ON pairing_codes(expires_at);

CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  token_hash TEXT NOT NULL UNIQUE,
  model TEXT,
  android_version TEXT,
  app_version TEXT,
  status TEXT NOT NULL DEFAULT 'offline' CHECK (status IN ('online', 'offline', 'connecting')),
  last_seen_at INTEGER,
  last_heartbeat_at INTEGER,
  last_ip TEXT,
  network_type TEXT,
  battery_level INTEGER,
  perm_camera INTEGER NOT NULL DEFAULT 0,
  perm_microphone INTEGER NOT NULL DEFAULT 0,
  perm_location INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  revoked_at INTEGER
);

CREATE INDEX IF NOT EXISTS idx_devices_status ON devices(status);
CREATE INDEX IF NOT EXISTS idx_devices_revoked ON devices(revoked_at);

CREATE TABLE IF NOT EXISTS sharing_sessions (
  id TEXT PRIMARY KEY,
  device_id TEXT NOT NULL,
  type TEXT NOT NULL CHECK (type IN ('camera', 'microphone', 'location')),
  mode TEXT NOT NULL DEFAULT 'live' CHECK (mode IN ('live', 'once')),
  camera_facing TEXT CHECK (camera_facing IN ('front', 'rear', NULL)),
  status TEXT NOT NULL CHECK (status IN ('pending', 'active', 'declined', 'ended', 'expired', 'permission_unavailable')),
  requested_at INTEGER NOT NULL,
  approved_at INTEGER,
  ended_at INTEGER,
  expires_at INTEGER NOT NULL,
  duration_minutes INTEGER NOT NULL DEFAULT 15,
  ended_by TEXT,
  end_reason TEXT,
  FOREIGN KEY (device_id) REFERENCES devices(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sessions_device_status ON sharing_sessions(device_id, status);
CREATE INDEX IF NOT EXISTS idx_sessions_status ON sharing_sessions(status);

CREATE TABLE IF NOT EXISTS audit_logs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  event_type TEXT NOT NULL,
  actor TEXT NOT NULL,
  device_id TEXT,
  session_id TEXT,
  ip_address TEXT,
  details TEXT,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_created ON audit_logs(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_device ON audit_logs(device_id);
