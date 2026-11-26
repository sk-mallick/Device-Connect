(function () {
  const api = window.DeviceConnectApi;

  const state = {
    devices: new Map(),
    selectedDeviceId: null,
    activeTab: 'camera',
    searchQuery: '',
    sessionMeta: new Map(), // sessionId -> { session, iceServers, startedAt }
    liveLocation: null,     // { deviceId, sessionId, ... } strictly for active session or last completed one-time fix
    socket: null,
    webrtc: null,
    map: null,
    renameTargetId: null,
  };

  // DOM helpers
  const $ = (id) => document.getElementById(id);

  function escapeHtml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function formatRelativeTime(ts) {
    if (!ts) return 'Never';
    const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
    if (diffSec < 10) return 'Just now';
    if (diffSec < 60) return `${diffSec}s ago`;
    if (diffSec < 3600) return `${Math.floor(diffSec / 60)}m ago`;
    if (diffSec < 86400) return `${Math.floor(diffSec / 3600)}h ago`;
    return new Date(ts).toLocaleString();
  }

  function formatDuration(startedAt) {
    if (!startedAt) return '00:00';
    const sec = Math.max(0, Math.floor((Date.now() - startedAt) / 1000));
    const m = String(Math.floor(sec / 60)).padStart(2, '0');
    const s = String(sec % 60).padStart(2, '0');
    return `${m}:${s}`;
  }

  let toastTimer = null;
  function showToast(msg, isError = false) {
    const el = $('toast');
    el.textContent = msg;
    el.style.borderColor = isError ? 'var(--danger-border)' : 'var(--success)';
    el.style.color = isError ? 'var(--danger)' : 'var(--text-primary)';
    el.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('show'), 3500);
  }

  function openModal(id) {
    $(id).classList.add('open');
  }

  function closeModal(id) {
    $(id).classList.remove('open');
  }

  // Stats rendering
  function renderStats(stats) {
    if (!stats) {
      const list = Array.from(state.devices.values());
      const online = list.filter((d) => d.status === 'online').length;
      const active = list.reduce(
        (sum, d) => sum + (d.activeSessions || []).filter((s) => s.status === 'active').length,
        0
      );
      stats = {
        totalDevices: list.length,
        onlineDevices: online,
        offlineDevices: list.length - online,
        activeSessions: active,
      };
    }
    $('statTotal').textContent = stats.totalDevices;
    $('statOnline').textContent = stats.onlineDevices;
    $('statOffline').textContent = stats.offlineDevices;
    $('statActive').textContent = stats.activeSessions;
    $('deviceCountPill').textContent = String(stats.totalDevices);
  }

  // Device table rendering
  function renderDeviceTable() {
    const tbody = $('deviceTableBody');
    const q = state.searchQuery.trim().toLowerCase();
    const list = Array.from(state.devices.values())
      .filter((d) => {
        if (!q) return true;
        return (
          d.name.toLowerCase().includes(q) ||
          d.id.toLowerCase().includes(q) ||
          (d.model || '').toLowerCase().includes(q)
        );
      })
      .sort((a, b) => {
        const rank = (s) => (s === 'online' ? 0 : s === 'connecting' ? 1 : 2);
        const diff = rank(a.status) - rank(b.status);
        if (diff !== 0) return diff;
        return (b.lastSeenAt || b.createdAt || 0) - (a.lastSeenAt || a.createdAt || 0);
      });

    if (list.length === 0) {
      tbody.innerHTML = `<tr><td colspan="5" style="text-align:center; color:var(--text-muted); padding:28px;">${
        q ? 'No matching devices.' : 'No registered devices yet. Click "Pair Device" to add an Android device.'
      }</td></tr>`;
      return;
    }

    tbody.innerHTML = list
      .map((d) => {
        const selected = d.id === state.selectedDeviceId ? 'selected' : '';
        const statusClass =
          d.status === 'online'
            ? 'badge-online'
            : d.status === 'connecting'
            ? 'badge-connecting'
            : 'badge-offline';
        const statusLabel =
          d.status === 'online' ? 'Online' : d.status === 'connecting' ? 'Connecting' : 'Offline';

        const sessions = d.activeSessions || [];
        const sharingHtml =
          sessions.length === 0
            ? '<span class="helper-text">Idle</span>'
            : `<div class="badge-group">${sessions
                .map((s) => {
                  const cls = s.status === 'active' ? 'badge-active' : 'badge-pending';
                  const tag = s.type === 'camera' ? 'Cam' : s.type === 'microphone' ? 'Mic' : 'GPS';
                  return `<span class="badge ${cls}">${tag}${s.status === 'pending' ? ' (Pending)' : ''}</span>`;
                })
                .join('')}</div>`;

        return `
          <tr data-device-id="${escapeHtml(d.id)}" class="${selected}">
            <td>
              <span class="device-name-cell">${escapeHtml(d.name)}</span>
              <span class="device-id-mono">${escapeHtml(d.id)}</span>
            </td>
            <td><span class="badge ${statusClass}"><span class="status-dot"></span>${statusLabel}</span></td>
            <td style="color:var(--text-muted); font-size:12px; white-space:nowrap;">${formatRelativeTime(d.lastSeenAt)}</td>
            <td>${sharingHtml}</td>
            <td>
              <div class="row-actions">
                <button type="button" class="btn btn-secondary btn-sm" data-action="view" data-id="${escapeHtml(d.id)}">View</button>
                <button type="button" class="btn btn-tertiary btn-sm" data-action="rename" data-id="${escapeHtml(d.id)}">Rename</button>
                <button type="button" class="btn btn-danger btn-sm" data-action="unpair" data-id="${escapeHtml(d.id)}">Remove</button>
              </div>
            </td>
          </tr>
        `;
      })
      .join('');
  }

  function findDeviceSession(device, type) {
    if (!device || !device.activeSessions) return null;
    return device.activeSessions.find((s) => s.type === type && (s.status === 'active' || s.status === 'pending')) || null;
  }

  function renderSelectedDevice() {
    const device = state.selectedDeviceId ? state.devices.get(state.selectedDeviceId) : null;
    if (!device) {
      $('noDeviceSelected').classList.remove('hidden');
      $('deviceDetailPanel').classList.add('hidden');
      return;
    }

    $('noDeviceSelected').classList.add('hidden');
    $('deviceDetailPanel').classList.remove('hidden');

    $('detailDeviceName').textContent = device.name;
    $('detailDeviceId').textContent = device.id;

    const statusBadge = $('detailDeviceStatus');
    statusBadge.className = `badge ${
      device.status === 'online' ? 'badge-online' : device.status === 'connecting' ? 'badge-connecting' : 'badge-offline'
    }`;
    statusBadge.innerHTML = `<span class="status-dot"></span>${
      device.status === 'online' ? 'Online' : device.status === 'connecting' ? 'Connecting' : 'Offline'
    }`;

    const perms = device.permissions || {};
    $('detailMetaBar').innerHTML = `
      <span>Model: <code>${escapeHtml(device.model || 'Android')}</code></span>
      <span>Network: <code>${escapeHtml(device.networkType || 'Unknown')}</code></span>
      <span>Battery: <code>${device.batteryLevel != null ? device.batteryLevel + '%' : '--'}</code></span>
      <span>Perms:
        <code>Cam:${perms.camera ? 'OK' : 'Off'}</code>
        <code>Mic:${perms.microphone ? 'OK' : 'Off'}</code>
        <code>GPS:${perms.location ? 'OK' : 'Off'}</code>
      </span>
    `;

    const isOnline = device.status === 'online';

    // 1. Camera section state
    const camSess = findDeviceSession(device, 'camera');
    $('requestCameraBtn').disabled = !isOnline || Boolean(camSess);
    if (camSess) {
      $('cameraRequestBox').classList.add('hidden');
      $('cameraSessionBar').classList.remove('hidden');
      if (camSess.status === 'pending') {
        $('cameraOverlay').classList.remove('hidden');
        $('cameraOverlayTitle').textContent = 'Waiting for User Approval...';
        $('cameraOverlaySubtitle').textContent = 'The Android device user must approve camera sharing.';
        $('cameraConnState').className = 'badge badge-pending';
        $('cameraConnState').textContent = 'Pending Approval';
      } else {
        const videoEl = $('remoteCameraVideo');
        if (!videoEl.srcObject) {
          $('cameraOverlay').classList.remove('hidden');
          $('cameraOverlayTitle').textContent = 'Establishing WebRTC Video...';
          $('cameraOverlaySubtitle').textContent = 'Negotiating encrypted media stream over STUN/TURN.';
        } else {
          $('cameraOverlay').classList.add('hidden');
        }
      }
    } else {
      $('cameraRequestBox').classList.remove('hidden');
      $('cameraSessionBar').classList.add('hidden');
      $('cameraOverlay').classList.remove('hidden');
      $('cameraOverlayTitle').textContent = isOnline ? 'Camera Inactive' : 'Device Offline';
      $('cameraOverlaySubtitle').textContent = isOnline
        ? 'Request camera sharing to start a live WebRTC video stream after user approval.'
        : 'Device must be online to initiate camera sharing.';
      clearCameraPlayer();
    }

    // 2. Microphone section state
    const micSess = findDeviceSession(device, 'microphone');
    $('requestMicBtn').disabled = !isOnline || Boolean(micSess);
    if (micSess) {
      $('micRequestBox').classList.add('hidden');
      $('micSessionBar').classList.remove('hidden');
      if (micSess.status === 'pending') {
        $('micConnState').className = 'badge badge-pending';
        $('micConnState').textContent = 'Pending Approval';
        $('micMuteToggleBtn').disabled = true;
      }
    } else {
      $('micRequestBox').classList.remove('hidden');
      $('micSessionBar').classList.add('hidden');
      $('micMuteToggleBtn').disabled = true;
      clearMicPlayer();
    }

    // 3. Location section state
    const locSess = findDeviceSession(device, 'location');
    $('requestLocBtn').disabled = !isOnline || Boolean(locSess);
    if (locSess) {
      $('locRequestBox').classList.add('hidden');
      $('locSessionBar').classList.remove('hidden');
      if (locSess.status === 'pending') {
        $('locStatusBadge').className = 'badge badge-pending';
        $('locStatusBadge').textContent = 'Pending Approval';
      } else {
        $('locStatusBadge').className = 'badge badge-online';
        $('locStatusBadge').textContent = locSess.mode === 'once' ? 'Fetching Fix' : 'Live Sharing';
      }
    } else {
      $('locRequestBox').classList.remove('hidden');
      $('locSessionBar').classList.add('hidden');
      // Never present an old live location as currently live when session has ended
      if (!state.liveLocation || state.liveLocation.deviceId !== device.id || state.liveLocation.mode !== 'once') {
        clearLocationDisplay();
      }
    }
  }

  function clearCameraPlayer() {
    const videoEl = $('remoteCameraVideo');
    if (videoEl.srcObject) {
      videoEl.srcObject = null;
    }
    $('cameraStatsText').textContent = '--';
  }

  function clearMicPlayer() {
    const audioEl = $('remoteMicAudio');
    if (audioEl.srcObject) {
      audioEl.srcObject = null;
    }
    state.webrtc?.detachAudioVisualizer($('audioVisualizerCanvas'));
    $('micStatsText').textContent = '--';
    $('micMuteToggleBtn').textContent = 'Mute';
  }

  function clearLocationDisplay() {
    $('locLat').textContent = '--';
    $('locLng').textContent = '--';
    $('locAccuracy').textContent = '--';
    $('locUpdated').textContent = '--';
    state.map?.clear();
  }

  function renderLocationPoint(loc, isOneTimeCompleted = false) {
    $('locLat').textContent = loc.latitude.toFixed(6);
    $('locLng').textContent = loc.longitude.toFixed(6);
    $('locAccuracy').textContent = loc.accuracy != null ? `±${Math.round(loc.accuracy)} m` : '--';
    const timeText = new Date(loc.recordedAt || loc.receivedAt).toLocaleTimeString();
    $('locUpdated').textContent = isOneTimeCompleted ? `${timeText} (One-Time)` : timeText;

    const device = state.devices.get(loc.deviceId);
    state.map?.updatePosition({
      latitude: loc.latitude,
      longitude: loc.longitude,
      accuracy: loc.accuracy,
      deviceName: device?.name,
      updatedText: timeText,
    });
  }

  async function selectDevice(deviceId) {
    state.selectedDeviceId = deviceId;
    renderDeviceTable();
    try {
      const data = await api.getDevice(deviceId);
      if (data.device) {
        state.devices.set(data.device.id, data.device);
      }
      if (data.liveLocation) {
        state.liveLocation = data.liveLocation;
      } else if (state.liveLocation && state.liveLocation.deviceId !== deviceId) {
        state.liveLocation = null;
      }
      renderSelectedDevice();
      if (data.liveLocation && state.activeTab === 'location') {
        renderLocationPoint(data.liveLocation, false);
      }
    } catch (err) {
      showToast(err.message, true);
    }
  }

  async function loadDevices() {
    try {
      const data = await api.listDevices();
      state.devices.clear();
      for (const d of data.devices || []) {
        state.devices.set(d.id, d);
      }
      renderStats(data.stats);
      renderDeviceTable();
      if (state.selectedDeviceId && !state.devices.has(state.selectedDeviceId)) {
        state.selectedDeviceId = null;
      }
      renderSelectedDevice();
    } catch (err) {
      showToast(err.message, true);
    }
  }

  function setWsBadge(connected, label) {
    const badge = $('wsStatusBadge');
    badge.className = `status-badge ${connected ? 'online' : 'offline'}`;
    $('wsStatusText').textContent = label;
  }

  function initSocket() {
    const socket = io('/admin', {
      withCredentials: true,
      reconnectionDelay: 1000,
      reconnectionDelayMax: 5000,
    });
    state.socket = socket;

    socket.on('connect', () => {
      setWsBadge(true, 'Connected');
    });

    socket.on('disconnect', () => {
      setWsBadge(false, 'Disconnected');
    });

    socket.on('connect_error', (err) => {
      setWsBadge(false, 'Reconnecting');
      if (err.message === 'unauthorized') {
        window.location.replace('/login');
      }
    });

    socket.on('stats:updated', (stats) => {
      renderStats(stats);
    });

    socket.on('device:updated', (device) => {
      state.devices.set(device.id, device);
      renderDeviceTable();
      renderStats();
      if (device.id === state.selectedDeviceId) {
        renderSelectedDevice();
      }
    });

    socket.on('device:removed', ({ deviceId }) => {
      state.devices.delete(deviceId);
      if (state.selectedDeviceId === deviceId) {
        state.selectedDeviceId = null;
      }
      renderDeviceTable();
      renderStats();
      renderSelectedDevice();
    });

    socket.on('device:heartbeat', (hb) => {
      const existing = state.devices.get(hb.deviceId);
      if (!existing) return;
      existing.status = hb.status;
      existing.lastSeenAt = hb.lastSeenAt;
      existing.lastHeartbeatAt = hb.lastHeartbeatAt;
      existing.batteryLevel = hb.batteryLevel;
      existing.networkType = hb.networkType;
      existing.permissions = hb.permissions;
      renderDeviceTable();
      if (hb.deviceId === state.selectedDeviceId) {
        renderSelectedDevice();
      }
    });

    socket.on('session:approved', ({ session, iceServers }) => {
      state.sessionMeta.set(session.id, {
        session,
        iceServers,
        startedAt: session.approvedAt || Date.now(),
      });
      showToast(`${session.type.toUpperCase()} sharing approved by device user`);
      if (session.type === 'camera' || session.type === 'microphone') {
        state.webrtc.prepareSession({
          sessionId: session.id,
          deviceId: session.deviceId,
          type: session.type,
          iceServers,
        });
      }
      if (session.deviceId === state.selectedDeviceId) {
        renderSelectedDevice();
      }
    });

    socket.on('session:ended', ({ session }) => {
      state.webrtc.closeSession(session.id);
      state.sessionMeta.delete(session.id);

      const isCompletedOneTimeLoc =
        session.type === 'location' && session.endReason === 'one_time_location_completed';

      if (session.type === 'location' && !isCompletedOneTimeLoc) {
        if (state.liveLocation && state.liveLocation.sessionId === session.id) {
          state.liveLocation = null;
        }
      }

      if (session.status === 'declined') {
        showToast(`User declined ${session.type} sharing request`, true);
      } else if (session.status === 'permission_unavailable') {
        showToast(`${session.type} permission unavailable on device`, true);
      } else if (session.status === 'expired') {
        showToast(`${session.type} session expired`, true);
      } else if (isCompletedOneTimeLoc) {
        showToast('One-time GPS location received');
      } else {
        showToast(`${session.type} sharing ended`);
      }

      if (session.deviceId === state.selectedDeviceId) {
        renderSelectedDevice();
        if (isCompletedOneTimeLoc && state.liveLocation) {
          renderLocationPoint(state.liveLocation, true);
        }
      }
    });

    socket.on('location:update', (loc) => {
      state.liveLocation = loc;
      if (loc.deviceId === state.selectedDeviceId) {
        renderLocationPoint(loc, loc.mode === 'once');
      }
    });

    // Attach WebRTC manager
    state.webrtc = new window.WebRtcSessionManager(socket, {
      getSessionInfo: (sessionId) => state.sessionMeta.get(sessionId),
      onStateChange: (sessionId, type, connState) => {
        const badge = type === 'camera' ? $('cameraConnState') : $('micConnState');
        if (!badge) return;
        if (connState === 'connected') {
          badge.className = 'badge badge-online';
          badge.textContent = 'Live';
        } else if (connState === 'failed' || connState === 'disconnected') {
          badge.className = 'badge badge-danger';
          badge.textContent = connState;
        } else {
          badge.className = 'badge badge-pending';
          badge.textContent = connState;
        }
      },
      onTrack: (sessionId, type, stream) => {
        if (type === 'camera') {
          const videoEl = $('remoteCameraVideo');
          videoEl.srcObject = stream;
          videoEl.muted = false;
          videoEl.play().catch(() => {
            videoEl.muted = true;
            videoEl.play().catch(() => {});
          });
          $('cameraOverlay').classList.add('hidden');
        } else if (type === 'microphone') {
          const audioEl = $('remoteMicAudio');
          audioEl.srcObject = stream;
          audioEl.volume = Number($('micVolumeSlider').value) / 100;
          audioEl.muted = false;
          audioEl.play().catch(() => {});
          $('micMuteToggleBtn').disabled = false;
          $('micMuteToggleBtn').textContent = 'Mute';
          state.webrtc.attachAudioVisualizer(stream, $('audioVisualizerCanvas'));
        }
      },
      onStats: (sessionId, type, stats) => {
        const parts = [];
        if (type === 'camera' && stats.width && stats.height) {
          parts.push(`${stats.width}x${stats.height}`);
          if (stats.fps) parts.push(`${stats.fps}fps`);
        }
        parts.push(`${stats.kbps} kbps`);
        if (stats.rttMs != null) parts.push(`${stats.rttMs}ms`);
        parts.push(stats.transportPath);

        if (type === 'camera') {
          $('cameraStatsText').textContent = parts.join(' · ');
        } else if (type === 'microphone') {
          $('micStatsText').textContent = parts.join(' · ');
        }
      },
      onError: (sessionId, msg) => {
        showToast(`Media error: ${msg}`, true);
      },
    });
  }

  // Live duration ticker
  setInterval(() => {
    const device = state.selectedDeviceId ? state.devices.get(state.selectedDeviceId) : null;
    if (!device) return;
    for (const [type, elId] of [
      ['camera', 'cameraDuration'],
      ['microphone', 'micDuration'],
      ['location', 'locDuration'],
    ]) {
      const s = findDeviceSession(device, type);
      if (s && s.status === 'active') {
        $(elId).textContent = formatDuration(s.approvedAt || s.requestedAt);
      } else {
        $(elId).textContent = '00:00';
      }
    }
  }, 1000);

  // Event bindings
  function bindEvents() {
    $('refreshDevicesBtn').addEventListener('click', loadDevices);

    $('deviceSearchInput').addEventListener('input', (e) => {
      state.searchQuery = e.target.value;
      renderDeviceTable();
    });

    $('deviceTableBody').addEventListener('click', async (e) => {
      const btn = e.target.closest('button[data-action]');
      if (btn) {
        e.stopPropagation();
        const action = btn.dataset.action;
        const id = btn.dataset.id;
        if (action === 'view') {
          selectDevice(id);
        } else if (action === 'rename') {
          openRenameModal(id);
        } else if (action === 'unpair') {
          await handleUnpair(id);
        }
        return;
      }
      const tr = e.target.closest('tr[data-device-id]');
      if (tr) {
        selectDevice(tr.dataset.deviceId);
      }
    });

    // Segmented tabs
    document.querySelectorAll('.seg-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        const tab = btn.dataset.tab;
        state.activeTab = tab;
        document.querySelectorAll('.seg-btn').forEach((b) => {
          b.classList.toggle('active', b === btn);
          b.setAttribute('aria-selected', b === btn ? 'true' : 'false');
        });
        document.querySelectorAll('.tab-panel').forEach((p) => {
          p.classList.toggle('active', p.id === `tab-${tab}`);
        });
        if (tab === 'location') {
          state.map.ensureInitialized();
          state.map.invalidate();
          if (state.liveLocation && state.liveLocation.deviceId === state.selectedDeviceId) {
            renderLocationPoint(state.liveLocation, state.liveLocation.mode === 'once');
          }
        }
      });
    });

    $('locModeSelect').addEventListener('change', (e) => {
      $('locDurationGroup').classList.toggle('hidden', e.target.value === 'once');
    });

    // Request buttons
    $('requestCameraBtn').addEventListener('click', async () => {
      if (!state.selectedDeviceId) return;
      try {
        await api.requestSession({
          deviceId: state.selectedDeviceId,
          type: 'camera',
          cameraFacing: $('cameraFacingSelect').value,
          durationMinutes: Number($('cameraDurationSelect').value),
        });
        showToast('Camera sharing request sent to device');
      } catch (err) {
        showToast(err.message, true);
      }
    });

    $('requestMicBtn').addEventListener('click', async () => {
      if (!state.selectedDeviceId) return;
      try {
        await api.requestSession({
          deviceId: state.selectedDeviceId,
          type: 'microphone',
          durationMinutes: Number($('micDurationSelect').value),
        });
        showToast('Microphone sharing request sent to device');
      } catch (err) {
        showToast(err.message, true);
      }
    });

    $('requestLocBtn').addEventListener('click', async () => {
      if (!state.selectedDeviceId) return;
      try {
        await api.requestSession({
          deviceId: state.selectedDeviceId,
          type: 'location',
          mode: $('locModeSelect').value,
          durationMinutes: Number($('locDurationSelect').value),
        });
        showToast('GPS location sharing request sent to device');
      } catch (err) {
        showToast(err.message, true);
      }
    });

    // Stop sharing buttons
    const stopByType = async (type) => {
      const device = state.devices.get(state.selectedDeviceId);
      const sess = findDeviceSession(device, type);
      if (!sess) return;
      try {
        await api.terminateSession(sess.id);
      } catch (err) {
        showToast(err.message, true);
      }
    };
    $('cameraStopBtn').addEventListener('click', () => stopByType('camera'));
    $('micStopBtn').addEventListener('click', () => stopByType('microphone'));
    $('locStopBtn').addEventListener('click', () => stopByType('location'));

    // Fullscreen camera
    $('cameraFullscreenBtn').addEventListener('click', () => {
      const stage = $('cameraVideoStage');
      if (document.fullscreenElement) {
        document.exitFullscreen().catch(() => {});
      } else if (stage.requestFullscreen) {
        stage.requestFullscreen().catch(() => {});
      }
    });

    // Microphone mute & volume
    $('micMuteToggleBtn').addEventListener('click', () => {
      const audioEl = $('remoteMicAudio');
      audioEl.muted = !audioEl.muted;
      $('micMuteToggleBtn').textContent = audioEl.muted ? 'Unmute' : 'Mute';
    });

    $('micVolumeSlider').addEventListener('input', (e) => {
      const val = Number(e.target.value);
      $('micVolumeValue').textContent = `${val}%`;
      $('remoteMicAudio').volume = val / 100;
    });

    // Device detail actions
    $('detailRenameBtn').addEventListener('click', () => {
      if (state.selectedDeviceId) openRenameModal(state.selectedDeviceId);
    });
    $('detailUnpairBtn').addEventListener('click', () => {
      if (state.selectedDeviceId) handleUnpair(state.selectedDeviceId);
    });

    // Modals close buttons
    document.querySelectorAll('[data-close-modal]').forEach((btn) => {
      btn.addEventListener('click', () => closeModal(btn.dataset.closeModal));
    });
    document.querySelectorAll('.modal-backdrop').forEach((backdrop) => {
      backdrop.addEventListener('click', (e) => {
        if (e.target === backdrop) backdrop.classList.remove('open');
      });
    });

    // Pair modal
    $('openPairModalBtn').addEventListener('click', () => {
      $('pairLabelInput').value = '';
      $('pairResultBox').classList.add('hidden');
      openModal('pairModal');
    });

    $('generatePairCodeBtn').addEventListener('click', async () => {
      try {
        const res = await api.createPairingCode($('pairLabelInput').value.trim());
        $('pairServerUrl').textContent = window.location.origin;
        $('pairCodeValue').textContent = res.pairingCode;
        $('pairExpiryText').textContent = `Single-use code expires in ${res.ttlMinutes} minutes (${new Date(res.expiresAt).toLocaleTimeString()}).`;
        $('pairResultBox').classList.remove('hidden');
      } catch (err) {
        showToast(err.message, true);
      }
    });

    $('copyServerUrlBtn').addEventListener('click', () => {
      navigator.clipboard.writeText($('pairServerUrl').textContent);
      showToast('Server URL copied');
    });
    $('copyPairCodeBtn').addEventListener('click', () => {
      navigator.clipboard.writeText($('pairCodeValue').textContent);
      showToast('Pairing code copied');
    });

    // Rename form
    $('renameForm').addEventListener('submit', async (e) => {
      e.preventDefault();
      if (!state.renameTargetId) return;
      const newName = $('renameInput').value.trim();
      if (!newName) return;
      try {
        await api.renameDevice(state.renameTargetId, newName);
        closeModal('renameModal');
        showToast('Device renamed');
      } catch (err) {
        showToast(err.message, true);
      }
    });

    // Security modal & password update
    const openSecurity = () => {
      $('currentPasswordInput').value = '';
      $('newPasswordInput').value = '';
      openModal('securityModal');
      loadAuditLogs();
    };
    $('openSecurityModalBtn').addEventListener('click', openSecurity);
    $('bannerChangePwBtn').addEventListener('click', openSecurity);
    $('refreshAuditBtn').addEventListener('click', loadAuditLogs);

    $('changePasswordForm').addEventListener('submit', async (e) => {
      e.preventDefault();
      try {
        const res = await api.changePassword(
          $('currentPasswordInput').value,
          $('newPasswordInput').value
        );
        api.setCsrfToken(res.csrfToken);
        $('defaultPasswordBanner').classList.add('hidden');
        $('currentPasswordInput').value = '';
        $('newPasswordInput').value = '';
        showToast('Administrator password updated');
        loadAuditLogs();
      } catch (err) {
        showToast(err.message, true);
      }
    });

    // Logout
    $('logoutBtn').addEventListener('click', async () => {
      try {
        await api.logout();
      } finally {
        window.location.replace('/login');
      }
    });
  }

  function openRenameModal(deviceId) {
    const dev = state.devices.get(deviceId);
    if (!dev) return;
    state.renameTargetId = deviceId;
    $('renameInput').value = dev.name;
    openModal('renameModal');
    $('renameInput').focus();
  }

  async function handleUnpair(deviceId) {
    const dev = state.devices.get(deviceId);
    if (!dev) return;
    if (!window.confirm(`Unpair "${dev.name}" (${dev.id})? This immediately revokes its credentials and stops any active sharing.`)) {
      return;
    }
    try {
      await api.unpairDevice(deviceId);
      showToast('Device unpaired and credentials revoked');
    } catch (err) {
      showToast(err.message, true);
    }
  }

  async function loadAuditLogs() {
    const listEl = $('auditLogList');
    try {
      const data = await api.getAuditLogs(40);
      const logs = data.logs || [];
      if (logs.length === 0) {
        listEl.innerHTML = '<div class="audit-row"><span class="helper-text">No security events recorded yet.</span></div>';
        return;
      }
      listEl.innerHTML = logs
        .map(
          (l) => `
          <div class="audit-row">
            <div>
              <strong style="color:var(--text-primary);">${escapeHtml(l.event_type)}</strong>
              <span class="helper-text"> · ${escapeHtml(l.actor)}${l.device_id ? ` · ${escapeHtml(l.device_id)}` : ''}</span>
            </div>
            <span class="helper-text" style="white-space:nowrap;">${new Date(l.created_at).toLocaleTimeString()}</span>
          </div>
        `
        )
        .join('');
    } catch (err) {
      listEl.innerHTML = `<div class="audit-row"><span style="color:var(--danger);">${escapeHtml(err.message)}</span></div>`;
    }
  }

  async function bootstrap() {
    try {
      const session = await api.getSession();
      if (!session.authenticated) {
        window.location.replace('/login');
        return;
      }
      api.setCsrfToken(session.csrfToken);
      if (session.isDefaultPassword) {
        $('defaultPasswordBanner').classList.remove('hidden');
      }
    } catch (_) {
      window.location.replace('/login');
      return;
    }

    state.map = new window.LiveLocationMap('locationMap');
    // Draw clean flat baseline on audio canvas
    const c = $('audioVisualizerCanvas');
    if (c) {
      const ctx = c.getContext('2d');
      ctx.fillStyle = '#0D0D0D';
      ctx.fillRect(0, 0, c.width, c.height);
      ctx.strokeStyle = '#333333';
      ctx.beginPath();
      ctx.moveTo(0, c.height / 2);
      ctx.lineTo(c.width, c.height / 2);
      ctx.stroke();
    }

    bindEvents();
    initSocket();
    await loadDevices();
  }

  bootstrap();
})();
