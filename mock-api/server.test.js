'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');

// Verify server.js file existence and DATA_DIR support
const SERVER_SCRIPT = path.join(__dirname, 'server.js');
assert.ok(fs.existsSync(SERVER_SCRIPT), 'server.js must exist in mock-api/');
const serverSource = fs.readFileSync(SERVER_SCRIPT, 'utf8');
assert.ok(serverSource.includes('DATA_DIR'), 'server.js must support DATA_DIR configuration');

// Function to find an available TCP port dynamically
function getAvailablePort() {
  return new Promise((resolve, reject) => {
    const srv = http.createServer();
    srv.listen(0, '127.0.0.1', () => {
      const port = srv.address().port;
      srv.close(() => resolve(port));
    });
    srv.on('error', reject);
  });
}

function request(options, body = null, timeoutMs = 5000) {
  return new Promise((resolve, reject) => {
    const opts = { ...options, timeout: timeoutMs };
    const req = http.request(opts, res => {
      let data = '';
      res.on('data', chunk => { data += chunk; });
      res.on('end', () => {
        let parsed;
        try { parsed = JSON.parse(data); } catch { parsed = data; }
        resolve({ status: res.statusCode, body: parsed, errorType: null });
      });
    });

    req.on('timeout', () => {
      req.destroy(new Error('CLIENT_TIMEOUT'));
    });

    req.on('error', err => {
      if (err.message === 'CLIENT_TIMEOUT' || err.code === 'ECONNRESET') {
        resolve({ status: 0, body: null, errorType: 'TIMEOUT' });
      } else {
        reject(err);
      }
    });

    if (body) {
      req.write(typeof body === 'string' ? body : JSON.stringify(body));
    }
    req.end();
  });
}

test('Mock API Server — End-to-End Idempotency & Retry Test Suite', async t => {
  // Use unique temporary directory for isolation
  const tempDir = fs.mkdtempSync(path.join(os.tmpdir(), 'mock-api-test-'));
  const testDbFile = path.join(tempDir, 'tasks.json');
  const testPort = await getAvailablePort();

  // Spawn isolated server instance
  const serverProcess = spawn('node', [SERVER_SCRIPT], {
    env: { ...process.env, PORT: String(testPort), DATA_DIR: tempDir },
    stdio: 'ignore'
  });

  // Stop server before cleaning temporary files in t.after
  t.after(async () => {
    if (!serverProcess.killed) {
      serverProcess.kill('SIGTERM');
      await new Promise(resolve => serverProcess.on('exit', resolve));
    }
    if (fs.existsSync(tempDir)) {
      fs.rmSync(tempDir, { recursive: true, force: true });
    }
  });

  // Verify spawned server is ready
  let ready = false;
  for (let i = 0; i < 30; i++) {
    try {
      const health = await request({ host: '127.0.0.1', port: testPort, path: '/health', method: 'GET' });
      if (health.status === 200 && health.body.status === 'ok') {
        ready = true;
        break;
      }
    } catch {}
    await new Promise(r => setTimeout(r, 100));
  }
  assert.ok(ready, `Server failed to start on port ${testPort}`);

  const testClientId = '550e8400-e29b-41d4-a716-446655440000';
  const taskPayload = {
    clientId: testClientId,
    title: 'Node.js Test Task',
    completed: false,
    priority: 'High',
    updatedAt: 10000,
    revision: 1
  };

  await t.test('1. Initial task creation with stable UUID', async () => {
    const res = await request(
      {
        host: '127.0.0.1',
        port: testPort,
        path: `/tasks/${testClientId}`,
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' }
      },
      taskPayload
    );

    assert.strictEqual(res.status, 201);
    assert.strictEqual(res.body.clientId, testClientId);
    assert.strictEqual(res.body.title, 'Node.js Test Task');
    assert.strictEqual(res.body.revision, 1);

    // Verify task is saved in isolated database
    const dbData = JSON.parse(fs.readFileSync(testDbFile, 'utf8'));
    assert.ok(dbData.tasks[testClientId]);
    assert.strictEqual(Object.keys(dbData.tasks).length, 1);
    assert.deepStrictEqual(dbData.tasks[testClientId], taskPayload);
  });

  await t.test('2. Identical request replay without duplicate records', async () => {
    const res = await request(
      {
        host: '127.0.0.1',
        port: testPort,
        path: `/tasks/${testClientId}`,
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' }
      },
      taskPayload
    );

    assert.strictEqual(res.status, 200);
    assert.strictEqual(res.body.clientId, testClientId);

    // Verify exactly one record exists in database for this UUID
    const dbData = JSON.parse(fs.readFileSync(testDbFile, 'utf8'));
    assert.strictEqual(Object.keys(dbData.tasks).length, 1);
    assert.deepStrictEqual(dbData.tasks[testClientId], taskPayload);
  });

  await t.test('3. Server saves task but client response times out', async () => {
    const timeoutClientId = '770e8400-e29b-41d4-a716-446655449999';
    const timeoutTaskPayload = {
      clientId: timeoutClientId,
      title: 'Timeout Test Task',
      completed: false,
      priority: 'Medium',
      updatedAt: 20000,
      revision: 1
    };

    // Arm timeout-next fault
    const armRes = await request({
      host: '127.0.0.1',
      port: testPort,
      path: '/test/timeout-next',
      method: 'POST'
    });
    assert.strictEqual(armRes.status, 200);
    assert.strictEqual(armRes.body.armed, true);

    // Send PUT request with a bounded short client timeout (500ms)
    const timeoutRes = await request(
      {
        host: '127.0.0.1',
        port: testPort,
        path: `/tasks/${timeoutClientId}`,
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' }
      },
      timeoutTaskPayload,
      500
    );

    assert.strictEqual(timeoutRes.errorType, 'TIMEOUT', 'Request must register as a client timeout');

    // Verify server saved the task despite client timing out before response
    await new Promise(r => setTimeout(r, 200));
    const dbData = JSON.parse(fs.readFileSync(testDbFile, 'utf8'));
    assert.ok(dbData.tasks[timeoutClientId]);
    assert.deepStrictEqual(dbData.tasks[timeoutClientId], timeoutTaskPayload);

    // Step 4: Retry with the same UUID and revision & verify identical persisted content
    const retryRes = await request(
      {
        host: '127.0.0.1',
        port: testPort,
        path: `/tasks/${timeoutClientId}`,
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' }
      },
      timeoutTaskPayload
    );

    assert.strictEqual(retryRes.status, 200);
    assert.strictEqual(retryRes.body.clientId, timeoutClientId);
    assert.strictEqual(retryRes.body.revision, 1);

    // Verify exactly 2 tasks total exist in DB with identical UUID, revision and content
    const finalDbData = JSON.parse(fs.readFileSync(testDbFile, 'utf8'));
    assert.strictEqual(Object.keys(finalDbData.tasks).length, 2);
    assert.deepStrictEqual(finalDbData.tasks[timeoutClientId], timeoutTaskPayload);
  });
});
