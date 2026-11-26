const crypto = require('node:crypto');
const assert = require('node:assert/strict');
const { after, test } = require('node:test');
const { Firestore } = require('@google-cloud/firestore');
const { createOrReusePendingOrder } = require('../pending_orders');
const { PLANS, approvePendingOrder } = require('../license_orders');
const {
  approveDeviceTransfer,
  createOrReuseDeviceTransferRequest,
  deviceTransferPointerId,
  handleTransferCallbackQuery,
  handleTransferTelegramMessage,
  parseChuyenMayCommand,
  rejectDeviceTransfer,
} = require('../device_transfer');

const db = new Firestore({
  projectId: process.env.GCLOUD_PROJECT || 'demo-nvpttt',
  databaseId: 'default',
});

after(() => db.terminate());

function randomDeviceId() {
  const hex = crypto.randomBytes(8).toString('hex').toUpperCase();
  return `SMS-${hex.slice(0, 8)}-${hex.slice(8)}`;
}

function createMockTelegram() {
  const sentMessages = [];
  const callbackAnswers = [];
  const editedMessages = [];
  return {
    sentMessages,
    callbackAnswers,
    editedMessages,
    client: {
      async sendMessage(chatId, text, extra = {}) {
        sentMessages.push({ chatId: String(chatId), text, extra });
        return { message_id: sentMessages.length };
      },
      async answerCallbackQuery(callbackQueryId, text = '', showAlert = false) {
        callbackAnswers.push({ callbackQueryId, text, showAlert });
        return true;
      },
      async editMessageText(chatId, messageId, text, extra = {}) {
        editedMessages.push({ chatId: String(chatId), messageId, text, extra });
        return true;
      },
    },
  };
}

async function seedPaidDeviceOrder({ deviceId, planId, telegramUserId, telegramChatId = telegramUserId }) {
  const created = await createOrReusePendingOrder({
    db,
    deviceId,
    planId,
    plan: PLANS[planId],
    accountNumber: '19034108972011',
    accountName: 'DANG TRI THUC',
  });
  const paymentCode = created.record.paymentCode;
  await db.collection('orders').doc(paymentCode).update({
    telegramUserId: String(telegramUserId),
    telegramChatId: String(telegramChatId),
  });
  const approved = await approvePendingOrder(db, paymentCode, 'owner@test', 'dashboard');
  assert.equal(approved.alreadyPaid, false);
  return { paymentCode, license: approved.license };
}

async function cleanupDevices(deviceIds, pointerKeys = [], requestIds = []) {
  const batch = db.batch();
  for (const deviceId of deviceIds) {
    batch.delete(db.collection('licenses').doc(deviceId));
    for (const collection of ['orders', 'pendingOrderPointers', 'transactions', 'auditLogs']) {
      const snap = await db.collection(collection).where('deviceId', '==', deviceId).get();
      snap.docs.forEach((doc) => batch.delete(doc.ref));
    }
    const reqsOld = await db.collection('deviceTransferRequests').where('oldDeviceId', '==', deviceId).get();
    reqsOld.docs.forEach((doc) => batch.delete(doc.ref));
    const reqsNew = await db.collection('deviceTransferRequests').where('newDeviceId', '==', deviceId).get();
    reqsNew.docs.forEach((doc) => batch.delete(doc.ref));
  }
  for (const key of pointerKeys) {
    batch.delete(db.collection('deviceTransferPointers').doc(key));
  }
  for (const requestId of requestIds) {
    batch.delete(db.collection('deviceTransferRequests').doc(requestId));
  }
  await batch.commit();
}

test('parseChuyenMayCommand parses valid and malformed commands', () => {
  assert.equal(parseChuyenMayCommand('/start'), null);
  assert.deepEqual(
    parseChuyenMayCommand('/chuyenmay sms-11112222-33334444  sms-55556666-77778888'),
    {
      partsCount: 2,
      oldDeviceId: 'SMS-11112222-33334444',
      newDeviceId: 'SMS-55556666-77778888',
    },
  );
  assert.deepEqual(parseChuyenMayCommand('/chuyenmay@NvptttBot SMS-11112222-33334444'), {
    partsCount: 1,
    oldDeviceId: 'SMS-11112222-33334444',
    newDeviceId: '',
  });
});

test('/chuyenmay validates format, rejects same ID, stranger ownership, inactive old license, and permanent new device', async () => {
  assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run this test with the Firestore emulator.');
  const oldDevice = randomDeviceId();
  const newDevice = randomDeviceId();
  const permDevice = randomDeviceId();
  const ownerId = '7001001';
  const strangerId = '7009999';
  const adminId = '9990001';
  const pointerKeys = [
    deviceTransferPointerId(oldDevice, newDevice, ownerId),
    deviceTransferPointerId(oldDevice, permDevice, ownerId),
  ];

  try {
    await seedPaidDeviceOrder({ deviceId: oldDevice, planId: '90D', telegramUserId: ownerId });
    await seedPaidDeviceOrder({ deviceId: permDevice, planId: 'PERM', telegramUserId: ownerId });

    // Invalid format & same ID
    const badFormat = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: 'BAD-ID',
      newDeviceId: newDevice,
      telegramUserId: ownerId,
    });
    assert.equal(badFormat.error?.code, 'invalid-device-id');

    const sameDevice = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: oldDevice,
      newDeviceId: oldDevice,
      telegramUserId: ownerId,
    });
    assert.equal(sameDevice.error?.code, 'same-device-id');

    // Stranger Telegram ID MUST be rejected without creating a transfer request or alerting admin
    const mockTg = createMockTelegram();
    const handled = await handleTransferTelegramMessage({
      db,
      message: {
        chat: { id: strangerId, type: 'private' },
        from: { id: strangerId, username: 'attacker' },
        text: `/chuyenmay ${oldDevice} ${newDevice}`,
      },
      adminUserId: adminId,
      isAdmin: false,
      telegram: mockTg.client,
    });
    assert.equal(handled, true);
    assert.equal(mockTg.sentMessages.length, 1);
    assert.equal(mockTg.sentMessages[0].chatId, strangerId);
    assert.match(mockTg.sentMessages[0].text, /Không tìm thấy đơn đã duyệt/);
    const reqsAfterStranger = await db.collection('deviceTransferRequests')
      .where('oldDeviceId', '==', oldDevice).get();
    assert.equal(reqsAfterStranger.size, 0);

    // Target device with active permanent license MUST be rejected
    const targetPerm = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: oldDevice,
      newDeviceId: permDevice,
      telegramUserId: ownerId,
    });
    assert.equal(targetPerm.error?.code, 'new-device-permanent');

    // Expired old license MUST be rejected
    const farFuture = Date.now() + 365 * 24 * 60 * 60 * 1000;
    const expiredCheck = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: oldDevice,
      newDeviceId: newDevice,
      telegramUserId: ownerId,
      now: farFuture,
    });
    assert.equal(expiredCheck.error?.code, 'old-license-inactive');
  } finally {
    await cleanupDevices([oldDevice, newDevice, permDevice], pointerKeys);
  }
});

test('/chuyenmay reuses pending requests, blocks non-admin callback, and atomically transfers timed license with idempotency', async () => {
  assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run this test with the Firestore emulator.');
  const oldDevice = randomDeviceId();
  const newDevice = randomDeviceId();
  const ownerId = '7002001';
  const strangerId = '7002999';
  const adminId = '9990002';
  const pointerKeys = [deviceTransferPointerId(oldDevice, newDevice, ownerId)];

  try {
    const { paymentCode, license: initialLicense } = await seedPaidDeviceOrder({
      deviceId: oldDevice,
      planId: '90D',
      telegramUserId: ownerId,
    });

    const mockTg = createMockTelegram();
    const customerMessage = {
      chat: { id: ownerId, type: 'private' },
      from: { id: ownerId, username: 'khachhang1' },
      text: `/chuyenmay ${oldDevice} ${newDevice}`,
    };

    // First /chuyenmay creates request & notifies customer + admin with inline buttons
    await handleTransferTelegramMessage({
      db,
      message: customerMessage,
      adminUserId: adminId,
      isAdmin: false,
      telegram: mockTg.client,
    });
    assert.equal(mockTg.sentMessages.length, 2);
    assert.equal(mockTg.sentMessages[0].chatId, ownerId);
    assert.equal(mockTg.sentMessages[1].chatId, adminId);

    const buttons = mockTg.sentMessages[1].extra?.reply_markup?.inline_keyboard?.[0] || [];
    assert.equal(buttons.length, 2);
    assert.equal(buttons[0].text, '🔄 Duyệt chuyển máy');
    assert.equal(buttons[1].text, '❌ Từ chối');
    const approveCallbackData = buttons[0].callback_data;
    const match = approveCallbackData.match(/^approve_transfer:(TR[A-F0-9]{12})$/);
    assert.ok(match, `Unexpected callback_data: ${approveCallbackData}`);
    const requestId = match[1];

    // Duplicate /chuyenmay reuses the same pending request and does NOT spam admin again
    await handleTransferTelegramMessage({
      db,
      message: customerMessage,
      adminUserId: adminId,
      isAdmin: false,
      telegram: mockTg.client,
    });
    assert.equal(mockTg.sentMessages.length, 3);
    assert.equal(mockTg.sentMessages[2].chatId, ownerId);
    assert.match(mockTg.sentMessages[2].text, new RegExp(requestId));
    const pendingReqs = await db.collection('deviceTransferRequests')
      .where('oldDeviceId', '==', oldDevice).get();
    assert.equal(pendingReqs.size, 1);

    // Non-admin callback query MUST be rejected with ZERO DB mutation
    const nonAdminRes = await handleTransferCallbackQuery({
      db,
      callbackQuery: {
        id: 'cb-stranger-1',
        from: { id: strangerId },
        data: approveCallbackData,
        message: { chat: { id: strangerId }, message_id: 99, text: 'forged' },
      },
      adminUserId: adminId,
      telegram: mockTg.client,
    });
    assert.equal(nonAdminRes.authorized, false);
    assert.equal(mockTg.callbackAnswers.length, 1);
    assert.equal(mockTg.callbackAnswers[0].showAlert, true);
    assert.equal((await db.collection('deviceTransferRequests').doc(requestId).get()).get('status'), 'pending');
    assert.equal((await db.collection('licenses').doc(oldDevice).get()).get('status'), 'active');
    assert.equal((await db.collection('licenses').doc(newDevice).get()).exists, false);

    // Admin callback approves atomically
    const adminRes = await handleTransferCallbackQuery({
      db,
      callbackQuery: {
        id: 'cb-admin-1',
        from: { id: adminId },
        data: approveCallbackData,
        message: { chat: { id: adminId }, message_id: 2, text: mockTg.sentMessages[1].text },
      },
      adminUserId: adminId,
      telegram: mockTg.client,
    });
    assert.equal(adminRes.authorized, true);
    assert.equal(adminRes.result.status, 'approved');
    assert.equal(adminRes.result.alreadyResolved, false);

    // Verify atomic Firestore state
    const oldLicenseDoc = (await db.collection('licenses').doc(oldDevice).get()).data();
    assert.equal(oldLicenseDoc.status, 'revoked');
    assert.equal(oldLicenseDoc.revokedReason, `transferred_to:${newDevice}`);
    assert.equal(oldLicenseDoc.transferredTo, newDevice);
    assert.ok(oldLicenseDoc.revokedAt);

    const newLicenseDoc = (await db.collection('licenses').doc(newDevice).get()).data();
    assert.equal(newLicenseDoc.status, 'active');
    assert.equal(newLicenseDoc.plan, '90D');
    assert.equal(newLicenseDoc.planId, '90D');
    assert.equal(newLicenseDoc.expiresAt, initialLicense.expiresAt);
    assert.equal(newLicenseDoc.isPermanent, false);
    assert.equal(newLicenseDoc.sourceOrderId, paymentCode);
    assert.equal(newLicenseDoc.transferredFrom, oldDevice);

    const reqDoc = (await db.collection('deviceTransferRequests').doc(requestId).get()).data();
    assert.equal(reqDoc.status, 'approved');
    assert.equal(reqDoc.approvedBy, `telegram:${adminId}`);

    const auditDocs = await db.collection('auditLogs')
      .where('deviceId', '==', newDevice)
      .get();
    const transferAudits = auditDocs.docs.filter((d) => d.get('action') === 'approve-device-transfer');
    assert.equal(transferAudits.length, 1);
    assert.equal(transferAudits[0].get('oldDeviceId'), oldDevice);
    assert.equal(transferAudits[0].get('newDeviceId'), newDevice);
    assert.equal(transferAudits[0].get('requestId'), requestId);

    // Admin message buttons cleared & customer notified
    assert.equal(mockTg.editedMessages.length, 1);
    assert.deepEqual(mockTg.editedMessages[0].extra?.reply_markup?.inline_keyboard, []);
    assert.equal(mockTg.sentMessages.length, 4);
    assert.equal(mockTg.sentMessages[3].chatId, ownerId);
    assert.match(mockTg.sentMessages[3].text, new RegExp(newDevice));

    // Idempotent double-approve: no double-apply, no second audit log, no second customer message
    const secondApprove = await handleTransferCallbackQuery({
      db,
      callbackQuery: {
        id: 'cb-admin-2',
        from: { id: adminId },
        data: approveCallbackData,
        message: { chat: { id: adminId }, message_id: 2, text: mockTg.sentMessages[1].text },
      },
      adminUserId: adminId,
      telegram: mockTg.client,
    });
    assert.equal(secondApprove.result.alreadyResolved, true);
    assert.equal(secondApprove.result.resolution, 'approved');
    assert.equal(mockTg.sentMessages.length, 4);
    const auditsAfterRetry = (await db.collection('auditLogs').where('deviceId', '==', newDevice).get())
      .docs.filter((d) => d.get('action') === 'approve-device-transfer');
    assert.equal(auditsAfterRetry.length, 1);
  } finally {
    await cleanupDevices([oldDevice, newDevice], pointerKeys);
  }
});

test('permanent transfer, rejection, and admin fallback commands (/chuyenmay_cho, /duyetchuyen, /tuchoichuyen) work atomically', async () => {
  assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run this test with the Firestore emulator.');
  const deviceA = randomDeviceId();
  const deviceB = randomDeviceId();
  const deviceC = randomDeviceId();
  const ownerId = '7003001';
  const adminId = '9990003';
  const pointerKeys = [
    deviceTransferPointerId(deviceA, deviceB, ownerId),
    deviceTransferPointerId(deviceB, deviceC, ownerId),
  ];

  try {
    const { paymentCode } = await seedPaidDeviceOrder({
      deviceId: deviceA,
      planId: 'PERM',
      telegramUserId: ownerId,
    });

    // Create pending request A -> B, then reject via /tuchoichuyen
    const created1 = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: deviceA,
      newDeviceId: deviceB,
      telegramUserId: ownerId,
      telegramUsername: 'perm_user',
    });
    assert.equal(created1.reused, false);
    assert.equal(created1.request.isPermanent, true);
    assert.equal(created1.request.expiresAt, null);

    const mockTg = createMockTelegram();
    await handleTransferTelegramMessage({
      db,
      message: { chat: { id: adminId, type: 'private' }, from: { id: adminId }, text: '/chuyenmay_cho' },
      adminUserId: adminId,
      isAdmin: true,
      telegram: mockTg.client,
    });
    assert.match(mockTg.sentMessages[0].text, new RegExp(created1.requestId));

    await handleTransferTelegramMessage({
      db,
      message: {
        chat: { id: adminId, type: 'private' },
        from: { id: adminId },
        text: `/tuchoichuyen ${created1.requestId}`,
      },
      adminUserId: adminId,
      isAdmin: true,
      telegram: mockTg.client,
    });

    // Rejected: old device remains active PERM, new device does not exist
    assert.equal((await db.collection('deviceTransferRequests').doc(created1.requestId).get()).get('status'), 'rejected');
    assert.equal((await db.collection('licenses').doc(deviceA).get()).get('status'), 'active');
    assert.equal((await db.collection('licenses').doc(deviceB).get()).exists, false);

    // Approving an already-rejected request is idempotent and refuses mutation
    const approveRejected = await approveDeviceTransfer(db, created1.requestId, `telegram:${adminId}`);
    assert.equal(approveRejected.alreadyResolved, true);
    assert.equal(approveRejected.resolution, 'rejected');
    assert.equal((await db.collection('licenses').doc(deviceB).get()).exists, false);

    // Owner submits a fresh transfer A -> B (pointer refreshes because prior request is rejected)
    const created2 = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: deviceA,
      newDeviceId: deviceB,
      telegramUserId: ownerId,
    });
    assert.equal(created2.reused, false);
    assert.notEqual(created2.requestId, created1.requestId);

    // Admin approves A -> B via /duyetchuyen
    await handleTransferTelegramMessage({
      db,
      message: {
        chat: { id: adminId, type: 'private' },
        from: { id: adminId },
        text: `/duyetchuyen ${created2.requestId}`,
      },
      adminUserId: adminId,
      isAdmin: true,
      telegram: mockTg.client,
    });

    const bLicense = (await db.collection('licenses').doc(deviceB).get()).data();
    assert.equal(bLicense.status, 'active');
    assert.equal(bLicense.plan, 'PERM');
    assert.equal(bLicense.planId, 'PERM');
    assert.equal(bLicense.isPermanent, true);
    assert.equal(bLicense.expiresAt, null);
    assert.equal(bLicense.sourceOrderId, paymentCode);
    assert.equal(bLicense.transferredFrom, deviceA);

    // Rejecting an already-approved request is idempotent
    const rejectApproved = await rejectDeviceTransfer(db, created2.requestId, `telegram:${adminId}`);
    assert.equal(rejectApproved.alreadyResolved, true);
    assert.equal(rejectApproved.resolution, 'approved');

    // Chained transfer B -> C succeeds for the same original owner via sourceOrderId lineage
    const chained = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: deviceB,
      newDeviceId: deviceC,
      telegramUserId: ownerId,
    });
    assert.equal(chained.error, undefined);
    const [r1, r2] = await Promise.all([
      approveDeviceTransfer(db, chained.requestId, `telegram:${adminId}`),
      approveDeviceTransfer(db, chained.requestId, `telegram:${adminId}`),
    ]);
    assert.deepEqual([r1.alreadyResolved, r2.alreadyResolved].sort(), [false, true]);
    assert.equal((await db.collection('licenses').doc(deviceB).get()).get('status'), 'revoked');
    assert.equal((await db.collection('licenses').doc(deviceC).get()).get('plan'), 'PERM');
  } finally {
    await cleanupDevices([deviceA, deviceB, deviceC], pointerKeys);
  }
});
