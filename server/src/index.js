const fs = require('fs');
const http = require('http');
const https = require('https');
const config = require('../config');
const { initDatabase, closeDatabase } = require('../database/db');
const RealtimeHub = require('../services/socket.service');
const createApp = require('./app');

function startServer(options = {}) {
  const dbPath = options.dbPath || config.db.path;
  const port = options.port !== undefined ? options.port : config.port;
  const host = options.host || config.host;

  initDatabase(dbPath);
  const hub = new RealtimeHub();
  const app = createApp(hub);

  let server;
  let protocol = 'http';
  if (config.tls.certPath && config.tls.keyPath) {
    server = https.createServer(
      {
        cert: fs.readFileSync(config.tls.certPath),
        key: fs.readFileSync(config.tls.keyPath),
      },
      app
    );
    protocol = 'https';
  } else {
    server = http.createServer(app);
  }

  hub.attach(server);

  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(port, host, () => {
      const addr = server.address();
      const actualPort = typeof addr === 'object' && addr ? addr.port : port;
      if (!options.silent) {
        console.log(`[Device-Connect] Listening on ${protocol}://${host}:${actualPort} (${config.env})`);
        if (!config.isProduction) {
          console.log('[Device-Connect] Local dev mode active. Change the default admin password before exposing online.');
        }
      }
      resolve({
        server,
        app,
        hub,
        port: actualPort,
        close: () =>
          new Promise((res) => {
            hub.stop();
            server.close(() => {
              closeDatabase();
              res();
            });
          }),
      });
    });
  });
}

if (require.main === module) {
  startServer().catch((err) => {
    console.error('[Device-Connect] Startup failed:', err.message);
    process.exit(1);
  });
}

module.exports = { startServer };
