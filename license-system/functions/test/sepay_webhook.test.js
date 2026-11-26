const crypto = require('node:crypto');
const assert = require('node:assert/strict');
const { after, test } = require('node:test');
const { Firestore } = require('@google-cloud/firestore');
const { createOrReusePendingOrder } = require('../pending_orders');
const { PLANS, approvePendingOrder } = require('../license_orders');
const {
  extractPaymentCode,
  processSePayWebhook,
  verifySePaySecret,
} = require('../sepay_webhook');

process.env.NVPTTT_TELEGRAM_WEBHOOK_SECRET = process.env.NVPTTT_TELEGRAM_WEBHOOK_SECRET || 'test-telegram-secret';
process.env.GCLOUD_PROJECT = process.env.GCLOUD_PROJECT || 'demo-nvpttt';

const functionsModule = require('../index');

const db = new Firestore({
  projectId: process.env.GCLOUD_PROJECT || 'demo-nvpttt',
  databaseId: 'default',
});

after(async () => {
  await db.terminate();
  const admin = require('firebase-admin');
  await Promise.all(admin.apps.map((app) => app.delete().catch(() => {})));
});

function invokeExpressApp(handler, { method = 'POST', url = '/', headers = {}, body = {}, ip = '198.51.100.20' }) {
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

function randomDeviceId() {
  const hex = crypto.randomBytes(8).toString('hex').toUpperCase();
  return `SMS-${hex.slice(0, 8)}-${hex.slice(8)}`;
}

async function cleanupSePayTest(deviceIds, webhookTxIds = []) {
  const batch = db.batch();
  for (const deviceId of deviceIds) {
    batch.delete(db.collection('licenses').doc(deviceId));
    for (const collection of ['orders', 'pendingOrderPointers', 'transactions', 'auditLogs']) {
      const snap = await db.collection(collection).where('deviceId', '==', deviceId).get();
      snap.docs.forEach((doc) => batch.delete(doc.ref));
    }
  }
  for (const txId of webhookTxIds) {
    batch.delete(db.collection('webhookTransactions').doc(`sepay_${txId}`));
    batch.delete(db.collection('transactions').doc(`sepay-${txId}`));
  }
  await batch.commit();
}

test('verifySePaySecret and extractPaymentCode validate secrets and extract NVPTTT codes', () => {
  assert.equal(verifySePaySecret('super-secret-value', 'super-secret-value'), true);
  assert.equal(verifySePaySecret('super-secret-value', 'wrong-secret-value'), false);
  assert.equal(verifySePaySecret('super-secret-value', 'short'), false);
  assert.equal(verifySePaySecret('', 'anything'), false);

  assert.equal(
    extractPaymentCode({ content: 'IBFT nvpttt0123456789abcdef chuyen khoan' }),
    'NVPTTT0123456789ABCDEF',
  );
  assert.equal(
    extractPaymentCode({ content: 'khong co ma', description: 'FT2401 NVPTTT1122334455667788' }),
    'NVPTTT1122334455667788',
  );
  assert.equal(extractPaymentCode({ content: 'chuyen tien an trua' }), '');
});

test('POST /api/webhook/sepay returns 503 when SEPAY_WEBHOOK_SECRET is unset or empty', async () => {
  const originalSecret = process.env.SEPAY_WEBHOOK_SECRET;
  try {
    delete process.env.SEPAY_WEBHOOK_SECRET;
    const resUnset = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: { authorization: 'Apikey anything' },
      body: { id: 1, transferType: 'in', transferAmount: 50000, content: 'NVPTTT0123456789ABCDEF' },
    });
    assert.equal(resUnset.status, 503);
    assert.equal(resUnset.body?.error, 'sepay_webhook_disabled');

    process.env.SEPAY_WEBHOOK_SECRET = '   ';
    const resEmpty = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: { 'x-sepay-secret': 'anything' },
      body: {},
    });
    assert.equal(resEmpty.status, 503);
    assert.equal(resEmpty.body?.error, 'sepay_webhook_disabled');
  } finally {
    if (originalSecret === undefined) delete process.env.SEPAY_WEBHOOK_SECRET;
    else process.env.SEPAY_WEBHOOK_SECRET = originalSecret;
  }
});

test('POST /api/webhook/sepay enforces timing-safe auth BEFORE rate limiting for both Apikey and X-SePay-Secret', async () => {
  const originalSecret = process.env.SEPAY_WEBHOOK_SECRET;
  const secret = 'sepay-test-shared-secret-9876543210';
  process.env.SEPAY_WEBHOOK_SECRET = secret;
  try {
    // Send 65 invalid-secret calls from the same IP (> 60/min webhook rate limit) -> ALL must return 401
    for (let i = 0; i < 65; i++) {
      const bad = await invokeExpressApp(functionsModule.licenseApi, {
        url: '/api/webhook/sepay',
        headers: {
          'fastly-client-ip': '203.0.113.88',
          authorization: i % 2 === 0 ? 'Apikey wrong-secret' : 'Bearer wrong-scheme',
        },
        body: { id: i + 1, transferType: 'out', transferAmount: 1000 },
      });
      assert.equal(bad.status, 401);
    }

    // Authenticated request via Authorization: Apikey immediately succeeds (200, NOT 429)
    const okApiKey = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: {
        'fastly-client-ip': '203.0.113.88',
        authorization: `Apikey ${secret}`,
      },
      body: { id: 9001, transferType: 'out', transferAmount: 50000 },
    });
    assert.equal(okApiKey.status, 200);
    assert.equal(okApiKey.body?.ignored, true);

    // Authenticated request via X-SePay-Secret also succeeds
    const okHeader = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: {
        'fastly-client-ip': '203.0.113.88',
        'x-sepay-secret': secret,
      },
      body: { id: 9002, transferType: 'in', transferAmount: 0 },
    });
    assert.equal(okHeader.status, 200);
    assert.equal(okHeader.body?.ignored, true);
  } finally {
    if (originalSecret === undefined) delete process.env.SEPAY_WEBHOOK_SECRET;
    else process.env.SEPAY_WEBHOOK_SECRET = originalSecret;
  }
});

test('SePay webhook approves matching pending order, rejects replay without double-extending, and safely ignores debit/insufficient/permanent', async () => {
  assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run this test with the Firestore emulator.');
  const originalSecret = process.env.SEPAY_WEBHOOK_SECRET;
  const secret = 'sepay-emulator-secret-abcdef123456';
  process.env.SEPAY_WEBHOOK_SECRET = secret;

  const deviceId = randomDeviceId();
  const permDeviceId = randomDeviceId();
  const suffix = crypto.randomBytes(4).toString('hex');
  const txDebit = `debit_${suffix}`;
  const txShort = `short_${suffix}`;
  const txOk1 = `ok1_${suffix}`;
  const txOk2 = `ok2_${suffix}`;
  const txPerm = `perm_${suffix}`;

  try {
    // 1. Create pending 30D order (50,000 VND)
    const order1 = await createOrReusePendingOrder({
      db,
      deviceId,
      planId: '30D',
      plan: PLANS['30D'],
      accountNumber: '19034108972011',
      accountName: 'DANG TRI THUC',
    });
    const code1 = order1.record.paymentCode;

    // 2. Outgoing debit ("out") ignored safely without touching order/license
    const debitRes = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: { authorization: `Apikey ${secret}`, 'fastly-client-ip': '203.0.113.91' },
      body: {
        id: txDebit,
        transferType: 'out',
        transferAmount: 50000,
        content: `Transfer ${code1}`,
        gateway: 'MBBank',
        transactionDate: '2026-11-26 10:00:00',
        referenceCode: 'FT-DEBIT-1',
      },
    });
    assert.equal(debitRes.status, 200);
    assert.equal(debitRes.body?.ignored, true);
    assert.equal((await db.collection('orders').doc(code1).get()).get('status'), 'pending');
    assert.equal((await db.collection('licenses').doc(deviceId).get()).exists, false);

    // 3. Insufficient amount (< 50,000) recorded/ignored safely without approving
    const shortRes = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: { 'x-sepay-secret': secret, 'fastly-client-ip': '203.0.113.91' },
      body: {
        id: txShort,
        transferType: 'in',
        transferAmount: 49000,
        content: `IBFT ${code1} thieu tien`,
        gateway: 'MBBank',
        transactionDate: '2026-11-26 10:01:00',
        referenceCode: 'FT-SHORT-1',
      },
    });
    assert.equal(shortRes.status, 200);
    assert.equal(shortRes.body?.ignored, true);
    assert.equal(shortRes.body?.reason, 'insufficient_amount');
    assert.equal((await db.collection('orders').doc(code1).get()).get('status'), 'pending');
    assert.equal((await db.collection('licenses').doc(deviceId).get()).exists, false);
    assert.equal((await db.collection('webhookTransactions').doc(`sepay_${txShort}`).get()).get('reason'), 'insufficient_amount');
    assert.equal((await db.collection('transactions').doc(`sepay-${txShort}`).get()).get('status'), 'unmatched');

    // 4. Valid credit approves order + activates license + writes webhookTransactions & auditLogs atomically
    const validPayload = {
      id: txOk1,
      transferType: 'in',
      transferAmount: 50000,
      content: `IBFT ${code1} thanh toan`,
      description: `SePay ${code1}`,
      gateway: 'MBBank',
      transactionDate: '2026-11-26 10:05:00',
      referenceCode: 'FT-OK-1',
    };
    const [firstCall, replayConcurrent] = await Promise.all([
      invokeExpressApp(functionsModule.licenseApi, {
        url: '/api/webhook/sepay',
        headers: { authorization: `Apikey ${secret}`, 'fastly-client-ip': '203.0.113.91' },
        body: validPayload,
      }),
      invokeExpressApp(functionsModule.licenseApi, {
        url: '/api/webhook/sepay',
        headers: { authorization: `Apikey ${secret}`, 'fastly-client-ip': '203.0.113.91' },
        body: validPayload,
      }),
    ]);
    assert.equal(firstCall.status, 200);
    assert.equal(replayConcurrent.status, 200);
    const outcomes = [Boolean(firstCall.body?.approved), Boolean(replayConcurrent.body?.approved)].sort();
    assert.deepEqual(outcomes, [false, true]);
    const dupes = [Boolean(firstCall.body?.duplicate), Boolean(replayConcurrent.body?.duplicate)].sort();
    assert.deepEqual(dupes, [false, true]);

    const licenseAfterFirst = (await db.collection('licenses').doc(deviceId).get()).data();
    assert.equal(licenseAfterFirst.status, 'active');
    assert.equal(licenseAfterFirst.plan, '30D');
    assert.equal(licenseAfterFirst.source, 'sepay-webhook');
    assert.equal((await db.collection('orders').doc(code1).get()).get('status'), 'paid');
    assert.equal((await db.collection('webhookTransactions').doc(`sepay_${txOk1}`).get()).get('status'), 'approved');

    // 5. Explicit sequential replay of same txId returns { duplicate: true } and NEVER double-extends!
    const replaySequential = await invokeExpressApp(functionsModule.licenseApi, {
      url: '/api/webhook/sepay',
      headers: { authorization: `Apikey ${secret}`, 'fastly-client-ip': '203.0.113.91' },
      body: validPayload,
    });
    assert.equal(replaySequential.status, 200);
    assert.equal(replaySequential.body?.duplicate, true);
    const licenseAfterReplay = (await db.collection('licenses').doc(deviceId).get()).data();
    assert.equal(licenseAfterReplay.expiresAt, licenseAfterFirst.expiresAt);

    // 6. Second renewal order (90D) extends cleanly from existing expiry
    const order2 = await createOrReusePendingOrder({
      db,
      deviceId,
      planId: '90D',
      plan: PLANS['90D'],
      accountNumber: '19034108972011',
      accountName: 'DANG TRI THUC',
    });
    const renewRes = await processSePayWebhook({
      db,
      payload: {
        id: txOk2,
        transferType: 'in',
        transferAmount: 140000,
        description: `CT ${order2.record.paymentCode}`,
        gateway: 'MBBank',
        transactionDate: '2026-11-26 10:10:00',
        referenceCode: 'FT-OK-2',
      },
    });
    assert.equal(renewRes.httpStatus, 200);
    assert.equal(renewRes.body.approved, true);
    const renewedLicense = (await db.collection('licenses').doc(deviceId).get()).data();
    assert.equal(renewedLicense.plan, '90D');
    assert.equal(renewedLicense.expiresAt, licenseAfterFirst.expiresAt + 90 * 24 * 60 * 60 * 1000);

    // 7. Permanent-license guard: pending order created before PERM cannot overwrite or approve via SePay
    const pendingBeforePerm = await createOrReusePendingOrder({
      db,
      deviceId: permDeviceId,
      planId: '30D',
      plan: PLANS['30D'],
      accountNumber: '19034108972011',
      accountName: 'DANG TRI THUC',
    });
    const permOrder = await createOrReusePendingOrder({
      db,
      deviceId: permDeviceId,
      planId: 'PERM',
      plan: PLANS.PERM,
      accountNumber: '19034108972011',
      accountName: 'DANG TRI THUC',
    });
    await approvePendingOrder(db, permOrder.record.paymentCode, 'owner@test', 'dashboard');

    const permGuardRes = await processSePayWebhook({
      db,
      payload: {
        id: txPerm,
        transferType: 'in',
        transferAmount: 50000,
        content: pendingBeforePerm.record.paymentCode,
        gateway: 'MBBank',
      },
    });
    assert.equal(permGuardRes.httpStatus, 200);
    assert.equal(permGuardRes.body.ignored, true);
    assert.equal(permGuardRes.body.reason, 'permanent-license');
    const permLicense = (await db.collection('licenses').doc(permDeviceId).get()).data();
    assert.equal(permLicense.plan, 'PERM');
    assert.equal(permLicense.expiresAt, null);
    assert.equal((await db.collection('orders').doc(pendingBeforePerm.record.paymentCode).get()).get('status'), 'pending');
  } finally {
    if (originalSecret === undefined) delete process.env.SEPAY_WEBHOOK_SECRET;
    else process.env.SEPAY_WEBHOOK_SECRET = originalSecret;
    await cleanupSePayTest([deviceId, permDeviceId], [txDebit, txShort, txOk1, txOk2, txPerm]);
  }
});
