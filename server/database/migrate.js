const { initDatabase, closeDatabase } = require('./db');
const config = require('../config');

function runMigration() {
  console.log(`[migrate] Initializing Device-Connect SQLite database at: ${config.db.path}`);
  const db = initDatabase(config.db.path);
  const tables = db
    .prepare("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
    .all()
    .map((r) => r.name);
  console.log(`[migrate] Verified tables: ${tables.join(', ')}`);
  const adminRow = db.prepare('SELECT is_default_password, created_at FROM admin_config WHERE id = 1').get();
  if (adminRow && adminRow.is_default_password === 1) {
    console.log('[migrate] Admin password initialized to local dev default. Change before internet exposure.');
  } else {
    console.log('[migrate] Admin password initialized with custom password.');
  }
  closeDatabase();
}

if (require.main === module) {
  runMigration();
}

module.exports = { runMigration };
