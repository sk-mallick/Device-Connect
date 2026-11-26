window.DeviceConnectApi = (function () {
  let csrfToken = '';

  function setCsrfToken(token) {
    csrfToken = token || '';
  }

  async function request(url, options = {}) {
    const method = (options.method || 'GET').toUpperCase();
    const headers = { ...(options.headers || {}) };

    if (options.body && !headers['Content-Type']) {
      headers['Content-Type'] = 'application/json';
    }
    if (!['GET', 'HEAD', 'OPTIONS'].includes(method) && csrfToken) {
      headers['X-CSRF-Token'] = csrfToken;
    }

    const res = await fetch(url, {
      ...options,
      method,
      headers,
      credentials: 'same-origin',
      body: options.body && typeof options.body !== 'string' ? JSON.stringify(options.body) : options.body,
    });

    if (res.status === 401 && !url.startsWith('/api/auth/')) {
      window.location.replace('/login');
      throw new Error('Session expired');
    }

    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      const err = new Error(data.error || `Request failed (${res.status})`);
      err.status = res.status;
      err.data = data;
      throw err;
    }
    return data;
  }

  return {
    setCsrfToken,
    getSession: () => request('/api/auth/session'),
    logout: () => request('/api/auth/logout', { method: 'POST' }),
    changePassword: (currentPassword, newPassword) =>
      request('/api/auth/change-password', {
        method: 'POST',
        body: { currentPassword, newPassword },
      }),
    listDevices: (search = '') =>
      request('/api/devices' + (search ? `?search=${encodeURIComponent(search)}` : '')),
    getDevice: (id) => request(`/api/devices/${encodeURIComponent(id)}`),
    createPairingCode: (label = '') =>
      request('/api/devices/pairing-codes', { method: 'POST', body: { label } }),
    renameDevice: (id, name) =>
      request(`/api/devices/${encodeURIComponent(id)}`, { method: 'PATCH', body: { name } }),
    unpairDevice: (id) =>
      request(`/api/devices/${encodeURIComponent(id)}`, { method: 'DELETE' }),
    requestSession: (payload) =>
      request('/api/sessions/request', { method: 'POST', body: payload }),
    terminateSession: (sessionId) =>
      request(`/api/sessions/${encodeURIComponent(sessionId)}/terminate`, { method: 'POST' }),
    getIceConfig: () => request('/api/sessions/ice-config'),
    getAuditLogs: (limit = 40) => request(`/api/audit?limit=${limit}`),
  };
})();
