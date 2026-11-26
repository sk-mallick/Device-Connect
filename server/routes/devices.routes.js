const express = require('express');
const rateLimit = require('express-rate-limit');
const deviceService = require('../services/device.service');
const sessionService = require('../services/session.service');
const { requireAdminAuth, requireCsrf } = require('../middleware/auth');
const { sanitizeText, getClientIp } = require('../middleware/validate');

function createDevicesRouter(hub) {
  const router = express.Router();

  const pairLimiter = rateLimit({
    windowMs: 15 * 60 * 1000,
    max: 15,
    skipSuccessfulRequests: true,
    standardHeaders: true,
    legacyHeaders: false,
    message: { success: false, error: 'Too many failed pairing attempts. Please try again later.' },
  });

  // Public (rate-limited) endpoint used by Android app to redeem a one-time pairing code
  router.post('/pair', pairLimiter, (req, res) => {
    const pairingCode = sanitizeText(req.body?.pairingCode, 32);
    const deviceName = sanitizeText(req.body?.deviceName, 64);
    const model = sanitizeText(req.body?.model, 80);
    const androidVersion = sanitizeText(req.body?.androidVersion, 32);
    const appVersion = sanitizeText(req.body?.appVersion, 32);

    if (!pairingCode) {
      return res.status(400).json({ success: false, error: 'Pairing code is required' });
    }
    if (!deviceName) {
      return res.status(400).json({ success: false, error: 'Device name is required' });
    }

    const result = deviceService.pairDevice({
      pairingCode,
      deviceName,
      model,
      androidVersion,
      appVersion,
      ipAddress: getClientIp(req),
    });

    if (result.error) {
      return res.status(result.status || 400).json({ success: false, error: result.error });
    }

    const newDevice = deviceService.getDeviceById(result.deviceId);
    if (newDevice) {
      hub.broadcastDeviceUpdate(newDevice);
    }

    return res.status(201).json({
      success: true,
      deviceId: result.deviceId,
      deviceToken: result.deviceToken,
      deviceName: result.deviceName,
      heartbeatIntervalMs: result.heartbeatIntervalMs,
    });
  });

  // All routes below require authenticated admin session
  router.use(requireAdminAuth);

  // List all registered devices (supports 20+ without unnecessary pagination) + summary stats
  router.get('/', (req, res) => {
    const search = typeof req.query.search === 'string' ? req.query.search : '';
    const devices = deviceService.listDevices(search);
    const stats = deviceService.getSummaryStats();
    return res.json({ success: true, stats, devices });
  });

  // Generate a new single-use time-limited pairing code
  router.post('/pairing-codes', requireCsrf, (req, res) => {
    const label = sanitizeText(req.body?.label || '', 64);
    const created = deviceService.createPairingCode({
      label,
      ipAddress: getClientIp(req),
    });
    return res.status(201).json({ success: true, ...created });
  });

  // Get single device details including active sessions and ephemeral live location (if active)
  router.get('/:id', (req, res) => {
    const device = deviceService.getDeviceById(req.params.id);
    if (!device) {
      return res.status(404).json({ success: false, error: 'Device not found' });
    }
    const recentSessions = sessionService.listDeviceSessions(device.id, 15);
    const liveLocation = sessionService.getLiveLocation(device.id);
    return res.json({
      success: true,
      device,
      recentSessions,
      liveLocation,
    });
  });

  // Rename device
  router.patch('/:id', requireCsrf, (req, res) => {
    const name = sanitizeText(req.body?.name, 64);
    if (!name) {
      return res.status(400).json({ success: false, error: 'Device name is required' });
    }
    const result = deviceService.renameDevice(req.params.id, name, getClientIp(req));
    if (result.error) {
      return res.status(result.status || 400).json({ success: false, error: result.error });
    }
    hub.notifyDeviceRenamed(result.device);
    return res.json({ success: true, device: result.device });
  });

  // Remove / unpair device (immediately revokes token and disconnects socket)
  router.delete('/:id', requireCsrf, (req, res) => {
    const result = deviceService.unpairDevice(req.params.id, getClientIp(req));
    if (result.error) {
      return res.status(result.status || 404).json({ success: false, error: result.error });
    }
    hub.revokeAndDisconnectDevice(req.params.id);
    return res.json({ success: true, deviceId: req.params.id });
  });

  return router;
}

module.exports = createDevicesRouter;
