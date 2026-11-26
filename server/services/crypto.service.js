const crypto = require('crypto');

const SCRYPT_N = 16384;
const SCRYPT_R = 8;
const SCRYPT_P = 1;
const SCRYPT_KEYLEN = 64;

/**
 * Hash a password using scrypt with a random 16-byte salt.
 * Output format: scrypt$N$r$p$<saltHex>$<derivedHex>
 */
function hashPassword(password) {
  const salt = crypto.randomBytes(16).toString('hex');
  const derived = crypto
    .scryptSync(String(password), salt, SCRYPT_KEYLEN, {
      N: SCRYPT_N,
      r: SCRYPT_R,
      p: SCRYPT_P,
    })
    .toString('hex');
  return `scrypt$${SCRYPT_N}$${SCRYPT_R}$${SCRYPT_P}$${salt}$${derived}`;
}

/**
 * Constant-time password verification against a stored scrypt hash.
 */
function verifyPassword(password, storedHash) {
  if (!storedHash || typeof storedHash !== 'string') return false;
  const parts = storedHash.split('$');
  if (parts.length !== 6 || parts[0] !== 'scrypt') return false;
  const N = Number.parseInt(parts[1], 10);
  const r = Number.parseInt(parts[2], 10);
  const p = Number.parseInt(parts[3], 10);
  const salt = parts[4];
  const expectedHex = parts[5];

  const derived = crypto.scryptSync(String(password), salt, expectedHex.length / 2, { N, r, p });
  const expected = Buffer.from(expectedHex, 'hex');
  if (derived.length !== expected.length) return false;
  return crypto.timingSafeEqual(derived, expected);
}

/**
 * SHA-256 hex digest for storing high-entropy tokens, session IDs, and pairing codes safely.
 */
function sha256(value) {
  return crypto.createHash('sha256').update(String(value)).digest('hex');
}

function generateToken(bytes = 32) {
  return crypto.randomBytes(bytes).toString('hex');
}

function generateId(prefix = 'id') {
  return `${prefix}_${crypto.randomBytes(8).toString('hex')}`;
}

/**
 * Generate human-enterable 8-character pairing code (e.g., K7M2-9P4Q) avoiding ambiguous chars.
 */
function generatePairingCode() {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  const bytes = crypto.randomBytes(8);
  let raw = '';
  for (let i = 0; i < 8; i++) {
    raw += alphabet[bytes[i] % alphabet.length];
  }
  return `${raw.slice(0, 4)}-${raw.slice(4, 8)}`;
}

function normalizePairingCode(code) {
  return String(code || '')
    .toUpperCase()
    .replace(/[^A-Z0-9]/g, '');
}

/**
 * Build WebRTC ICE server list with optional time-limited HMAC-SHA1 TURN REST credentials
 * compatible with coturn `use-auth-secret`.
 */
function buildIceServers(iceConfig, identity = 'dc') {
  const servers = [];

  if (iceConfig.stunUrls && iceConfig.stunUrls.length > 0) {
    servers.push({ urls: iceConfig.stunUrls });
  }

  if (iceConfig.turnUrls && iceConfig.turnUrls.length > 0) {
    if (iceConfig.turnSecret) {
      const expiry = Math.floor(Date.now() / 1000) + (iceConfig.turnCredentialTtlSec || 3600);
      const username = `${expiry}:${identity}`;
      const credential = crypto
        .createHmac('sha1', iceConfig.turnSecret)
        .update(username)
        .digest('base64');
      servers.push({
        urls: iceConfig.turnUrls,
        username,
        credential,
      });
    } else if (iceConfig.turnUsername && iceConfig.turnPassword) {
      servers.push({
        urls: iceConfig.turnUrls,
        username: iceConfig.turnUsername,
        credential: iceConfig.turnPassword,
      });
    }
  }

  return servers;
}

module.exports = {
  hashPassword,
  verifyPassword,
  sha256,
  generateToken,
  generateId,
  generatePairingCode,
  normalizePairingCode,
  buildIceServers,
};
