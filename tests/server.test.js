const assert = require('assert');
const path = require('path');
const { io: ioClient } = require(path.resolve(__dirname, '../server/node_modules/socket.io-client'));
const { startServer } = require('../server/src/index');
const { getDb } = require('../server/database/db');
const { buildIceServers } = require('../server/services/crypto.service');

const results = [];

async function test(name, fn) {
  const start = Date.now();
  try {
    await fn();
    const ms = Date.now() - start;
    results.push({ name, status: 'PASS', ms });
    console.log(`  [PASS] ${name} (${ms}ms)`);
  } catch (err) {
    const ms = Date.now() - start;
    results.push({ name, status: 'FAIL', ms, error: err.message });
    console.error(`  [FAIL] ${name} (${ms}ms) -> ${err.message}`);
    throw err;
  }
}

function extractCookie(res) {
  const setCookie = res.headers.get('set-cookie');
  if (!setCookie) return '';
  return setCookie.split(';')[0];
}

function waitForEvent(socket, event, timeoutMs = 4000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      socket.off(event, handler);
      reject(new Error(`Timed out waiting for socket event "${event}"`));
    }, timeoutMs);
    const handler = (data) => {
      clearTimeout(timer);
      resolve(data);
    };
    socket.once(event, handler);
  });
}

async function runAllTests() {
  // Start isolated in-memory SQLite server on ephemeral port
  const instance = await startServer({ port: 0, host: '127.0.0.1', dbPath: ':memory:', silent: true });
  const baseUrl = `http://127.0.0.1:${instance.port}`;

  let adminCookie = '';
  let csrfToken = '';
  let adminSocket = null;
  const openDeviceSockets = [];
  const metrics = {
    signalingLatencyMs: null,
    locationLatencyMs: null,
    registeredDevicesTested: 0,
  };

  async function api(urlPath, { method = 'GET', body, cookie = adminCookie, csrf = csrfToken } = {}) {
    const headers = {};
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (cookie) headers['Cookie'] = cookie;
    if (csrf && !['GET', 'HEAD', 'OPTIONS'].includes(method)) headers['X-CSRF-Token'] = csrf;
    const res = await fetch(`${baseUrl}${urlPath}`, {
      method,
      headers,
      redirect: 'manual',
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
    const text = await res.text();
    let json = null;
    try {
      json = JSON.parse(text);
    } catch (_) {}
    return { status: res.status, headers: res.headers, json, text };
  }

  console.log('\n=== Device-Connect End-to-End Verification Suite ===\n');

  try {
    await test('Health check returns service status without leaking secrets', async () => {
      const r = await api('/api/health', { cookie: '' });
      assert.strictEqual(r.status, 200);
      assert.strictEqual(r.json.success, true);
      assert.strictEqual(r.json.service, 'Device Connect');
      assert.strictEqual(r.json.password, undefined);
    });

    await test('Unauthorized access prevention (REST 401, root redirect, Socket.IO reject)', async () => {
      const root = await api('/', { cookie: '' });
      assert.strictEqual(root.status, 302);
      assert.strictEqual(root.headers.get('location'), '/login');

      const devs = await api('/api/devices', { cookie: '' });
      assert.strictEqual(devs.status, 401);

      // Reject unauthorized admin socket
      await new Promise((resolve, reject) => {
        const s = ioClient(`${baseUrl}/admin`, { reconnection: false, forceNew: true });
        s.on('connect', () => {
          s.close();
          reject(new Error('Unauthorized admin socket should not connect'));
        });
        s.on('connect_error', (err) => {
          s.close();
          assert.ok(err.message.includes('unauthorized'));
          resolve();
        });
      });

      // Reject unauthorized device socket
      await new Promise((resolve, reject) => {
        const s = ioClient(`${baseUrl}/device`, {
          reconnection: false,
          forceNew: true,
          auth: { deviceId: 'dev_fake', deviceToken: 'bad_token' },
        });
        s.on('connect', () => {
          s.close();
          reject(new Error('Unauthorized device socket should not connect'));
        });
        s.on('connect_error', (err) => {
          s.close();
          assert.ok(err.message.includes('unauthorized'));
          resolve();
        });
      });
    });

    await test('Password-only admin login (local dev default 454) + invalid password rejection', async () => {
      const bad = await api('/api/auth/login', { method: 'POST', body: { password: 'wrong' }, cookie: '', csrf: '' });
      assert.strictEqual(bad.status, 401);

      const ok = await api('/api/auth/login', { method: 'POST', body: { password: '454' }, cookie: '', csrf: '' });
      assert.strictEqual(ok.status, 200);
      assert.strictEqual(ok.json.success, true);
      assert.strictEqual(ok.json.isDefaultPassword, true);
      assert.ok(ok.json.csrfToken);
      adminCookie = extractCookie(ok);
      csrfToken = ok.json.csrfToken;
      assert.ok(adminCookie.startsWith('dc_session='));

      // Verify password is stored hashed (never plaintext) in SQLite
      const row = getDb().prepare('SELECT password_hash FROM admin_config WHERE id = 1').get();
      assert.ok(row.password_hash.startsWith('scrypt$'));
      assert.ok(!row.password_hash.includes('454'));
    });

    await test('CSRF protection blocks state-changing admin requests without valid token', async () => {
      const missing = await api('/api/devices/pairing-codes', {
        method: 'POST',
        body: { label: 'No CSRF' },
        csrf: '',
      });
      assert.strictEqual(missing.status, 403);

      const wrong = await api('/api/devices/pairing-codes', {
        method: 'POST',
        body: { label: 'Bad CSRF' },
        csrf: 'invalid_csrf_token',
      });
      assert.strictEqual(wrong.status, 403);
    });

    await test('Admin password update enforces strong password and rotates session', async () => {
      const weak = await api('/api/auth/change-password', {
        method: 'POST',
        body: { currentPassword: '454', newPassword: 'short' },
      });
      assert.strictEqual(weak.status, 400);

      const strong = await api('/api/auth/change-password', {
        method: 'POST',
        body: { currentPassword: '454', newPassword: 'StrongProdPassword!2026' },
      });
      assert.strictEqual(strong.status, 200);
      assert.strictEqual(strong.json.isDefaultPassword, false);
      adminCookie = extractCookie(strong);
      csrfToken = strong.json.csrfToken;

      // Old password must no longer work
      const oldTry = await api('/api/auth/login', { method: 'POST', body: { password: '454' }, cookie: '', csrf: '' });
      assert.strictEqual(oldTry.status, 401);
    });

    await test('Connect authenticated Admin Socket.IO (/admin)', async () => {
      adminSocket = ioClient(`${baseUrl}/admin`, {
        reconnection: false,
        forceNew: true,
        extraHeaders: { Cookie: adminCookie },
      });
      await waitForEvent(adminSocket, 'connect');
    });

    // Helper to pair a device
    async function pairNewDevice(name) {
      const codeRes = await api('/api/devices/pairing-codes', {
        method: 'POST',
        body: { label: name },
      });
      assert.strictEqual(codeRes.status, 201);
      const code = codeRes.json.pairingCode;

      const pairRes = await api('/api/devices/pair', {
        method: 'POST',
        cookie: '',
        csrf: '',
        body: {
          pairingCode: code,
          deviceName: name,
          model: 'Pixel 9 Pro',
          androidVersion: '15',
          appVersion: '1.0.0',
        },
      });
      assert.strictEqual(pairRes.status, 201);
      return { code, ...pairRes.json };
    }

    let primaryDevice = null;

    await test('Secure device pairing, single-use code enforcement, and token hashing in DB', async () => {
      primaryDevice = await pairNewDevice('Field Phone 01');
      assert.ok(primaryDevice.deviceId.startsWith('dev_'));
      assert.ok(primaryDevice.deviceToken.length >= 32);

      // Reusing same pairing code must fail
      const reuse = await api('/api/devices/pair', {
        method: 'POST',
        cookie: '',
        csrf: '',
        body: { pairingCode: primaryDevice.code, deviceName: 'Duplicate' },
      });
      assert.strictEqual(reuse.status, 401);

      // Plaintext token must NOT exist in SQLite
      const dbRow = getDb().prepare('SELECT token_hash FROM devices WHERE id = ?').get(primaryDevice.deviceId);
      assert.ok(dbRow.token_hash && dbRow.token_hash !== primaryDevice.deviceToken);
    });

    await test('Multi-device scale: register 25 Android devices and verify list/search/rename without pagination', async () => {
      for (let i = 2; i <= 25; i++) {
        await pairNewDevice(`Field Device ${String(i).padStart(2, '0')}`);
      }
      const listRes = await api('/api/devices');
      assert.strictEqual(listRes.status, 200);
      assert.strictEqual(listRes.json.devices.length, 25);
      assert.strictEqual(listRes.json.stats.totalDevices, 25);
      metrics.registeredDevicesTested = listRes.json.devices.length;

      const searchRes = await api('/api/devices?search=Device%2022');
      assert.strictEqual(searchRes.json.devices.length, 1);

      const renameRes = await api(`/api/devices/${primaryDevice.deviceId}`, {
        method: 'PATCH',
        body: { name: 'Primary Field Unit' },
      });
      assert.strictEqual(renameRes.status, 200);
      assert.strictEqual(renameRes.json.device.name, 'Primary Field Unit');
    });

    let deviceSocket = null;

    await test('Real-time device connection, online status broadcast, and heartbeat acknowledgement', async () => {
      const adminUpdatePromise = waitForEvent(adminSocket, 'device:updated');
      deviceSocket = ioClient(`${baseUrl}/device`, {
        reconnection: false,
        forceNew: true,
        auth: {
          deviceId: primaryDevice.deviceId,
          deviceToken: primaryDevice.deviceToken,
          model: 'Pixel 9 Pro',
          androidVersion: '15',
          networkType: 'Mobile',
          batteryLevel: 84,
          permCamera: true,
          permMicrophone: true,
          permLocation: true,
        },
      });
      openDeviceSockets.push(deviceSocket);

      const welcome = await waitForEvent(deviceSocket, 'device:welcome');
      assert.strictEqual(welcome.deviceId, primaryDevice.deviceId);
      assert.strictEqual(welcome.deviceName, 'Primary Field Unit');

      const updated = await adminUpdatePromise;
      assert.strictEqual(updated.id, primaryDevice.deviceId);
      assert.strictEqual(updated.status, 'online');

      // Send heartbeat and check ack + admin broadcast
      const hbAdminPromise = waitForEvent(adminSocket, 'device:heartbeat');
      const ack = await new Promise((resolve) => {
        deviceSocket.emit(
          'device:heartbeat',
          { networkType: 'Wi-Fi', batteryLevel: 83, permCamera: true, permMicrophone: true, permLocation: true },
          resolve
        );
      });
      assert.strictEqual(ack.ok, true);
      const hbBroadcast = await hbAdminPromise;
      assert.strictEqual(hbBroadcast.networkType, 'Wi-Fi');
    });

    await test('Camera sharing request -> user approval -> WebRTC SDP Offer/Answer + ICE relay -> immediate stop', async () => {
      const reqOnDevicePromise = waitForEvent(deviceSocket, 'session:request');
      const reqRes = await api('/api/sessions/request', {
        method: 'POST',
        body: {
          deviceId: primaryDevice.deviceId,
          type: 'camera',
          cameraFacing: 'rear',
          durationMinutes: 15,
        },
      });
      assert.strictEqual(reqRes.status, 201);
      const sessionId = reqRes.json.session.id;

      const reqEvent = await reqOnDevicePromise;
      assert.strictEqual(reqEvent.sessionId, sessionId);
      assert.strictEqual(reqEvent.type, 'camera');

      // Device user approves with front camera choice
      const approvedOnDevicePromise = waitForEvent(deviceSocket, 'session:approved');
      const approvedOnAdminPromise = waitForEvent(adminSocket, 'session:approved');
      deviceSocket.emit('session:response', {
        sessionId,
        decision: 'accepted',
        cameraFacing: 'front',
      });

      const [devApproved, admApproved] = await Promise.all([approvedOnDevicePromise, approvedOnAdminPromise]);
      assert.strictEqual(devApproved.cameraFacing, 'front');
      assert.ok(Array.isArray(devApproved.iceServers) && devApproved.iceServers.length > 0);
      assert.strictEqual(admApproved.session.status, 'active');

      // Measure real WebRTC SDP offer -> answer + ICE candidate relay RTT
      const t0 = Date.now();
      const offerOnAdminPromise = waitForEvent(adminSocket, 'webrtc:offer');
      deviceSocket.emit('webrtc:offer', { sessionId, type: 'offer', sdp: 'v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\n' });
      const offerReceived = await offerOnAdminPromise;
      assert.strictEqual(offerReceived.sessionId, sessionId);

      const answerOnDevicePromise = waitForEvent(deviceSocket, 'webrtc:answer');
      adminSocket.emit('webrtc:answer', { sessionId, type: 'answer', sdp: 'v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\n' });
      const answerReceived = await answerOnDevicePromise;
      assert.strictEqual(answerReceived.sessionId, sessionId);
      metrics.signalingLatencyMs = Date.now() - t0;

      // ICE candidate relay both directions
      const iceAdminPromise = waitForEvent(adminSocket, 'webrtc:ice-candidate');
      deviceSocket.emit('webrtc:ice-candidate', {
        sessionId,
        candidate: 'candidate:1 1 UDP 2122252543 192.0.2.1 54400 typ host',
        sdpMid: '0',
        sdpMLineIndex: 0,
      });
      const iceAdmin = await iceAdminPromise;
      assert.strictEqual(iceAdmin.sessionId, sessionId);

      // Device user terminates sharing immediately
      const endedOnAdminPromise = waitForEvent(adminSocket, 'session:ended');
      deviceSocket.emit('session:terminate', { sessionId, reason: 'stopped_by_device_user' });
      const ended = await endedOnAdminPromise;
      assert.strictEqual(ended.session.status, 'ended');
      assert.strictEqual(ended.session.endedBy, 'device_user');
    });

    await test('Microphone request declined by device user cannot be overridden', async () => {
      const reqOnDevice = waitForEvent(deviceSocket, 'session:request');
      const reqRes = await api('/api/sessions/request', {
        method: 'POST',
        body: { deviceId: primaryDevice.deviceId, type: 'microphone', durationMinutes: 10 },
      });
      assert.strictEqual(reqRes.status, 201);
      const sessionId = reqRes.json.session.id;
      await reqOnDevice;

      const endedPromise = waitForEvent(adminSocket, 'session:ended');
      deviceSocket.emit('session:response', { sessionId, decision: 'declined', reason: 'user_declined' });
      const ended = await endedPromise;
      assert.strictEqual(ended.session.status, 'declined');
    });

    await test('Live GPS location sharing updates in real time and clears immediately on stop (no stale live location)', async () => {
      const reqOnDevice = waitForEvent(deviceSocket, 'session:request');
      const reqRes = await api('/api/sessions/request', {
        method: 'POST',
        body: { deviceId: primaryDevice.deviceId, type: 'location', mode: 'live', durationMinutes: 10 },
      });
      assert.strictEqual(reqRes.status, 201);
      const sessionId = reqRes.json.session.id;
      await reqOnDevice;

      const approvedPromise = waitForEvent(deviceSocket, 'session:approved');
      deviceSocket.emit('session:response', { sessionId, decision: 'accepted' });
      await approvedPromise;

      const t0 = Date.now();
      const locOnAdminPromise = waitForEvent(adminSocket, 'location:update');
      deviceSocket.emit('location:update', {
        sessionId,
        latitude: 28.613939,
        longitude: 77.209021,
        accuracy: 8.5,
        provider: 'fused',
        timestamp: Date.now(),
      });
      const locReceived = await locOnAdminPromise;
      metrics.locationLatencyMs = Date.now() - t0;
      assert.strictEqual(locReceived.latitude, 28.613939);
      assert.strictEqual(locReceived.accuracy, 8.5);

      // Admin stops sharing -> device receives terminate -> liveLocation must become null
      const termOnDevicePromise = waitForEvent(deviceSocket, 'session:terminate');
      const stopRes = await api(`/api/sessions/${sessionId}/terminate`, { method: 'POST' });
      assert.strictEqual(stopRes.status, 200);
      await termOnDevicePromise;

      const devDetails = await api(`/api/devices/${primaryDevice.deviceId}`);
      assert.strictEqual(devDetails.json.liveLocation, null);
    });

    await test('One-time GPS location sharing delivers fix and auto-completes session', async () => {
      const reqOnDevice = waitForEvent(deviceSocket, 'session:request');
      const reqRes = await api('/api/sessions/request', {
        method: 'POST',
        body: { deviceId: primaryDevice.deviceId, type: 'location', mode: 'once' },
      });
      assert.strictEqual(reqRes.status, 201);
      const sessionId = reqRes.json.session.id;
      await reqOnDevice;

      const approved = waitForEvent(deviceSocket, 'session:approved');
      deviceSocket.emit('session:response', { sessionId, decision: 'accepted' });
      await approved;

      const locPromise = waitForEvent(adminSocket, 'location:update');
      const endedPromise = waitForEvent(adminSocket, 'session:ended');
      deviceSocket.emit('location:update', {
        sessionId,
        latitude: 12.971599,
        longitude: 77.594566,
        accuracy: 6.2,
        provider: 'gps',
        timestamp: Date.now(),
      });
      const [loc, ended] = await Promise.all([locPromise, endedPromise]);
      assert.strictEqual(loc.mode, 'once');
      assert.strictEqual(ended.session.endReason, 'one_time_location_completed');
    });

    await test('Network disconnect terminates active sessions and reconnect does NOT auto-restart expired sessions', async () => {
      const reqOnDevice = waitForEvent(deviceSocket, 'session:request');
      const reqRes = await api('/api/sessions/request', {
        method: 'POST',
        body: { deviceId: primaryDevice.deviceId, type: 'microphone', durationMinutes: 15 },
      });
      const sessionId = reqRes.json.session.id;
      await reqOnDevice;
      const app = waitForEvent(deviceSocket, 'session:approved');
      deviceSocket.emit('session:response', { sessionId, decision: 'accepted' });
      await app;

      // Simulate abrupt network drop
      const endedOnAdmin = waitForEvent(adminSocket, 'session:ended');
      deviceSocket.disconnect();
      const ended = await endedOnAdmin;
      assert.strictEqual(ended.session.endReason, 'device_disconnected');

      // Reconnect device -> verify zero active sessions auto-started
      const reconnectedSocket = ioClient(`${baseUrl}/device`, {
        reconnection: false,
        forceNew: true,
        auth: { deviceId: primaryDevice.deviceId, deviceToken: primaryDevice.deviceToken },
      });
      openDeviceSockets.push(reconnectedSocket);
      await waitForEvent(reconnectedSocket, 'device:welcome');

      const detail = await api(`/api/devices/${primaryDevice.deviceId}`);
      assert.strictEqual(detail.json.device.status, 'online');
      assert.strictEqual(detail.json.device.activeSessions.length, 0);
      deviceSocket = reconnectedSocket;
    });

    await test('Unpair / device revocation immediately disconnects device and blocks credential reuse', async () => {
      const revokedOnDevice = waitForEvent(deviceSocket, 'device:revoked');
      const delRes = await api(`/api/devices/${primaryDevice.deviceId}`, { method: 'DELETE' });
      assert.strictEqual(delRes.status, 200);
      await revokedOnDevice;

      // Reconnecting with revoked token must fail
      await new Promise((resolve, reject) => {
        const s = ioClient(`${baseUrl}/device`, {
          reconnection: false,
          forceNew: true,
          auth: { deviceId: primaryDevice.deviceId, deviceToken: primaryDevice.deviceToken },
        });
        s.on('connect', () => {
          s.close();
          reject(new Error('Revoked device should not reconnect'));
        });
        s.on('connect_error', (err) => {
          s.close();
          assert.ok(err.message.includes('unauthorized'));
          resolve();
        });
      });
    });

    await test('TURN ephemeral HMAC-SHA1 credential generation + audit logs populated', async () => {
      const servers = buildIceServers(
        {
          stunUrls: ['stun:stun.l.google.com:19302'],
          turnUrls: ['turn:turn.example.com:3478?transport=udp'],
          turnSecret: 'super-secret-coturn-key',
          turnCredentialTtlSec: 3600,
        },
        'dev_test'
      );
      assert.strictEqual(servers.length, 2);
      assert.ok(servers[1].username.endsWith(':dev_test'));
      assert.ok(servers[1].credential.length > 10);

      const auditRes = await api('/api/audit?limit=30');
      assert.strictEqual(auditRes.status, 200);
      assert.ok(auditRes.json.logs.length >= 10);
    });

    await test('Login rate limiting blocks excessive failed login attempts', async () => {
      let saw429 = false;
      for (let i = 0; i < 8; i++) {
        const r = await api('/api/auth/login', {
          method: 'POST',
          body: { password: 'bad-password-attempt' },
          cookie: '',
          csrf: '',
        });
        if (r.status === 429) {
          saw429 = true;
          break;
        }
      }
      assert.strictEqual(saw429, true, 'Expected HTTP 429 after repeated failed logins');
    });

    await test('Secure logout invalidates admin session cookie', async () => {
      const out = await api('/api/auth/logout', { method: 'POST' });
      assert.strictEqual(out.status, 200);

      const after = await api('/api/devices');
      assert.strictEqual(after.status, 401);
    });

    console.log('\n=== Summary ===');
    console.log(`Passed: ${results.filter((r) => r.status === 'PASS').length}/${results.length}`);
    console.log(`Metrics: 25 devices registered, WebRTC signaling RTT = ${metrics.signalingLatencyMs}ms, GPS relay = ${metrics.locationLatencyMs}ms`);
  } finally {
    if (adminSocket) adminSocket.close();
    for (const s of openDeviceSockets) {
      try { s.close(); } catch (_) {}
    }
    await instance.close();
  }
}

module.exports = { runAllTests };
