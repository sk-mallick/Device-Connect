const express = require('express');
const { getRecentAuditLogs } = require('../services/audit.service');
const { requireAdminAuth } = require('../middleware/auth');

function createAuditRouter() {
  const router = express.Router();
  router.use(requireAdminAuth);

  router.get('/', (req, res) => {
    const limit = Number.parseInt(req.query.limit, 10) || 50;
    const deviceId = typeof req.query.deviceId === 'string' && req.query.deviceId.trim() ? req.query.deviceId.trim() : null;
    const logs = getRecentAuditLogs(limit, deviceId);
    return res.json({ success: true, logs });
  });

  return router;
}

module.exports = createAuditRouter;
