const path = require('path');
const dotenv = require('dotenv');

// Load .env from project root or server directory
dotenv.config({ path: path.resolve(__dirname, '../../.env') });
dotenv.config({ path: path.resolve(__dirname, '../.env') });

const parseList = (val, fallback = []) => {
  if (!val || typeof val !== 'string') return fallback;
  return val
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
};

const parseIntEnv = (val, fallback) => {
  const n = Number.parseInt(val, 10);
  return Number.isFinite(n) ? n : fallback;
};

const isProduction = process.env.NODE_ENV === 'production';

const config = {
  env: process.env.NODE_ENV || 'development',
  isProduction,
  port: parseIntEnv(process.env.PORT, 4000),
  host: process.env.HOST || '0.0.0.0',
  publicUrl: process.env.PUBLIC_URL || `http://localhost:${parseIntEnv(process.env.PORT, 4000)}`,
  trustProxy: parseIntEnv(process.env.TRUST_PROXY, 0),
  corsOrigins: parseList(process.env.CORS_ORIGINS, []),

  auth: {
    // 454 is strictly the initial local development default only.
    initialPassword: process.env.ADMIN_INITIAL_PASSWORD || (isProduction ? '' : '454'),
    sessionTtlMs: parseIntEnv(process.env.SESSION_TTL_HOURS, 12) * 60 * 60 * 1000,
    cookieName: 'dc_session',
    cookieSecure: process.env.COOKIE_SECURE === 'true' || isProduction,
    loginMaxAttempts: parseIntEnv(process.env.LOGIN_MAX_ATTEMPTS, 5),
    loginWindowMs: parseIntEnv(process.env.LOGIN_WINDOW_MINUTES, 15) * 60 * 1000,
    apiRateLimitMax: parseIntEnv(process.env.API_RATE_LIMIT_MAX, 180),
  },

  db: {
    path: process.env.DB_PATH
      ? path.resolve(path.resolve(__dirname, '..'), process.env.DB_PATH)
      : path.resolve(__dirname, '../data/device-connect.db'),
    locationRetentionPolicy: process.env.LOCATION_RETENTION_POLICY || 'memory_only',
  },

  realtime: {
    heartbeatIntervalMs: parseIntEnv(process.env.HEARTBEAT_INTERVAL_MS, 15000),
    heartbeatTimeoutMs: parseIntEnv(process.env.HEARTBEAT_TIMEOUT_MS, 40000),
    pairingCodeTtlMs: parseIntEnv(process.env.PAIRING_CODE_TTL_MINUTES, 10) * 60 * 1000,
    approvalTimeoutMs: parseIntEnv(process.env.APPROVAL_TIMEOUT_SECONDS, 60) * 1000,
    defaultSessionDurationMin: parseIntEnv(process.env.DEFAULT_SESSION_DURATION_MINUTES, 15),
    maxSessionDurationMin: parseIntEnv(process.env.MAX_SESSION_DURATION_MINUTES, 60),
    maxConcurrentSessions: parseIntEnv(process.env.MAX_CONCURRENT_SESSIONS, 5),
  },

  ice: {
    stunUrls: parseList(process.env.STUN_URLS, [
      'stun:stun.l.google.com:19302',
      'stun:stun1.l.google.com:19302',
    ]),
    turnUrls: parseList(process.env.TURN_URLS, []),
    turnSecret: process.env.TURN_SECRET || '',
    turnCredentialTtlSec: parseIntEnv(process.env.TURN_CREDENTIAL_TTL_SECONDS, 3600),
    turnUsername: process.env.TURN_USERNAME || '',
    turnPassword: process.env.TURN_PASSWORD || '',
  },

  tls: {
    certPath: process.env.TLS_CERT_PATH || '',
    keyPath: process.env.TLS_KEY_PATH || '',
  },
};

module.exports = config;
