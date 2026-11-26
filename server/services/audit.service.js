const { getDb } = require('../database/db');

function logAudit({ eventType, actor = 'system', deviceId = null, sessionId = null, ipAddress = null, details = null }) {
  try {
    const db = getDb();
    const detailsText =
      details == null ? null : typeof details === 'string' ? details : JSON.stringify(details);
    db.prepare(
      `INSERT INTO audit_logs (event_type, actor, device_id, session_id, ip_address, details, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).run(eventType, actor, deviceId, sessionId, ipAddress, detailsText, Date.now());
  } catch (err) {
    console.error('[audit] Failed to write audit log:', err.message);
  }
}

function getRecentAuditLogs(limit = 50, deviceId = null) {
  const db = getDb();
  const safeLimit = Math.min(Math.max(Number(limit) || 50, 1), 200);
  if (deviceId) {
    return db
      .prepare(
        `SELECT id, event_type, actor, device_id, session_id, ip_address, details, created_at
         FROM audit_logs
         WHERE device_id = ?
         ORDER BY created_at DESC
         LIMIT ?`
      )
      .all(deviceId, safeLimit);
  }
  return db
    .prepare(
      `SELECT id, event_type, actor, device_id, session_id, ip_address, details, created_at
       FROM audit_logs
       ORDER BY created_at DESC
       LIMIT ?`
    )
    .all(safeLimit);
}

module.exports = {
  logAudit,
  getRecentAuditLogs,
};
