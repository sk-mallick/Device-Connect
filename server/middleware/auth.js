const crypto = require('crypto');
const rateLimit = require('express-rate-limit');
const { getDb } = require('../database/db');
const config = require('../config');
const { sha256, generateToken } = require('../services/crypto.service');

function parseCookieHeader(cookieHeader) {
  const map = {};
  if (!cookieHeader || typeof cookieHeader !== 'string') return map;
  for (const part of cookieHeader.split(';')) {
    const idx = part.indexOf('=');
    if (idx === -1) continue;
    const key = part.slice(0, idx).trim();
    const val = part.slice(idx + 1).trim();
    if (key) map[key] = decodeURIComponent(val);
  }
  return map;
}

function getValidAdminSession(rawSessionToken) {
  if (!rawSessionToken || typeof rawSessionToken !== 'string') return null;
  const db = getDb();
  const sessionHash = sha256(rawSessionToken);
  const now = Date.now();
  const row = db
    .prepare('SELECT * FROM admin_sessions WHERE session_hash = ? AND expires_at > ?')
    .get(sessionHash, now);

  if (!row) return null;

  db.prepare('UPDATE admin_sessions SET last_active_at = ? WHERE session_hash = ?').run(now, sessionHash);
  return row;
}

function createAdminSession({ ipAddress, userAgent }) {
  const db = getDb();
  const now = Date.now();
  // Prune expired sessions
  db.prepare('DELETE FROM admin_sessions WHERE expires_at <= ?').run(now);

  const rawSessionToken = generateToken(32);
  const sessionHash = sha256(rawSessionToken);
  const csrfToken = generateToken(24);
  const expiresAt = now + config.auth.sessionTtlMs;

  db.prepare(
    `INSERT INTO admin_sessions (session_hash, csrf_token, ip_address, user_agent, created_at, expires_at, last_active_at)
     VALUES (?, ?, ?, ?, ?, ?, ?)`
  ).run(sessionHash, csrfToken, ipAddress || null, (userAgent || '').slice(0, 200), now, expiresAt, now);

  return { rawSessionToken, csrfToken, expiresAt };
}

function revokeAdminSession(rawSessionToken) {
  if (!rawSessionToken) return;
  const db = getDb();
  db.prepare('DELETE FROM admin_sessions WHERE session_hash = ?').run(sha256(rawSessionToken));
}

function revokeAllAdminSessions() {
  const db = getDb();
  db.prepare('DELETE FROM admin_sessions').run();
}

function requireAdminAuth(req, res, next) {
  const rawToken = req.cookies?.[config.auth.cookieName];
  const session = getValidAdminSession(rawToken);
  if (!session) {
    return res.status(401).json({ success: false, error: 'Authentication required' });
  }
  req.adminSession = session;
  return next();
}

function requireCsrf(req, res, next) {
  const method = req.method.toUpperCase();
  if (['GET', 'HEAD', 'OPTIONS'].includes(method)) return next();

  const headerToken = req.headers['x-csrf-token'];
  const expectedToken = req.adminSession?.csrf_token;
  if (!headerToken || !expectedToken || typeof headerToken !== 'string') {
    return res.status(403).json({ success: false, error: 'Missing CSRF token' });
  }
  const a = Buffer.from(headerToken);
  const b = Buffer.from(expectedToken);
  if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) {
    return res.status(403).json({ success: false, error: 'Invalid CSRF token' });
  }
  return next();
}

function createLoginLimiter() {
  return rateLimit({
    windowMs: config.auth.loginWindowMs,
    max: config.auth.loginMaxAttempts,
    standardHeaders: true,
    legacyHeaders: false,
    skipSuccessfulRequests: true,
    message: {
      success: false,
      error: 'Too many failed login attempts. Please wait and try again.',
    },
  });
}

function createApiLimiter() {
  return rateLimit({
    windowMs: 60 * 1000,
    max: config.auth.apiRateLimitMax,
    standardHeaders: true,
    legacyHeaders: false,
    message: {
      success: false,
      error: 'Rate limit exceeded. Slow down requests.',
    },
  });
}

module.exports = {
  parseCookieHeader,
  getValidAdminSession,
  createAdminSession,
  revokeAdminSession,
  revokeAllAdminSessions,
  requireAdminAuth,
  requireCsrf,
  createLoginLimiter,
  createApiLimiter,
};
