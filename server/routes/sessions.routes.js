const express = require('express');
const config = require('../config');
const deviceService = require('../services/device.service');
const sessionService = require('../services/session.service');
const { buildIceServers } = require('../services/crypto.service');
const { requireAdminAuth, requireCsrf } = require('../middleware/auth');
const { getClientIp } = require('../middleware/validate');

function createSessionsRouter(hub) {
  const router = express.Router();
  router.use(requireAdminAuth);

  // List currently pending/active sessions
  router.get('/active', (req, res) => {
    return res.json({
      success: true,
      sessions: sessionService.listActiveSessions(),
      maxConcurrentSessions: config.realtime.maxConcurrentSessions,
    });
  });

  // Fetch ICE/STUN/TURN configuration (generates ephemeral HMAC TURN creds if configured)
  router.get('/ice-config', (req, res) => {
    const iceServers = buildIceServers(config.ice, 'admin');
    const hasTurn = config.ice.turnUrls.length > 0 && (Boolean(config.ice.turnSecret) || Boolean(config.ice.turnUsername));
    return res.json({
      success: true,
      iceServers,
      turnConfigured: hasTurn,
    });
  });

  // Initiate a sharing request (camera, microphone, or location) to a specific online device
  router.post('/request', requireCsrf, (req, res) => {
    const deviceId = typeof req.body?.deviceId === 'string' ? req.body.deviceId.trim() : '';
    const type = typeof req.body?.type === 'string' ? req.body.type.trim().toLowerCase() : '';
    const mode = typeof req.body?.mode === 'string' ? req.body.mode.trim().toLowerCase() : 'live';
    const cameraFacing =
      typeof req.body?.cameraFacing === 'string' ? req.body.cameraFacing.trim().toLowerCase() : 'rear';
    const durationMinutes = req.body?.durationMinutes;

    const device = deviceService.getDeviceById(deviceId);
    if (!device) {
      return res.status(404).json({ success: false, error: 'Device not found' });
    }
    if (device.status !== 'online' || !hub.isDeviceConnected(deviceId)) {
      return res.status(409).json({
        success: false,
        error: 'Device is currently offline. Sharing requests require an active connection.',
      });
    }

    const result = sessionService.createSharingRequest({
      deviceId,
      type,
      mode,
      cameraFacing,
      durationMinutes,
      ipAddress: getClientIp(req),
    });

    if (result.error) {
      return res.status(result.status || 400).json({ success: false, error: result.error });
    }

    const delivered = hub.sendSharingRequestToDevice(result.session);
    if (!delivered) {
      sessionService.terminateSession({
        sessionId: result.session.id,
        actor: 'system',
        reason: 'device_unreachable',
      });
      return res.status(409).json({ success: false, error: 'Device disconnected before receiving request' });
    }

    return res.status(201).json({
      success: true,
      session: result.session,
    });
  });

  // Immediately terminate a pending or active sharing session
  router.post('/:id/terminate', requireCsrf, (req, res) => {
    const result = sessionService.terminateSession({
      sessionId: req.params.id,
      actor: 'admin',
      reason: 'terminated_by_admin',
      ipAddress: getClientIp(req),
    });

    if (result.error) {
      return res.status(result.status || 404).json({ success: false, error: result.error });
    }

    hub.notifySessionTerminated(result.session);
    return res.json({ success: true, session: result.session });
  });

  return router;
}

module.exports = createSessionsRouter;
