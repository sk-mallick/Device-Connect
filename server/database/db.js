const fs = require('fs');
const path = require('path');
const { DatabaseSync } = require('node:sqlite');
const config = require('../config');
const { hashPassword } = require('../services/crypto.service');

let dbInstance = null;

function initDatabase(dbPath = config.db.path) {
  if (dbPath !== ':memory:') {
    const dir = path.dirname(dbPath);
    fs.mkdirSync(dir, { recursive: true });
  }

  const db = new DatabaseSync(dbPath);
  const schemaPath = path.join(__dirname, 'schema.sql');
  const schemaSql = fs.readFileSync(schemaPath, 'utf8');
  db.exec(schemaSql);

  // Seed admin config if not initialized
  const existing = db.prepare('SELECT id FROM admin_config WHERE id = 1').get();
  if (!existing) {
    const initialPw = config.auth.initialPassword;
    if (config.isProduction && (!initialPw || initialPw === '454' || initialPw.length < 12)) {
      throw new Error(
        'SECURITY BLOCK: Production deployment requires a strong ADMIN_INITIAL_PASSWORD (>= 12 chars) instead of the local development default "454".'
      );
    }
    const now = Date.now();
    const isDefault = initialPw === '454' ? 1 : 0;
    db.prepare(
      `INSERT INTO admin_config (id, password_hash, is_default_password, password_updated_at, created_at)
       VALUES (1, ?, ?, ?, ?)`
    ).run(hashPassword(initialPw), isDefault, now, now);
  }

  // On fresh server start, mark any stale 'online'/'connecting' devices as 'offline'
  // and end any leftover active/pending sessions so stale state is never shown as live.
  const now = Date.now();
  db.prepare(`UPDATE devices SET status = 'offline' WHERE status != 'offline'`).run();
  db.prepare(
    `UPDATE sharing_sessions
     SET status = 'ended', ended_at = ?, ended_by = 'system', end_reason = 'server_restart'
     WHERE status IN ('pending', 'active')`
  ).run(now);

  dbInstance = db;
  return db;
}

function getDb() {
  if (!dbInstance) {
    return initDatabase();
  }
  return dbInstance;
}

function closeDatabase() {
  if (dbInstance) {
    try {
      dbInstance.close();
    } catch (_) {
      // ignore close errors
    }
    dbInstance = null;
  }
}

module.exports = {
  initDatabase,
  getDb,
  closeDatabase,
};
