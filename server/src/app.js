const path = require('path');
const express = require('express');
const cookieParser = require('cookie-parser');
const cors = require('cors');
const helmet = require('helmet');
const config = require('../config');
const { createApiLimiter, getValidAdminSession } = require('../middleware/auth');
const createAuthRouter = require('../routes/auth.routes');
const createDevicesRouter = require('../routes/devices.routes');
const createSessionsRouter = require('../routes/sessions.routes');
const createAuditRouter = require('../routes/audit.routes');

function createApp(hub) {
  const app = express();

  if (config.trustProxy > 0) {
    app.set('trust proxy', config.trustProxy);
  }

  // Security headers (allowing Leaflet OSM tiles & CDN stylesheet/script for OpenStreetMap)
  // Disable HSTS and upgrade-insecure-requests in plain-HTTP local dev so browsers do not force HTTPS.
  const useTlsHeaders = config.isProduction || Boolean(config.tls.certPath);
  app.use(
    helmet({
      hsts: useTlsHeaders,
      contentSecurityPolicy: {
        directives: {
          defaultSrc: ["'self'"],
          scriptSrc: ["'self'", 'https://unpkg.com'],
          styleSrc: ["'self'", "'unsafe-inline'", 'https://unpkg.com'],
          imgSrc: ["'self'", 'data:', 'blob:', 'https://*.tile.openstreetmap.org', 'https://unpkg.com'],
          connectSrc: ["'self'", 'ws:', 'wss:'],
          mediaSrc: ["'self'", 'blob:'],
          upgradeInsecureRequests: useTlsHeaders ? [] : null,
        },
      },
      crossOriginEmbedderPolicy: false,
    })
  );

  if (config.corsOrigins.length > 0) {
    app.use(cors({ origin: config.corsOrigins, credentials: true }));
  }

  app.use(express.json({ limit: '64kb' }));
  app.use(cookieParser());

  // Public health endpoint (no sensitive info exposed)
  app.get('/api/health', (req, res) => {
    res.json({
      success: true,
      service: 'Device Connect',
      status: 'ok',
      version: '1.0.0',
      serverTime: Date.now(),
      turnConfigured:
        config.ice.turnUrls.length > 0 &&
        (Boolean(config.ice.turnSecret) || Boolean(config.ice.turnUsername)),
    });
  });

  // API rate limiting & routes
  app.use('/api', createApiLimiter());
  app.use('/api/auth', createAuthRouter());
  app.use('/api/devices', createDevicesRouter(hub));
  app.use('/api/sessions', createSessionsRouter(hub));
  app.use('/api/audit', createAuditRouter());

  // Static admin dashboard assets
  const dashboardDir = path.resolve(__dirname, '../../admin-dashboard');

  // Guard index.html / root so unauthenticated visitors go directly to /login
  app.get(['/', '/index.html'], (req, res) => {
    const rawToken = req.cookies?.[config.auth.cookieName];
    const session = getValidAdminSession(rawToken);
    if (!session) {
      return res.redirect('/login');
    }
    return res.sendFile(path.join(dashboardDir, 'index.html'));
  });

  app.get('/login', (req, res) => {
    const rawToken = req.cookies?.[config.auth.cookieName];
    if (getValidAdminSession(rawToken)) {
      return res.redirect('/');
    }
    return res.sendFile(path.join(dashboardDir, 'login.html'));
  });

  app.use(
    express.static(dashboardDir, {
      index: false,
      extensions: ['html'],
    })
  );

  // API 404 handler
  app.use('/api', (req, res) => {
    res.status(404).json({ success: false, error: 'Endpoint not found' });
  });

  // Global error handler
  app.use((err, req, res, next) => {
    console.error('[server] Unhandled error:', err);
    if (res.headersSent) return next(err);
    return res.status(500).json({ success: false, error: 'Internal server error' });
  });

  return app;
}

module.exports = createApp;
