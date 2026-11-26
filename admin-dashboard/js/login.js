(function () {
  const form = document.getElementById('loginForm');
  const passwordInput = document.getElementById('adminPassword');
  const errorBox = document.getElementById('loginError');
  const loginBtn = document.getElementById('loginBtn');

  function showError(msg) {
    errorBox.textContent = msg;
    errorBox.classList.add('show');
  }

  function clearError() {
    errorBox.textContent = '';
    errorBox.classList.remove('show');
  }

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    clearError();
    const password = passwordInput.value;
    if (!password) {
      showError('Please enter your password.');
      return;
    }

    loginBtn.disabled = true;
    loginBtn.textContent = 'Signing in...';

    try {
      const res = await fetch('/api/auth/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        credentials: 'same-origin',
        body: JSON.stringify({ password }),
      });
      const data = await res.json().catch(() => ({}));
      if (res.ok && data.success) {
        window.location.replace('/');
        return;
      }
      showError(data.error || 'Authentication failed');
      passwordInput.select();
    } catch (err) {
      showError('Unable to reach server. Check your connection.');
    } finally {
      loginBtn.disabled = false;
      loginBtn.textContent = 'Sign In';
    }
  });
})();
