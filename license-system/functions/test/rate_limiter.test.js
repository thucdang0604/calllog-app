const assert = require('node:assert/strict');
const { test } = require('node:test');
const { createInstanceRateLimiter, createKeyedRateLimiter, trustedClientIp } = require('../rate_limiter');

function mockHeaderRequest(headers = {}, ip = '127.0.0.1', remoteAddress = undefined) {
  const normalized = Object.fromEntries(
    Object.entries(headers).map(([key, value]) => [key.toLowerCase(), value]),
  );
  return {
    get: (name) => normalized[String(name).toLowerCase()] ?? '',
    ip,
    socket: remoteAddress ? { remoteAddress } : undefined,
  };
}

test('shared write guard blocks the next request even when the device changes', () => {
  const limiter = createInstanceRateLimiter(2, 600_000);
  const response = {
    set: () => response,
    status: (status) => ({ json: () => status }),
  };
  let accepted = 0;
  limiter({ body: { deviceId: 'A' } }, response, () => { accepted++; });
  limiter({ body: { deviceId: 'B' } }, response, () => { accepted++; });
  const blocked = limiter({ body: { deviceId: 'C' } }, response, () => { accepted++; });
  assert.equal(accepted, 2);
  assert.equal(blocked, 429);
});

test('trustedClientIp prefers fastly-client-ip and otherwise uses rightmost X-Forwarded-For entry', () => {
  // Proxied through Firebase Hosting CDN (Fastly sets fastly-client-ip; GFE appends Fastly egress IP)
  const hostingReq = mockHeaderRequest({
    'fastly-client-ip': '198.51.100.23',
    'x-forwarded-for': '203.0.113.9, 198.51.100.23, 151.101.1.195',
  });
  assert.equal(trustedClientIp(hostingReq), '198.51.100.23');

  // Direct Cloud Run request with client-forged X-Forwarded-For prefix (single GFE hop)
  const forgedSingleHop = mockHeaderRequest({
    'x-forwarded-for': '203.0.113.9, 192.0.2.5',
  });
  assert.equal(trustedClientIp(forgedSingleHop), '192.0.2.5');

  // Multiple forged entries in X-Forwarded-For still resolve to rightmost proxy-appended IP
  const forgedMultiHop = mockHeaderRequest({
    'x-forwarded-for': '203.0.113.1, 203.0.113.2, 2001:db8::42',
  });
  assert.equal(trustedClientIp(forgedMultiHop), '2001:db8::42');

  // Invalid fastly-client-ip or X-Forwarded-For falls back safely
  const invalidFastly = mockHeaderRequest({
    'fastly-client-ip': 'not-an-ip',
    'x-forwarded-for': '198.51.100.77',
  });
  assert.equal(trustedClientIp(invalidFastly), '198.51.100.77');

  assert.equal(trustedClientIp(mockHeaderRequest({}, '127.0.0.1')), '127.0.0.1');
  assert.equal(trustedClientIp(mockHeaderRequest({}, '', '10.0.0.8')), '10.0.0.8');
});

test('limits each key independently and returns retry timing when exceeded', () => {
  const limiter = createKeyedRateLimiter(1, 60_000, (req) => req.ip);
  const responses = [];
  const call = (ip) => {
    let nextCalled = false;
    const headers = {};
    const response = {
      set: (name, value) => { headers[name] = value; return response; },
      status: (status) => {
        responses.push({ status, headers });
        return { json: (body) => ({ status, body, headers }) };
      },
    };
    const result = limiter({ ip }, response, () => { nextCalled = true; });
    return { nextCalled, result };
  };

  assert.equal(call('192.0.2.1').nextCalled, true);
  assert.equal(call('192.0.2.2').nextCalled, true);
  const blocked = call('192.0.2.1');
  assert.equal(blocked.nextCalled, false);
  assert.equal(blocked.result.status, 429);
  assert.equal(blocked.result.headers['Retry-After'], '60');
  assert.equal(responses.length, 1);
});

test('createKeyedRateLimiter sweeps expired buckets and evicts oldest LRU entry at maxKeys without global 429 lockout', () => {
  let currentNow = 1_000_000;
  const originalNow = Date.now;
  Date.now = () => currentNow;

  try {
    const limiter = createKeyedRateLimiter(2, 60_000, (req) => req.ip, { maxKeys: 3 });
    const call = (ip) => {
      let nextCalled = false;
      const response = {
        set: () => response,
        status: (status) => ({ json: (body) => ({ status, body }) }),
      };
      const result = limiter({ ip }, response, () => { nextCalled = true; });
      return { nextCalled, result };
    };

    // Fill all 3 bucket slots: A, B, C
    assert.equal(call('192.0.2.1').nextCalled, true);
    assert.equal(call('192.0.2.2').nextCalled, true);
    assert.equal(call('192.0.2.3').nextCalled, true);

    // Touch '192.0.2.1' again so '192.0.2.2' becomes the oldest LRU key
    assert.equal(call('192.0.2.1').nextCalled, true);
    // '192.0.2.1' has now used 2/2 requests and is rate-limited
    assert.equal(call('192.0.2.1').nextCalled, false);

    // Inserting a 4th active key must evict LRU ('192.0.2.2'), NOT lock out globally with 429
    const fourth = call('192.0.2.4');
    assert.equal(fourth.nextCalled, true);

    // '192.0.2.1' was recently used so its rate-limit state is still enforced
    assert.equal(call('192.0.2.1').nextCalled, false);

    // '192.0.2.2' was evicted, so a new request gets a fresh bucket (not locked out)
    assert.equal(call('192.0.2.2').nextCalled, true);

    // Advance past window expiry so expired sweep clears slots before any LRU eviction
    currentNow += 61_000;
    assert.equal(call('192.0.2.1').nextCalled, true);
    assert.equal(call('192.0.2.99').nextCalled, true);

    // Default maxKeys (4096) also never triggers global 429 when rotating > 4096 keys
    const defaultLimiter = createKeyedRateLimiter(1, 60_000, (req) => req.ip);
    for (let i = 0; i < 4200; i++) {
      let allowed = false;
      defaultLimiter(
        { ip: `198.51.${Math.floor(i / 256)}.${i % 256}` },
        { set: () => {}, status: () => ({ json: () => 429 }) },
        () => { allowed = true; },
      );
      assert.equal(allowed, true);
    }
  } finally {
    Date.now = originalNow;
  }
});
