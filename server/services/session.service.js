const { getDb } = require('../database/db');
const config = require('../config');
const { generateId } = require('./crypto.service');
const { logAudit } = require('./audit.service');

// Ephemeral in-memory live location cache (cleared immediately when session ends; never persisted by default)
const liveLocations = new Map();

function formatSessionRow(row) {
  if (!row) return null;
  return {
    id: row.id,
    deviceId: row.device_id,
    type: row.type,
    mode: row.mode,
    cameraFacing: row.camera_facing,
    status: row.status,
    requestedAt: row.requested_at,
    approvedAt: row.approved_at,
    endedAt: row.ended_at,
    expiresAt: row.expires_at,
    durationMinutes: row.duration_minutes,
    endedBy: row.ended_by,
    endReason: row.end_reason,
  };
}

function createSharingRequest({
  deviceId,
  type,
  mode = 'live',
  cameraFacing = 'rear',
  durationMinutes = config.realtime.defaultSessionDurationMin,
  ipAddress = null,
}) {
  const db = getDb();
  const now = Date.now();

  if (!['camera', 'microphone', 'location'].includes(type)) {
    return { error: 'Invalid sharing type', status: 400 };
  }
  const safeMode = type === 'location' && mode === 'once' ? 'once' : 'live';
  const safeFacing = type === 'camera' ? (cameraFacing === 'front' ? 'front' : 'rear') : null;
  const safeDuration = Math.min(
    Math.max(Number.parseInt(durationMinutes, 10) || config.realtime.defaultSessionDurationMin, 1),
    config.realtime.maxSessionDurationMin
  );

  // Enforce global concurrent session limit
  const totalOpen = db
    .prepare("SELECT COUNT(*) as cnt FROM sharing_sessions WHERE status IN ('pending', 'active')")
    .get().cnt;
  if (totalOpen >= config.realtime.maxConcurrentSessions) {
    return {
      error: `Concurrent session limit reached (${config.realtime.maxConcurrentSessions}). End an active session first.`,
      status: 429,
    };
  }

  // Prevent duplicate open request of same type on the same device
  const dup = db
    .prepare(
      "SELECT id, status FROM sharing_sessions WHERE device_id = ? AND type = ? AND status IN ('pending', 'active')"
    )
    .get(deviceId, type);
  if (dup) {
    return {
      error: `A ${type} session is already ${dup.status} on this device.`,
      status: 409,
    };
  }

  const sessionId = generateId('ses');
  const approvalExpiresAt = now + config.realtime.approvalTimeoutMs;

  db.prepare(
    `INSERT INTO sharing_sessions (
      id, device_id, type, mode, camera_facing, status,
      requested_at, expires_at, duration_minutes
    ) VALUES (?, ?, ?, ?, ?, 'pending', ?, ?, ?)`
  ).run(sessionId, deviceId, type, safeMode, safeFacing, now, approvalExpiresAt, safeDuration);

  logAudit({
    eventType: 'session_requested',
    actor: 'admin',
    deviceId,
    sessionId,
    ipAddress,
    details: { type, mode: safeMode, cameraFacing: safeFacing, durationMinutes: safeDuration },
  });

  return { session: getSessionById(sessionId) };
}

function respondToSharingRequest({
  sessionId,
  deviceId,
  decision,
  cameraFacing = null,
  reason = null,
}) {
  const db = getDb();
  const row = db
    .prepare('SELECT * FROM sharing_sessions WHERE id = ? AND device_id = ?')
    .get(sessionId, deviceId);

  if (!row) {
    return { error: 'Session not found', status: 404 };
  }
  if (row.status !== 'pending') {
    return { error: `Session is already ${row.status}`, status: 409 };
  }

  const now = Date.now();
  if (now > row.expires_at) {
    db.prepare(
      `UPDATE sharing_sessions SET status = 'expired', ended_at = ?, ended_by = 'system', end_reason = 'approval_timeout'
       WHERE id = ?`
    ).run(now, sessionId);
    return { error: 'Sharing request expired before approval', status: 410 };
  }

  if (decision === 'accepted') {
    const finalFacing =
      row.type === 'camera'
        ? cameraFacing === 'front' || cameraFacing === 'rear'
          ? cameraFacing
          : row.camera_facing || 'rear'
        : null;
    const sessionExpiresAt = now + row.duration_minutes * 60 * 1000;

    db.prepare(
      `UPDATE sharing_sessions
       SET status = 'active', camera_facing = ?, approved_at = ?, expires_at = ?
       WHERE id = ?`
    ).run(finalFacing, now, sessionExpiresAt, sessionId);

    logAudit({
      eventType: 'session_approved',
      actor: 'device_user',
      deviceId,
      sessionId,
      details: { type: row.type, cameraFacing: finalFacing, expiresAt: sessionExpiresAt },
    });

    return { session: getSessionById(sessionId) };
  }

  const nextStatus = decision === 'permission_unavailable' ? 'permission_unavailable' : 'declined';
  db.prepare(
    `UPDATE sharing_sessions
     SET status = ?, ended_at = ?, ended_by = 'device_user', end_reason = ?
     WHERE id = ?`
  ).run(nextStatus, now, reason || nextStatus, sessionId);

  logAudit({
    eventType: nextStatus === 'declined' ? 'session_declined' : 'session_permission_unavailable',
    actor: 'device_user',
    deviceId,
    sessionId,
    details: { type: row.type, reason: reason || nextStatus },
  });

  return { session: getSessionById(sessionId) };
}

function terminateSession({ sessionId, actor = 'admin', reason = 'terminated_by_user', ipAddress = null }) {
  const db = getDb();
  const row = db.prepare('SELECT * FROM sharing_sessions WHERE id = ?').get(sessionId);
  if (!row) {
    return { error: 'Session not found', status: 404 };
  }
  if (!['pending', 'active'].includes(row.status)) {
    return { session: formatSessionRow(row), alreadyEnded: true };
  }

  const now = Date.now();
  db.prepare(
    `UPDATE sharing_sessions
     SET status = 'ended', ended_at = ?, ended_by = ?, end_reason = ?
     WHERE id = ?`
  ).run(now, actor, reason, sessionId);

  if (row.type === 'location') {
    liveLocations.delete(row.device_id);
  }

  logAudit({
    eventType: 'session_ended',
    actor,
    deviceId: row.device_id,
    sessionId,
    ipAddress,
    details: { type: row.type, reason },
  });

  return { session: getSessionById(sessionId) };
}

function endAllDeviceSessions(deviceId, reason = 'device_disconnected', actor = 'system') {
  const db = getDb();
  const openSessions = db
    .prepare("SELECT * FROM sharing_sessions WHERE device_id = ? AND status IN ('pending', 'active')")
    .all(deviceId);
  if (openSessions.length === 0) return [];

  const now = Date.now();
  db.prepare(
    `UPDATE sharing_sessions
     SET status = 'ended', ended_at = ?, ended_by = ?, end_reason = ?
     WHERE device_id = ? AND status IN ('pending', 'active')`
  ).run(now, actor, reason, deviceId);

  liveLocations.delete(deviceId);

  return openSessions.map((s) => {
    logAudit({
      eventType: 'session_ended',
      actor,
      deviceId,
      sessionId: s.id,
      details: { type: s.type, reason },
    });
    return getSessionById(s.id);
  });
}

function expireOverdueSessions() {
  const db = getDb();
  const now = Date.now();
  const overdue = db
    .prepare("SELECT * FROM sharing_sessions WHERE status IN ('pending', 'active') AND expires_at <= ?")
    .all(now);
  if (overdue.length === 0) return [];

  const expiredList = [];
  for (const row of overdue) {
    const reason = row.status === 'pending' ? 'approval_timeout' : 'session_duration_expired';
    db.prepare(
      `UPDATE sharing_sessions
       SET status = 'expired', ended_at = ?, ended_by = 'system', end_reason = ?
       WHERE id = ?`
    ).run(now, reason, row.id);

    if (row.type === 'location') {
      liveLocations.delete(row.device_id);
    }

    logAudit({
      eventType: 'session_expired',
      actor: 'system',
      deviceId: row.device_id,
      sessionId: row.id,
      details: { type: row.type, reason },
    });
    expiredList.push(getSessionById(row.id));
  }
  return expiredList;
}

function getSessionById(sessionId) {
  const db = getDb();
  return formatSessionRow(db.prepare('SELECT * FROM sharing_sessions WHERE id = ?').get(sessionId));
}

function listDeviceSessions(deviceId, limit = 20) {
  const db = getDb();
  const safeLimit = Math.min(Math.max(Number(limit) || 20, 1), 100);
  return db
    .prepare('SELECT * FROM sharing_sessions WHERE device_id = ? ORDER BY requested_at DESC LIMIT ?')
    .all(deviceId, safeLimit)
    .map(formatSessionRow);
}

function listActiveSessions() {
  const db = getDb();
  return db
    .prepare("SELECT * FROM sharing_sessions WHERE status IN ('pending', 'active') ORDER BY requested_at DESC")
    .all()
    .map(formatSessionRow);
}

function recordLiveLocation(deviceId, sessionId, coords) {
  const session = getSessionById(sessionId);
  if (!session || session.deviceId !== deviceId || session.type !== 'location' || session.status !== 'active') {
    return null;
  }

  const lat = Number(coords.latitude);
  const lng = Number(coords.longitude);
  if (!Number.isFinite(lat) || !Number.isFinite(lng) || lat < -90 || lat > 90 || lng < -180 || lng > 180) {
    return null;
  }

  const update = {
    deviceId,
    sessionId,
    latitude: lat,
    longitude: lng,
    accuracy: Number.isFinite(Number(coords.accuracy)) ? Number(coords.accuracy) : null,
    altitude: Number.isFinite(Number(coords.altitude)) ? Number(coords.altitude) : null,
    speed: Number.isFinite(Number(coords.speed)) ? Number(coords.speed) : null,
    bearing: Number.isFinite(Number(coords.bearing)) ? Number(coords.bearing) : null,
    provider: typeof coords.provider === 'string' ? coords.provider.slice(0, 32) : 'gps',
    recordedAt: Number.isFinite(Number(coords.timestamp)) ? Number(coords.timestamp) : Date.now(),
    receivedAt: Date.now(),
    mode: session.mode,
  };

  liveLocations.set(deviceId, update);
  return { update, session };
}

function getLiveLocation(deviceId) {
  const cached = liveLocations.get(deviceId);
  if (!cached) return null;
  // Never serve stale location from an ended/expired session as current live location
  const session = getSessionById(cached.sessionId);
  if (!session || session.status !== 'active') {
    liveLocations.delete(deviceId);
    return null;
  }
  return cached;
}

module.exports = {
  createSharingRequest,
  respondToSharingRequest,
  terminateSession,
  endAllDeviceSessions,
  expireOverdueSessions,
  getSessionById,
  listDeviceSessions,
  listActiveSessions,
  recordLiveLocation,
  getLiveLocation,
};
