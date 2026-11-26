const { Server } = require('socket.io');
const config = require('../config');
const { parseCookieHeader, getValidAdminSession } = require('../middleware/auth');
const { buildIceServers } = require('./crypto.service');
const deviceService = require('./device.service');
const sessionService = require('./session.service');
const { logAudit } = require('./audit.service');

class RealtimeHub {
  constructor() {
    this.io = null;
    this.adminNs = null;
    this.deviceNs = null;
    this.deviceSockets = new Map(); // deviceId -> socket
    this.reaperTimer = null;
  }

  attach(httpServer) {
    this.io = new Server(httpServer, {
      cors:
        config.corsOrigins.length > 0
          ? { origin: config.corsOrigins, credentials: true }
          : false,
      pingInterval: 20000,
      pingTimeout: 20000,
      maxHttpBufferSize: 1e6,
    });

    this.adminNs = this.io.of('/admin');
    this.deviceNs = this.io.of('/device');

    this.setupAdminNamespace();
    this.setupDeviceNamespace();
    this.startReaper();

    return this;
  }

  setupAdminNamespace() {
    this.adminNs.use((socket, next) => {
      const cookies = parseCookieHeader(socket.handshake.headers.cookie);
      const rawToken = cookies[config.auth.cookieName];
      const session = getValidAdminSession(rawToken);
      if (!session) {
        return next(new Error('unauthorized'));
      }
      socket.data.adminSession = session;
      return next();
    });

    this.adminNs.on('connection', (socket) => {
      // Send initial snapshot of stats
      socket.emit('stats:updated', deviceService.getSummaryStats());

      // Admin -> Device WebRTC signaling relay (strictly scoped to approved active sessions)
      socket.on('webrtc:offer', (payload = {}) => {
        this.relayAdminToDeviceSignal('webrtc:offer', payload);
      });

      socket.on('webrtc:answer', (payload = {}) => {
        this.relayAdminToDeviceSignal('webrtc:answer', payload);
      });

      socket.on('webrtc:ice-candidate', (payload = {}) => {
        this.relayAdminToDeviceSignal('webrtc:ice-candidate', payload);
      });
    });
  }

  setupDeviceNamespace() {
    this.deviceNs.use((socket, next) => {
      const auth = socket.handshake.auth || {};
      const deviceId = typeof auth.deviceId === 'string' ? auth.deviceId.trim() : '';
      const deviceToken = typeof auth.deviceToken === 'string' ? auth.deviceToken.trim() : '';
      const device = deviceService.authenticateDeviceToken(deviceId, deviceToken);
      if (!device) {
        logAudit({
          eventType: 'device_socket_rejected',
          actor: 'device',
          deviceId: deviceId || null,
          ipAddress: socket.handshake.address,
          details: { reason: 'invalid_credentials' },
        });
        return next(new Error('unauthorized'));
      }
      socket.data.deviceId = device.id;
      socket.data.deviceName = device.name;
      return next();
    });

    this.deviceNs.on('connection', (socket) => {
      const deviceId = socket.data.deviceId;
      const auth = socket.handshake.auth || {};

      // Disconnect any stale socket for the same deviceId
      const existing = this.deviceSockets.get(deviceId);
      if (existing && existing.id !== socket.id) {
        existing.data.replaced = true;
        existing.disconnect(true);
      }
      this.deviceSockets.set(deviceId, socket);

      const updatedDevice = deviceService.markDeviceOnline(deviceId, {
        ipAddress: socket.handshake.address,
        networkType: typeof auth.networkType === 'string' ? auth.networkType.slice(0, 32) : null,
        batteryLevel: typeof auth.batteryLevel === 'number' ? auth.batteryLevel : null,
        model: typeof auth.model === 'string' ? auth.model.slice(0, 80) : null,
        androidVersion: typeof auth.androidVersion === 'string' ? auth.androidVersion.slice(0, 32) : null,
        appVersion: typeof auth.appVersion === 'string' ? auth.appVersion.slice(0, 32) : null,
        permCamera: typeof auth.permCamera === 'boolean' ? auth.permCamera : null,
        permMicrophone: typeof auth.permMicrophone === 'boolean' ? auth.permMicrophone : null,
        permLocation: typeof auth.permLocation === 'boolean' ? auth.permLocation : null,
      });

      logAudit({
        eventType: 'device_connected',
        actor: 'device',
        deviceId,
        ipAddress: socket.handshake.address,
        details: { networkType: updatedDevice?.networkType || null },
      });

      // Important: Reconnecting restores control channel ONLY; never restarts expired sessions.
      socket.emit('device:welcome', {
        deviceId,
        deviceName: updatedDevice?.name || socket.data.deviceName,
        heartbeatIntervalMs: config.realtime.heartbeatIntervalMs,
        serverTime: Date.now(),
      });

      if (updatedDevice) {
        this.broadcastDeviceUpdate(updatedDevice);
      }

      // Heartbeat from device
      socket.on('device:heartbeat', (payload = {}, ack) => {
        const refreshed = deviceService.recordDeviceHeartbeat(deviceId, {
          networkType: typeof payload.networkType === 'string' ? payload.networkType.slice(0, 32) : null,
          batteryLevel: typeof payload.batteryLevel === 'number' ? payload.batteryLevel : null,
          permCamera: typeof payload.permCamera === 'boolean' ? payload.permCamera : null,
          permMicrophone: typeof payload.permMicrophone === 'boolean' ? payload.permMicrophone : null,
          permLocation: typeof payload.permLocation === 'boolean' ? payload.permLocation : null,
        });
        if (refreshed) {
          this.adminNs.emit('device:heartbeat', {
            deviceId: refreshed.id,
            status: refreshed.status,
            lastSeenAt: refreshed.lastSeenAt,
            lastHeartbeatAt: refreshed.lastHeartbeatAt,
            batteryLevel: refreshed.batteryLevel,
            networkType: refreshed.networkType,
            permissions: refreshed.permissions,
          });
        }
        if (typeof ack === 'function') {
          ack({ ok: true, serverTime: Date.now() });
        }
      });

      // User approval / decline response for a sharing request
      socket.on('session:response', (payload = {}, ack) => {
        const result = sessionService.respondToSharingRequest({
          sessionId: payload.sessionId,
          deviceId,
          decision: payload.decision,
          cameraFacing: payload.cameraFacing || null,
          reason: typeof payload.reason === 'string' ? payload.reason.slice(0, 120) : null,
        });

        if (result.error) {
          if (typeof ack === 'function') ack({ ok: false, error: result.error });
          return;
        }

        const session = result.session;
        if (session.status === 'active') {
          const iceServers = buildIceServers(config.ice, `${deviceId}:${session.id}`);
          socket.emit('session:approved', {
            sessionId: session.id,
            type: session.type,
            mode: session.mode,
            cameraFacing: session.cameraFacing,
            expiresAt: session.expiresAt,
            iceServers,
          });
          this.adminNs.emit('session:approved', { session, iceServers });
        } else {
          this.adminNs.emit('session:ended', { session });
        }

        this.adminNs.emit('session:updated', session);
        this.broadcastDeviceUpdate(deviceService.getDeviceById(deviceId));
        if (typeof ack === 'function') ack({ ok: true, session });
      });

      // Device user immediately stops active sharing
      socket.on('session:terminate', (payload = {}, ack) => {
        const existingSession = sessionService.getSessionById(payload.sessionId);
        if (!existingSession || existingSession.deviceId !== deviceId) {
          if (typeof ack === 'function') ack({ ok: false, error: 'Session not found' });
          return;
        }
        const result = sessionService.terminateSession({
          sessionId: existingSession.id,
          actor: 'device_user',
          reason: typeof payload.reason === 'string' ? payload.reason.slice(0, 120) : 'stopped_by_device_user',
        });
        if (result.session) {
          this.adminNs.emit('session:ended', { session: result.session });
          this.adminNs.emit('session:updated', result.session);
          this.broadcastDeviceUpdate(deviceService.getDeviceById(deviceId));
        }
        if (typeof ack === 'function') ack({ ok: true });
      });

      // Device -> Admin WebRTC signaling (only for active approved sessions)
      socket.on('webrtc:offer', (payload = {}) => {
        this.relayDeviceToAdminSignal(deviceId, 'webrtc:offer', payload);
      });

      socket.on('webrtc:answer', (payload = {}) => {
        this.relayDeviceToAdminSignal(deviceId, 'webrtc:answer', payload);
      });

      socket.on('webrtc:ice-candidate', (payload = {}) => {
        this.relayDeviceToAdminSignal(deviceId, 'webrtc:ice-candidate', payload);
      });

      // Authorized GPS location updates (only accepted during active location session)
      socket.on('location:update', (payload = {}) => {
        const recorded = sessionService.recordLiveLocation(deviceId, payload.sessionId, payload);
        if (!recorded) return;
        this.adminNs.emit('location:update', recorded.update);

        // One-time location sharing completes automatically after delivering the fresh fix
        if (recorded.session.mode === 'once') {
          const endRes = sessionService.terminateSession({
            sessionId: recorded.session.id,
            actor: 'system',
            reason: 'one_time_location_completed',
          });
          if (endRes.session) {
            socket.emit('session:terminate', {
              sessionId: endRes.session.id,
              reason: 'one_time_location_completed',
              endedBy: 'system',
            });
            this.adminNs.emit('session:ended', { session: endRes.session });
            this.adminNs.emit('session:updated', endRes.session);
            this.broadcastDeviceUpdate(deviceService.getDeviceById(deviceId));
          }
        }
      });

      socket.on('disconnect', (reason) => {
        if (socket.data.replaced) return;
        if (this.deviceSockets.get(deviceId)?.id === socket.id) {
          this.deviceSockets.delete(deviceId);
        }

        const endedSessions = sessionService.endAllDeviceSessions(deviceId, 'device_disconnected', 'system');
        const offlineDevice = deviceService.markDeviceOffline(deviceId);

        logAudit({
          eventType: 'device_disconnected',
          actor: 'device',
          deviceId,
          details: { reason, endedSessions: endedSessions.length },
        });

        for (const s of endedSessions) {
          this.adminNs.emit('session:ended', { session: s });
          this.adminNs.emit('session:updated', s);
        }
        if (offlineDevice) {
          this.broadcastDeviceUpdate(offlineDevice);
        }
      });
    });
  }

  relayDeviceToAdminSignal(deviceId, eventName, payload) {
    if (!payload || typeof payload.sessionId !== 'string') return;
    const session = sessionService.getSessionById(payload.sessionId);
    if (!session || session.deviceId !== deviceId || session.status !== 'active') return;
    if (!['camera', 'microphone'].includes(session.type)) return;

    this.adminNs.emit(eventName, {
      ...payload,
      deviceId,
      sessionId: session.id,
    });
  }

  relayAdminToDeviceSignal(eventName, payload) {
    if (!payload || typeof payload.sessionId !== 'string') return;
    const session = sessionService.getSessionById(payload.sessionId);
    if (!session || session.status !== 'active') return;
    if (!['camera', 'microphone'].includes(session.type)) return;

    const deviceSocket = this.deviceSockets.get(session.deviceId);
    if (deviceSocket && deviceSocket.connected) {
      deviceSocket.emit(eventName, {
        ...payload,
        sessionId: session.id,
      });
    }
  }

  isDeviceConnected(deviceId) {
    const s = this.deviceSockets.get(deviceId);
    return Boolean(s && s.connected);
  }

  sendSharingRequestToDevice(session) {
    const socket = this.deviceSockets.get(session.deviceId);
    if (!socket || !socket.connected) {
      return false;
    }
    socket.emit('session:request', {
      sessionId: session.id,
      type: session.type,
      mode: session.mode,
      cameraFacing: session.cameraFacing,
      durationMinutes: session.durationMinutes,
      approvalExpiresAt: session.expiresAt,
    });
    this.adminNs.emit('session:updated', session);
    this.broadcastDeviceUpdate(deviceService.getDeviceById(session.deviceId));
    return true;
  }

  notifySessionTerminated(session) {
    const socket = this.deviceSockets.get(session.deviceId);
    if (socket && socket.connected) {
      socket.emit('session:terminate', {
        sessionId: session.id,
        reason: session.endReason || 'terminated_by_admin',
        endedBy: session.endedBy || 'admin',
      });
    }
    if (this.adminNs) {
      this.adminNs.emit('session:ended', { session });
      this.adminNs.emit('session:updated', session);
      this.broadcastDeviceUpdate(deviceService.getDeviceById(session.deviceId));
    }
  }

  notifyDeviceRenamed(device) {
    const socket = this.deviceSockets.get(device.id);
    if (socket && socket.connected) {
      socket.emit('device:renamed', { name: device.name });
    }
    this.broadcastDeviceUpdate(device);
  }

  revokeAndDisconnectDevice(deviceId) {
    const socket = this.deviceSockets.get(deviceId);
    if (socket) {
      socket.emit('device:revoked', { reason: 'unpaired_by_admin' });
      socket.disconnect(true);
      this.deviceSockets.delete(deviceId);
    }
    if (this.adminNs) {
      this.adminNs.emit('device:removed', { deviceId });
      this.adminNs.emit('stats:updated', deviceService.getSummaryStats());
    }
  }

  broadcastDeviceUpdate(device) {
    if (!this.adminNs) return;
    if (device) {
      this.adminNs.emit('device:updated', device);
    }
    this.adminNs.emit('stats:updated', deviceService.getSummaryStats());
  }

  startReaper() {
    if (this.reaperTimer) clearInterval(this.reaperTimer);
    this.reaperTimer = setInterval(() => {
      try {
        // 1. Expire overdue pending approval requests & active sharing sessions
        const expired = sessionService.expireOverdueSessions();
        for (const s of expired) {
          this.notifySessionTerminated(s);
        }

        // 2. Mark devices offline if heartbeat is stale (never treat outdated heartbeat as online)
        const staleDeviceIds = deviceService.findStaleOnlineDevices();
        for (const deviceId of staleDeviceIds) {
          const sock = this.deviceSockets.get(deviceId);
          if (sock) {
            sock.disconnect(true);
            this.deviceSockets.delete(deviceId);
          }
          const endedSessions = sessionService.endAllDeviceSessions(deviceId, 'heartbeat_timeout', 'system');
          const offlineDev = deviceService.markDeviceOffline(deviceId);
          for (const s of endedSessions) {
            this.adminNs.emit('session:ended', { session: s });
            this.adminNs.emit('session:updated', s);
          }
          if (offlineDev) {
            this.broadcastDeviceUpdate(offlineDev);
          }
        }
      } catch (err) {
        console.error('[reaper] Error during maintenance cycle:', err.message);
      }
    }, 5000);
    if (this.reaperTimer.unref) this.reaperTimer.unref();
  }

  stop() {
    if (this.reaperTimer) {
      clearInterval(this.reaperTimer);
      this.reaperTimer = null;
    }
    if (this.io) {
      this.io.close();
      this.io = null;
    }
    this.deviceSockets.clear();
  }
}

module.exports = RealtimeHub;
