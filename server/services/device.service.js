const { getDb } = require('../database/db');
const config = require('../config');
const {
  sha256,
  generateToken,
  generateId,
  generatePairingCode,
  normalizePairingCode,
} = require('./crypto.service');
const { logAudit } = require('./audit.service');

function formatDeviceRow(row, activeSessions = []) {
  if (!row) return null;
  const now = Date.now();
  const heartbeatFresh =
    row.last_heartbeat_at != null && now - row.last_heartbeat_at <= config.realtime.heartbeatTimeoutMs;
  const effectiveStatus =
    row.status === 'online' && heartbeatFresh
      ? 'online'
      : row.status === 'connecting'
      ? 'connecting'
      : 'offline';

  const deviceSessions = activeSessions.filter((s) => s.device_id === row.id);

  return {
    id: row.id,
    name: row.name,
    model: row.model || 'Android Device',
    androidVersion: row.android_version || '',
    appVersion: row.app_version || '1.0.0',
    status: effectiveStatus,
    lastSeenAt: row.last_seen_at,
    lastHeartbeatAt: row.last_heartbeat_at,
    networkType: row.network_type || null,
    batteryLevel: row.battery_level,
    permissions: {
      camera: Boolean(row.perm_camera),
      microphone: Boolean(row.perm_microphone),
      location: Boolean(row.perm_location),
    },
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    activeSessions: deviceSessions.map((s) => ({
      id: s.id,
      type: s.type,
      mode: s.mode,
      cameraFacing: s.camera_facing,
      status: s.status,
      requestedAt: s.requested_at,
      approvedAt: s.approved_at,
      expiresAt: s.expires_at,
      durationMinutes: s.duration_minutes,
    })),
  };
}

function createPairingCode({ label = '', ipAddress = null } = {}) {
  const db = getDb();
  const now = Date.now();
  // Clean expired unused pairing codes
  db.prepare('DELETE FROM pairing_codes WHERE expires_at < ? AND used_at IS NULL').run(now);

  const code = generatePairingCode();
  const normalized = normalizePairingCode(code);
  const codeHash = sha256(normalized);
  const expiresAt = now + config.realtime.pairingCodeTtlMs;

  db.prepare(
    `INSERT INTO pairing_codes (code_hash, label, created_at, expires_at)
     VALUES (?, ?, ?, ?)`
  ).run(codeHash, label.trim().slice(0, 64) || null, now, expiresAt);

  logAudit({
    eventType: 'pairing_code_created',
    actor: 'admin',
    ipAddress,
    details: { label: label.trim().slice(0, 64) || null, expiresAt },
  });

  return {
    pairingCode: code,
    label: label.trim().slice(0, 64) || null,
    createdAt: now,
    expiresAt,
    ttlMinutes: Math.round(config.realtime.pairingCodeTtlMs / 60000),
  };
}

function pairDevice({ pairingCode, deviceName, model, androidVersion, appVersion, ipAddress }) {
  const db = getDb();
  const now = Date.now();
  const normalized = normalizePairingCode(pairingCode);
  if (normalized.length !== 8) {
    return { error: 'Invalid pairing code format', status: 400 };
  }

  const codeHash = sha256(normalized);
  const record = db
    .prepare('SELECT code_hash, label, expires_at, used_at FROM pairing_codes WHERE code_hash = ?')
    .get(codeHash);

  if (!record) {
    logAudit({
      eventType: 'device_pair_failed',
      actor: 'device',
      ipAddress,
      details: { reason: 'unknown_code' },
    });
    return { error: 'Invalid or expired pairing code', status: 401 };
  }
  if (record.used_at != null) {
    logAudit({
      eventType: 'device_pair_failed',
      actor: 'device',
      ipAddress,
      details: { reason: 'code_already_used' },
    });
    return { error: 'Pairing code has already been used', status: 401 };
  }
  if (record.expires_at < now) {
    logAudit({
      eventType: 'device_pair_failed',
      actor: 'device',
      ipAddress,
      details: { reason: 'code_expired' },
    });
    return { error: 'Pairing code has expired', status: 401 };
  }

  const deviceId = generateId('dev');
  const deviceToken = generateToken(32);
  const tokenHash = sha256(deviceToken);
  const cleanName = (deviceName || record.label || model || 'Android Device').trim().slice(0, 64);

  db.exec('BEGIN');
  try {
    const consumeRes = db
      .prepare('UPDATE pairing_codes SET used_at = ?, used_by_device_id = ? WHERE code_hash = ? AND used_at IS NULL')
      .run(now, deviceId, codeHash);

    if (consumeRes.changes !== 1) {
      db.exec('ROLLBACK');
      return { error: 'Pairing code already consumed', status: 409 };
    }

    db.prepare(
      `INSERT INTO devices (
        id, name, token_hash, model, android_version, app_version,
        status, last_seen_at, last_ip, created_at, updated_at
      ) VALUES (?, ?, ?, ?, ?, ?, 'offline', ?, ?, ?, ?)`
    ).run(
      deviceId,
      cleanName,
      tokenHash,
      (model || '').trim().slice(0, 80) || null,
      (androidVersion || '').trim().slice(0, 32) || null,
      (appVersion || '1.0.0').trim().slice(0, 32),
      now,
      ipAddress || null,
      now,
      now
    );
    db.exec('COMMIT');
  } catch (err) {
    db.exec('ROLLBACK');
    throw err;
  }

  logAudit({
    eventType: 'device_paired',
    actor: 'device',
    deviceId,
    ipAddress,
    details: { name: cleanName, model: model || null },
  });

  return {
    deviceId,
    deviceToken, // Returned ONCE to the Android device; never stored in plaintext.
    deviceName: cleanName,
    heartbeatIntervalMs: config.realtime.heartbeatIntervalMs,
  };
}

function authenticateDeviceToken(deviceId, deviceToken) {
  if (!deviceId || !deviceToken) return null;
  const db = getDb();
  const tokenHash = sha256(deviceToken);
  const row = db
    .prepare('SELECT * FROM devices WHERE id = ? AND token_hash = ? AND revoked_at IS NULL')
    .get(deviceId, tokenHash);
  return row || null;
}

function listDevices(search = '') {
  const db = getDb();
  const activeSessions = db
    .prepare("SELECT * FROM sharing_sessions WHERE status IN ('pending', 'active')")
    .all();

  let rows;
  if (search && search.trim()) {
    const pattern = `%${search.trim()}%`;
    rows = db
      .prepare(
        `SELECT * FROM devices
         WHERE revoked_at IS NULL AND (name LIKE ? OR id LIKE ? OR model LIKE ?)
         ORDER BY
           CASE status WHEN 'online' THEN 0 WHEN 'connecting' THEN 1 ELSE 2 END,
           COALESCE(last_seen_at, created_at) DESC`
      )
      .all(pattern, pattern, pattern);
  } else {
    rows = db
      .prepare(
        `SELECT * FROM devices
         WHERE revoked_at IS NULL
         ORDER BY
           CASE status WHEN 'online' THEN 0 WHEN 'connecting' THEN 1 ELSE 2 END,
           COALESCE(last_seen_at, created_at) DESC`
      )
      .all();
  }

  return rows.map((row) => formatDeviceRow(row, activeSessions));
}

function getDeviceById(deviceId) {
  const db = getDb();
  const row = db.prepare('SELECT * FROM devices WHERE id = ? AND revoked_at IS NULL').get(deviceId);
  if (!row) return null;
  const activeSessions = db
    .prepare("SELECT * FROM sharing_sessions WHERE device_id = ? AND status IN ('pending', 'active')")
    .all(deviceId);
  return formatDeviceRow(row, activeSessions);
}

function renameDevice(deviceId, newName, ipAddress = null) {
  const db = getDb();
  const cleanName = String(newName || '').trim().slice(0, 64);
  if (cleanName.length < 1) {
    return { error: 'Device name is required', status: 400 };
  }
  const res = db
    .prepare('UPDATE devices SET name = ?, updated_at = ? WHERE id = ? AND revoked_at IS NULL')
    .run(cleanName, Date.now(), deviceId);
  if (res.changes === 0) {
    return { error: 'Device not found', status: 404 };
  }
  logAudit({
    eventType: 'device_renamed',
    actor: 'admin',
    deviceId,
    ipAddress,
    details: { name: cleanName },
  });
  return { device: getDeviceById(deviceId) };
}

function unpairDevice(deviceId, ipAddress = null) {
  const db = getDb();
  const existing = db.prepare('SELECT id, name FROM devices WHERE id = ? AND revoked_at IS NULL').get(deviceId);
  if (!existing) {
    return { error: 'Device not found', status: 404 };
  }
  const now = Date.now();
  db.prepare(
    `UPDATE sharing_sessions
     SET status = 'ended', ended_at = ?, ended_by = 'admin', end_reason = 'device_unpaired'
     WHERE device_id = ? AND status IN ('pending', 'active')`
  ).run(now, deviceId);

  db.prepare(
    `UPDATE devices
     SET status = 'offline', revoked_at = ?, updated_at = ?
     WHERE id = ?`
  ).run(now, now, deviceId);

  logAudit({
    eventType: 'device_unpaired',
    actor: 'admin',
    deviceId,
    ipAddress,
    details: { name: existing.name },
  });
  return { success: true, deviceId };
}

function markDeviceOnline(deviceId, metadata = {}) {
  const db = getDb();
  const now = Date.now();
  db.prepare(
    `UPDATE devices
     SET status = 'online',
         last_seen_at = ?,
         last_heartbeat_at = ?,
         last_ip = COALESCE(?, last_ip),
         network_type = COALESCE(?, network_type),
         battery_level = COALESCE(?, battery_level),
         model = COALESCE(?, model),
         android_version = COALESCE(?, android_version),
         app_version = COALESCE(?, app_version),
         perm_camera = COALESCE(?, perm_camera),
         perm_microphone = COALESCE(?, perm_microphone),
         perm_location = COALESCE(?, perm_location),
         updated_at = ?
     WHERE id = ? AND revoked_at IS NULL`
  ).run(
    now,
    now,
    metadata.ipAddress || null,
    metadata.networkType || null,
    typeof metadata.batteryLevel === 'number' ? metadata.batteryLevel : null,
    metadata.model || null,
    metadata.androidVersion || null,
    metadata.appVersion || null,
    typeof metadata.permCamera === 'boolean' ? (metadata.permCamera ? 1 : 0) : null,
    typeof metadata.permMicrophone === 'boolean' ? (metadata.permMicrophone ? 1 : 0) : null,
    typeof metadata.permLocation === 'boolean' ? (metadata.permLocation ? 1 : 0) : null,
    now,
    deviceId
  );
  return getDeviceById(deviceId);
}

function recordDeviceHeartbeat(deviceId, payload = {}) {
  const db = getDb();
  const now = Date.now();
  db.prepare(
    `UPDATE devices
     SET status = 'online',
         last_seen_at = ?,
         last_heartbeat_at = ?,
         network_type = COALESCE(?, network_type),
         battery_level = COALESCE(?, battery_level),
         perm_camera = COALESCE(?, perm_camera),
         perm_microphone = COALESCE(?, perm_microphone),
         perm_location = COALESCE(?, perm_location),
         updated_at = ?
     WHERE id = ? AND revoked_at IS NULL`
  ).run(
    now,
    now,
    payload.networkType || null,
    typeof payload.batteryLevel === 'number' ? payload.batteryLevel : null,
    typeof payload.permCamera === 'boolean' ? (payload.permCamera ? 1 : 0) : null,
    typeof payload.permMicrophone === 'boolean' ? (payload.permMicrophone ? 1 : 0) : null,
    typeof payload.permLocation === 'boolean' ? (payload.permLocation ? 1 : 0) : null,
    now,
    deviceId
  );
  return getDeviceById(deviceId);
}

function markDeviceOffline(deviceId) {
  const db = getDb();
  const now = Date.now();
  db.prepare(
    `UPDATE devices
     SET status = 'offline', last_seen_at = ?, updated_at = ?
     WHERE id = ? AND revoked_at IS NULL`
  ).run(now, now, deviceId);
  return getDeviceById(deviceId);
}

function findStaleOnlineDevices() {
  const db = getDb();
  const cutoff = Date.now() - config.realtime.heartbeatTimeoutMs;
  return db
    .prepare(
      `SELECT id FROM devices
       WHERE revoked_at IS NULL AND status = 'online' AND (last_heartbeat_at IS NULL OR last_heartbeat_at < ?)`
    )
    .all(cutoff)
    .map((r) => r.id);
}

function getSummaryStats() {
  const devices = listDevices();
  const totalDevices = devices.length;
  const onlineDevices = devices.filter((d) => d.status === 'online').length;
  const offlineDevices = totalDevices - onlineDevices;
  const activeSessions = devices.reduce(
    (sum, d) => sum + d.activeSessions.filter((s) => s.status === 'active').length,
    0
  );
  const pendingSessions = devices.reduce(
    (sum, d) => sum + d.activeSessions.filter((s) => s.status === 'pending').length,
    0
  );
  return {
    totalDevices,
    onlineDevices,
    offlineDevices,
    activeSessions,
    pendingSessions,
  };
}

module.exports = {
  createPairingCode,
  pairDevice,
  authenticateDeviceToken,
  listDevices,
  getDeviceById,
  renameDevice,
  unpairDevice,
  markDeviceOnline,
  recordDeviceHeartbeat,
  markDeviceOffline,
  findStaleOnlineDevices,
  getSummaryStats,
};
