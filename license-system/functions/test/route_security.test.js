const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const { after, test } = require('node:test');

function invokeExpressApp(handler, { method = 'POST', url = '/', headers = {}, body = {}, ip = '198.51.100.10' }) {
  return new Promise((resolve, reject) => {
    const normalizedHeaders = Object.fromEntries(
      Object.entries(headers).map(([key, value]) => [key.toLowerCase(), value]),
    );
    const req = {
      method,
      url,
      originalUrl: url,
      path: url.split('?')[0],
      headers: normalizedHeaders,
      body,
      _body: true,
      ip,
      socket: { remoteAddress: ip },
      get(name) {
        return normalizedHeaders[String(name).toLowerCase()];
      },
      header(name) {
        return normalizedHeaders[String(name).toLowerCase()];
      },
    };
    const responseHeaders = {};
    const res = {
      statusCode: 200,
      headersSent: false,
      set(name, value) {
        responseHeaders[String(name).toLowerCase()] = value;
        return res;
      },
      setHeader(name, value) {
        responseHeaders[String(name).toLowerCase()] = value;
      },
      getHeader(name) {
        return responseHeaders[String(name).toLowerCase()];
      },
      removeHeader(name) {
        delete responseHeaders[String(name).toLowerCase()];
      },
      status(code) {
        res.statusCode = code;
        return res;
      },
      json(payload) {
        res.headersSent = true;
        resolve({ status: res.statusCode, body: payload, headers: responseHeaders });
        return res;
      },
      end(payload) {
        res.headersSent = true;
        resolve({ status: res.statusCode, body: payload, headers: responseHeaders });
        return res;
      },
    };
    try {
      handler(req, res, (err) => {
        if (err) reject(err);
        else resolve({ status: res.statusCode, body: null, headers: responseHeaders });
      });
    } catch (err) {
      reject(err);
    }
  });
}

process.env.NVPTTT_TELEGRAM_WEBHOOK_SECRET = 'test-webhook-secret-token-value';
process.env.GCLOUD_PROJECT = process.env.GCLOUD_PROJECT || 'demo-nvpttt';

const functionsModule = require('../index');

after(async () => {
  const admin = require('firebase-admin');
  await Promise.all(admin.apps.map((app) => app.delete().catch(() => {})));
});

test('invalid {} bodies on /api/orders and /api/trial/consume return 400 before anonymousWriteRateLimiter', async () => {
  // Send 35 invalid requests (exceeding the 30 / 10 min anonymousWriteRateLimiter cap) across distinct IPs
  for (let i = 0; i < 35; i++) {
    const ip = `198.51.100.${i + 1}`;
    const orderRes = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/orders',
      headers: { 'fastly-client-ip': ip },
      body: {},
    });
    assert.equal(orderRes.status, 400);

    const consumeRes = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/trial/consume',
      headers: { 'fastly-client-ip': ip },
      body: {},
    });
    assert.equal(consumeRes.status, 400);
  }
});

test('unauthenticated Telegram webhook calls return 401 before telegramApp rate limiter', async () => {
  // Send 65 unauthenticated requests (exceeding the 60/min telegramWebhookRateLimiter cap)
  for (let i = 0; i < 65; i++) {
    const badRes = await invokeExpressApp(functionsModule.telegramWebhook, {
      url: '/api/webhook/telegram',
      headers: { 'x-telegram-bot-api-secret-token': 'wrong-secret' },
      body: {},
    });
    assert.equal(badRes.status, 401);
  }

  // A valid authenticated Telegram delivery immediately succeeds with 200 (not 429)
  const validRes = await invokeExpressApp(functionsModule.telegramWebhook, {
    url: '/api/webhook/telegram',
    headers: { 'x-telegram-bot-api-secret-token': 'test-webhook-secret-token-value' },
    body: {},
  });
  assert.equal(validRes.status, 200);
  assert.equal(validRes.body?.success, true);
});

test('/api/license/sync keys rate limiting by trustedClientIp alongside deviceId', async () => {
  const targetBody = { deviceId: 'INVALID-DEVICE' };
  for (let i = 0; i < 8; i++) {
    const res = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/license/sync',
      headers: { 'fastly-client-ip': '203.0.113.10' },
      body: targetBody,
    });
    assert.equal(res.status, 400);
  }

  // 9th call from the same IP for the same deviceId is rate-limited with 429
  const ninthSameIp = await invokeExpressApp(functionsModule.licenseApi, {
    url: '/api/license/sync',
    headers: { 'fastly-client-ip': '203.0.113.10' },
    body: targetBody,
  });
  assert.equal(ninthSameIp.status, 429);

  // Another client IP with the same deviceId is NOT locked out
  const differentIp = await invokeExpressApp(functionsModule.licenseApi, {
    url: '/api/license/sync',
    headers: { 'fastly-client-ip': '203.0.113.11' },
    body: targetBody,
  });
  assert.equal(differentIp.status, 400);
});

test('admin routes enforce requireAdminUser first and rate-limit by verified admin uid across rotating tokens', async () => {
  const admin = require('firebase-admin');
  const authInstance = admin.auth();
  const originalVerifyIdToken = authInstance.verifyIdToken;
  authInstance.verifyIdToken = async (token) => {
    if (token.startsWith('valid-admin-')) {
      return {
        uid: 'verified-admin-uid-001',
        email: 'thucdang2205@gmail.com',
        email_verified: true,
        firebase: { sign_in_provider: 'google.com' },
      };
    }
    if (token === 'other-google-user') {
      return {
        uid: 'other-user-uid',
        email: 'someone@example.com',
        email_verified: true,
        firebase: { sign_in_provider: 'google.com' },
      };
    }
    throw new Error('invalid token');
  };

  try {
    // 20 unauthenticated / unauthorized calls must NOT exhaust the admin uid bucket
    for (let i = 0; i < 10; i++) {
      const unauth = await invokeExpressApp(functionsModule.licenseApi, {
        method: 'GET',
        url: '/api/admin/overview',
        headers: { 'fastly-client-ip': '203.0.113.50' },
      });
      assert.equal(unauth.status, 401);

      const forbidden = await invokeExpressApp(functionsModule.licenseApi, {
        url: '/api/admin/license-action',
        headers: {
          'fastly-client-ip': '203.0.113.50',
          authorization: 'Bearer other-google-user',
        },
        body: {},
      });
      assert.equal(forbidden.status, 403);
    }

    // 12 verified admin requests across different admin routes & rotating Bearer tokens succeed (validation 400 on bad body proves limiter passed)
    for (let i = 0; i < 6; i++) {
      const approveRes = await invokeExpressApp(functionsModule.licenseApi, {
        url: '/api/admin/approve-order',
        headers: {
          'fastly-client-ip': '203.0.113.55',
          authorization: `Bearer valid-admin-approve-${i}`,
        },
        body: { paymentCode: 'INVALID' },
      });
      assert.equal(approveRes.status, 400);

      const actionRes = await invokeExpressApp(functionsModule.licenseApi, {
        url: '/api/admin/license-action',
        headers: {
          'fastly-client-ip': '203.0.113.55',
          authorization: `Bearer valid-admin-action-${i}`,
        },
        body: { deviceId: 'INVALID', action: 'revoke' },
      });
      assert.equal(actionRes.status, 400);
    }

    // 13th request with a brand-new Bearer token for the same admin uid hits the 12/min uid rate limit (429)
    const thirteenth = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/admin/license-action',
      headers: {
        'fastly-client-ip': '203.0.113.55',
        authorization: 'Bearer valid-admin-13th-token',
      },
      body: { deviceId: 'INVALID', action: 'revoke' },
    });
    assert.equal(thirteenth.status, 429);
  } finally {
    authInstance.verifyIdToken = originalVerifyIdToken;
  }
});

test('firebase.json defines non-breaking Hosting security headers and CSP', () => {
  const firebaseJsonPath = path.join(__dirname, '..', '..', 'firebase.json');
  const config = JSON.parse(fs.readFileSync(firebaseJsonPath, 'utf8'));
  const headerRule = config.hosting?.headers?.find((rule) => rule.source === '**');
  assert.ok(headerRule, 'Expected hosting.headers rule for "**"');

  const headerMap = Object.fromEntries(headerRule.headers.map((h) => [h.key.toLowerCase(), h.value]));
  assert.equal(headerMap['x-content-type-options'], 'nosniff');
  assert.equal(headerMap['x-frame-options'], 'DENY');
  assert.equal(headerMap['referrer-policy'], 'strict-origin-when-cross-origin');

  const csp = headerMap['content-security-policy'] || '';
  assert.match(csp, /frame-ancestors 'none'/);
  assert.match(csp, /https:\/\/www\.gstatic\.com/);
  assert.match(csp, /https:\/\/apis\.google\.com/);
  assert.match(csp, /https:\/\/\*\.googleapis\.com/);
  assert.match(csp, /https:\/\/\*\.firebaseapp\.com/);
  assert.match(csp, /https:\/\/accounts\.google\.com/);
});
