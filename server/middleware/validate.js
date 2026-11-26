function isNonEmptyString(v, maxLen = 256) {
  return typeof v === 'string' && v.trim().length > 0 && v.trim().length <= maxLen;
}

function sanitizeText(v, maxLen = 128) {
  if (typeof v !== 'string') return '';
  return v.trim().replace(/[\u0000-\u001F\u007F]/g, '').slice(0, maxLen);
}

function getClientIp(req) {
  const forwarded = req.headers['x-forwarded-for'];
  if (typeof forwarded === 'string' && forwarded.length > 0) {
    return forwarded.split(',')[0].trim();
  }
  return req.ip || req.socket?.remoteAddress || 'unknown';
}

module.exports = {
  isNonEmptyString,
  sanitizeText,
  getClientIp,
};
