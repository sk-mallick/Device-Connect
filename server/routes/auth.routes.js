const express = require('express');
const { getDb } = require('../database/db');
const config = require('../config');
const { hashPassword, verifyPassword } = require('../services/crypto.service');
const {
  createAdminSession,
  revokeAdminSession,
  revokeAllAdminSessions,
  getValidAdminSession,
  requireAdminAuth,
  requireCsrf,
  createLoginLimiter,
} = require('../middleware/auth');
const { getClientIp } = require('../middleware/validate');
const { logAudit } = require('../services/audit.service');

function createAuthRouter() {
  const router = express.Router();
  const loginLimiter = createLoginLimiter();

  function setSessionCookie(res, token) {
    res.cookie(config.auth.cookieName, token, {
      httpOnly: true,
      sameSite: 'lax',
      secure: config.auth.cookieSecure,
      maxAge: config.auth.sessionTtlMs,
      path: '/',
    });
  }

  // Minimal password-only login
  router.post('/login', loginLimiter, (req, res) => {
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    const ipAddress = getClientIp(req);

    if (!password) {
      return res.status(400).json({ success: false, error: 'Password is required' });
    }

    const db = getDb();
    const adminRow = db.prepare('SELECT password_hash, is_default_password FROM admin_config WHERE id = 1').get();
    if (!adminRow || !verifyPassword(password, adminRow.password_hash)) {
      logAudit({
        eventType: 'admin_login_failed',
        actor: 'anonymous',
        ipAddress,
        details: { reason: 'invalid_password' },
      });
      return res.status(401).json({ success: false, error: 'Invalid password' });
    }

    const { rawSessionToken, csrfToken, expiresAt } = createAdminSession({
      ipAddress,
      userAgent: req.headers['user-agent'] || '',
    });

    setSessionCookie(res, rawSessionToken);
    logAudit({
      eventType: 'admin_login_success',
      actor: 'admin',
      ipAddress,
      details: { isDefaultPassword: Boolean(adminRow.is_default_password) },
    });

    return res.json({
      success: true,
      csrfToken,
      expiresAt,
      isDefaultPassword: Boolean(adminRow.is_default_password),
    });
  });

  // Check active session & obtain CSRF token
  router.get('/session', (req, res) => {
    const rawToken = req.cookies?.[config.auth.cookieName];
    const session = getValidAdminSession(rawToken);
    if (!session) {
      return res.status(401).json({ success: false, authenticated: false });
    }
    const db = getDb();
    const adminRow = db.prepare('SELECT is_default_password, password_updated_at FROM admin_config WHERE id = 1').get();
    return res.json({
      success: true,
      authenticated: true,
      csrfToken: session.csrf_token,
      expiresAt: session.expires_at,
      isDefaultPassword: Boolean(adminRow?.is_default_password),
      passwordUpdatedAt: adminRow?.password_updated_at || null,
    });
  });

  // Secure logout
  router.post('/logout', requireAdminAuth, requireCsrf, (req, res) => {
    const rawToken = req.cookies?.[config.auth.cookieName];
    revokeAdminSession(rawToken);
    res.clearCookie(config.auth.cookieName, { path: '/' });
    logAudit({
      eventType: 'admin_logout',
      actor: 'admin',
      ipAddress: getClientIp(req),
    });
    return res.json({ success: true });
  });

  // Change admin password (enforces strong password >= 10 chars, revokes other sessions)
  router.post('/change-password', requireAdminAuth, requireCsrf, (req, res) => {
    const currentPassword = typeof req.body?.currentPassword === 'string' ? req.body.currentPassword : '';
    const newPassword = typeof req.body?.newPassword === 'string' ? req.body.newPassword : '';
    const ipAddress = getClientIp(req);

    if (!currentPassword || !newPassword) {
      return res.status(400).json({ success: false, error: 'Current and new passwords are required' });
    }
    if (newPassword.length < 10) {
      return res.status(400).json({
        success: false,
        error: 'New password must be at least 10 characters long',
      });
    }
    if (newPassword === '454') {
      return res.status(400).json({
        success: false,
        error: 'Cannot reuse the local development default password',
      });
    }

    const db = getDb();
    const adminRow = db.prepare('SELECT password_hash FROM admin_config WHERE id = 1').get();
    if (!adminRow || !verifyPassword(currentPassword, adminRow.password_hash)) {
      logAudit({
        eventType: 'admin_password_change_failed',
        actor: 'admin',
        ipAddress,
        details: { reason: 'wrong_current_password' },
      });
      return res.status(401).json({ success: false, error: 'Current password is incorrect' });
    }

    const now = Date.now();
    db.prepare(
      'UPDATE admin_config SET password_hash = ?, is_default_password = 0, password_updated_at = ? WHERE id = 1'
    ).run(hashPassword(newPassword), now);

    // Rotate all sessions and issue a fresh one for current browser
    revokeAllAdminSessions();
    const { rawSessionToken, csrfToken, expiresAt } = createAdminSession({
      ipAddress,
      userAgent: req.headers['user-agent'] || '',
    });
    setSessionCookie(res, rawSessionToken);

    logAudit({
      eventType: 'admin_password_changed',
      actor: 'admin',
      ipAddress,
    });

    return res.json({
      success: true,
      csrfToken,
      expiresAt,
      isDefaultPassword: false,
    });
  });

  return router;
}

module.exports = createAuthRouter;
