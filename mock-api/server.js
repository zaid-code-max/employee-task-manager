'use strict';

// Week 3 Day 11: local training API; no third-party packages.
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');

const HOST = '127.0.0.1';
const PORT = Number(process.env.PORT || 8080);
const DATA_DIR = process.env.DATA_DIR || path.join(__dirname, 'data');
const DB = path.join(DATA_DIR, 'tasks.json');
const MAX_BODY = 64 * 1024;
const TIMEOUT_MS = 15000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

if (!Number.isInteger(PORT) || PORT < 1 || PORT > 65535) {
  throw new Error('Invalid PORT');
}

fs.mkdirSync(DATA_DIR, { recursive: true });

function validTask(t) {
  return t && typeof t === 'object' && !Array.isArray(t) &&
    typeof t.title === 'string' && t.title.trim().length > 0 &&
    typeof t.completed === 'boolean' && typeof t.priority === 'string' &&
    Number.isSafeInteger(t.updatedAt) && t.updatedAt >= 0 &&
    Number.isSafeInteger(t.revision) && t.revision >= 1;
}

function loadTasks() {
  if (!fs.existsSync(DB)) return {};
  const saved = JSON.parse(fs.readFileSync(DB, 'utf8'));
  if (!saved || typeof saved !== 'object' || Array.isArray(saved) ||
      !Object.hasOwn(saved, 'tasks') || !saved.tasks ||
      typeof saved.tasks !== 'object' || Array.isArray(saved.tasks)) {
    throw new Error('Invalid database format; refusing to overwrite it');
  }
  for (const [id, task] of Object.entries(saved.tasks)) {
    if (!UUID.test(id) || id !== id.toLowerCase() || !validTask(task) || task.clientId !== id) {
      throw new Error('Invalid saved task; refusing to overwrite database');
    }
  }
  return saved.tasks;
}

let tasks = loadTasks();
let timeoutNext = false;

function persist(next) {
  const temp = `${DB}.${process.pid}.tmp`;
  try {
    fs.writeFileSync(temp, JSON.stringify({ tasks: next }, null, 2), { encoding: 'utf8', flush: true });
    fs.renameSync(temp, DB);
    tasks = next;
  } finally {
    if (fs.existsSync(temp)) fs.unlinkSync(temp);
  }
}

function send(res, status, body) {
  if (res.destroyed || res.writableEnded) return;
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(body));
}

function readJson(req, res, callback) {
  let size = 0;
  let exceeded = false;
  const chunks = [];
  req.on('data', chunk => {
    if (exceeded) return;
    size += chunk.length;
    if (size > MAX_BODY) {
      exceeded = true;
      send(res, 413, { error: 'Request too large' });
      return;
    }
    chunks.push(chunk);
  });
  req.on('end', () => {
    if (exceeded || res.destroyed) return;
    let body;
    try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
    catch { return send(res, 400, { error: 'Invalid JSON' }); }
    callback(body);
  });
  req.on('error', () => send(res, 400, { error: 'Request interrupted' }));
}

function sameContent(a, b) {
  return a.clientId === b.clientId && a.title === b.title &&
    a.completed === b.completed && a.priority === b.priority &&
    a.updatedAt === b.updatedAt && a.revision === b.revision;
}

const server = http.createServer((req, res) => {
  const route = (req.url || '').split('?')[0];
  if (req.method === 'GET' && route === '/health') {
    return send(res, 200, { status: 'ok' });
  }
  if (req.method === 'GET' && route === '/tasks') {
    return send(res, 200, Object.values(tasks));
  }
  // Test-only fault: delay the next NEW durable write, not an idempotent replay.
  if (req.method === 'POST' && route === '/test/timeout-next') {
    timeoutNext = true;
    req.resume();
    return send(res, 200, { armed: true, delayMs: TIMEOUT_MS });
  }
  const match = /^\/tasks\/([^/]+)$/.exec(route);
  if (match && req.method === 'PUT') {
    if (!UUID.test(match[1])) return send(res, 400, { error: 'Invalid client UUID' });
    const clientId = match[1].toLowerCase();
    return readJson(req, res, body => {
      if (!validTask(body)) return send(res, 400, { error: 'Invalid task fields' });
      if (body.clientId !== undefined && (typeof body.clientId !== 'string' || body.clientId.toLowerCase() !== clientId)) {
        return send(res, 400, { error: 'Client ID mismatch' });
      }
      const incoming = { clientId, title: body.title, completed: body.completed,
        priority: body.priority, updatedAt: body.updatedAt, revision: body.revision };
      const existing = Object.hasOwn(tasks, clientId) ? tasks[clientId] : null;
      if (existing && incoming.revision <= existing.revision) {
        if (sameContent(existing, incoming)) {
          console.log(`REPLAY ${clientId} revision=${incoming.revision}`);
          return send(res, 200, existing);
        }
        return send(res, 409, { error: 'Stale or conflicting revision', serverRevision: existing.revision });
      }
      try { persist({ ...tasks, [clientId]: incoming }); }
      catch (err) {
        console.error('Database write failed:', err.message);
        return send(res, 500, { error: 'Database write failed' });
      }
      console.log(`SAVED ${clientId} revision=${incoming.revision}`);
      const status = existing ? 200 : 201;
      if (timeoutNext) {
        timeoutNext = false;
        console.log(`TEST: response delayed after save ${clientId}`);
        const timer = setTimeout(() => send(res, status, incoming), TIMEOUT_MS);
        res.once('close', () => clearTimeout(timer));
      } else {
        send(res, status, incoming);
      }
    });
  }
  if (match && req.method === 'GET') {
    const id = match[1].toLowerCase();
    if (!UUID.test(id)) return send(res, 400, { error: 'Invalid client UUID' });
    return Object.hasOwn(tasks, id) ? send(res, 200, tasks[id]) : send(res, 404, { error: 'Task not found' });
  }
  return send(res, 404, { error: 'Not found' });
});

server.listen(PORT, HOST, () => console.log(`Mock sync API: http://${HOST}:${PORT} (tasks=${Object.keys(tasks).length})`));
