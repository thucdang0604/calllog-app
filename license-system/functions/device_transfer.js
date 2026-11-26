const crypto = require('node:crypto');
const { FieldValue } = require('@google-cloud/firestore');
const {
  hasActivePermanentLicense,
  isValidPaymentCode,
  timestampMillis,
} = require('./pending_orders');
const { planDetails } = require('./license_orders');

function normalizeDeviceId(value) {
  return typeof value === 'string' ? value.trim().toUpperCase() : '';
}

function isValidDeviceId(value) {
  return /^SMS-(?:[A-F0-9]{4}-[A-F0-9]{4}|[A-F0-9]{8}-[A-F0-9]{8})$/.test(value);
}

function isValidTransferRequestId(value) {
  return typeof value === 'string' && /^[A-Za-z0-9_-]{4,40}$/.test(value);
}

function isLicenseActive(license, now = Date.now()) {
  if (!license || license.status !== 'active') return false;
  const expiresAt = timestampMillis(license.expiresAt);
  return expiresAt == null || expiresAt > now;
}

function deviceTransferPointerId(oldDeviceId, newDeviceId, telegramUserId) {
  return crypto
    .createHash('sha256')
    .update(`${oldDeviceId}:${newDeviceId}:${telegramUserId}`)
    .digest('hex');
}

function parseChuyenMayCommand(text) {
  const trimmed = String(text || '').trim();
  const match = trimmed.match(/^\/chuyenmay(?:@\w+)?(?:\s+([\s\S]*))?$/i);
  if (!match) return null;
  const parts = String(match[1] || '').trim().split(/\s+/).filter(Boolean);
  return {
    partsCount: parts.length,
    oldDeviceId: normalizeDeviceId(parts[0] || ''),
    newDeviceId: normalizeDeviceId(parts[1] || ''),
  };
}

function formatPlanLabel(planId) {
  const plan = planDetails(planId);
  return plan ? `${plan.title} (${planId})` : String(planId || 'Không rõ');
}

function formatExpiryLabel(expiresAt, isPermanent = false, now = Date.now()) {
  const millis = timestampMillis(expiresAt);
  if (isPermanent || millis == null) return 'Vĩnh viễn';
  const remainingDays = Math.max(0, Math.ceil((millis - now) / (24 * 60 * 60 * 1000)));
  const dateText = new Date(millis).toISOString().slice(0, 10);
  return `đến ${dateText} (còn ~${remainingDays} ngày)`;
}

function formatAdminTransferCard(request, now = Date.now()) {
  const customerLabel = request.telegramUsername
    ? `@${request.telegramUsername} (${request.telegramUserId})`
    : `ID ${request.telegramUserId}`;
  const expiryText = formatExpiryLabel(request.expiresAt, request.isPermanent, now);
  const text = [
    `🔄 Yêu cầu chuyển máy #${request.requestId}`,
    `Máy cũ: ${request.oldDeviceId}`,
    `Máy mới: ${request.newDeviceId}`,
    `Gói: ${formatPlanLabel(request.planId)} · ${expiryText}`,
    `Đơn gốc: ${request.sourceOrderId || '—'}`,
    `Khách: ${customerLabel}`,
  ].join('\n');

  return {
    text,
    reply_markup: {
      inline_keyboard: [
        [
          { text: '🔄 Duyệt chuyển máy', callback_data: `approve_transfer:${request.requestId}` },
          { text: '❌ Từ chối', callback_data: `reject_transfer:${request.requestId}` },
        ],
      ],
    },
  };
}

async function findOwnedApprovedOrder(db, oldDeviceId, telegramUserId) {
  const normalizedUserId = String(telegramUserId || '').trim();
  if (!normalizedUserId) return null;

  const ordersSnap = await db.collection('orders')
    .where('deviceId', '==', oldDeviceId)
    .get();

  const matchingOrders = ordersSnap.docs
    .map((doc) => ({ id: doc.id, ...doc.data() }))
    .filter((order) => order.status === 'paid' && String(order.telegramUserId || '').trim() === normalizedUserId);

  if (matchingOrders.length > 0) {
    matchingOrders.sort((a, b) => {
      const timeA = timestampMillis(a.paidAt) || timestampMillis(a.approvedAt) || timestampMillis(a.createdAt) || 0;
      const timeB = timestampMillis(b.paidAt) || timestampMillis(b.approvedAt) || timestampMillis(b.createdAt) || 0;
      return timeB - timeA;
    });
    return matchingOrders[0];
  }

  // Fallback for chained transfers (A -> B -> C): verify original approved order linked via sourceOrderId.
  const licenseSnap = await db.collection('licenses').doc(oldDeviceId).get();
  if (licenseSnap.exists) {
    const license = licenseSnap.data();
    const sourceOrderId = String(license.sourceOrderId || '').trim().toUpperCase();
    if (license.transferredFrom && isValidPaymentCode(sourceOrderId)) {
      const sourceOrderSnap = await db.collection('orders').doc(sourceOrderId).get();
      if (sourceOrderSnap.exists) {
        const sourceOrder = sourceOrderSnap.data();
        if (sourceOrder.status === 'paid' && String(sourceOrder.telegramUserId || '').trim() === normalizedUserId) {
          return { id: sourceOrderSnap.id, ...sourceOrder };
        }
      }
    }
  }

  return null;
}

async function findExistingPendingTransferId(db, oldDeviceId, newDeviceId, telegramUserId) {
  const snapshot = await db.collection('deviceTransferRequests')
    .where('oldDeviceId', '==', oldDeviceId)
    .get();
  for (const doc of snapshot.docs) {
    const data = doc.data();
    if (
      data.status === 'pending' &&
      data.newDeviceId === newDeviceId &&
      String(data.telegramUserId || '') === telegramUserId
    ) {
      return doc.id;
    }
  }
  return '';
}

async function createOrReuseDeviceTransferRequest({
  db,
  oldDeviceId,
  newDeviceId,
  telegramUserId,
  telegramChatId = '',
  telegramUsername = '',
  now = Date.now(),
}) {
  const normalizedOld = normalizeDeviceId(oldDeviceId);
  const normalizedNew = normalizeDeviceId(newDeviceId);
  const normalizedUserId = String(telegramUserId || '').trim();
  const normalizedChatId = String(telegramChatId || normalizedUserId).trim();
  const normalizedUsername = String(telegramUsername || '').trim().replace(/^@/, '');

  if (!isValidDeviceId(normalizedOld) || !isValidDeviceId(normalizedNew)) {
    return {
      error: {
        code: 'invalid-device-id',
        status: 400,
        message: 'Mã thiết bị không hợp lệ. Cả mã máy cũ và mã máy mới phải đúng định dạng SMS-XXXXXXXX-XXXXXXXX.',
      },
    };
  }
  if (normalizedOld === normalizedNew) {
    return {
      error: {
        code: 'same-device-id',
        status: 400,
        message: 'Mã máy cũ và mã máy mới không được trùng nhau.',
      },
    };
  }
  if (!normalizedUserId) {
    return {
      error: {
        code: 'missing-telegram-user',
        status: 400,
        message: 'Không xác định được tài khoản Telegram gửi yêu cầu.',
      },
    };
  }

  const ownedOrder = await findOwnedApprovedOrder(db, normalizedOld, normalizedUserId);
  if (!ownedOrder) {
    return {
      error: {
        code: 'not-owner',
        status: 403,
        message: `Không tìm thấy đơn đã duyệt thuộc tài khoản Telegram của bạn cho thiết bị ${normalizedOld}. Vui lòng dùng đúng tài khoản Telegram đã liên kết đơn hoặc liên hệ quản lý.`,
      },
    };
  }

  const fallbackPendingId = await findExistingPendingTransferId(
    db,
    normalizedOld,
    normalizedNew,
    normalizedUserId,
  );

  const pointerRef = db.collection('deviceTransferPointers').doc(
    deviceTransferPointerId(normalizedOld, normalizedNew, normalizedUserId),
  );
  const oldLicenseRef = db.collection('licenses').doc(normalizedOld);
  const newLicenseRef = db.collection('licenses').doc(normalizedNew);

  return db.runTransaction(async (transaction) => {
    const reads = [
      transaction.get(pointerRef),
      transaction.get(oldLicenseRef),
      transaction.get(newLicenseRef),
    ];
    if (fallbackPendingId && isValidTransferRequestId(fallbackPendingId)) {
      reads.push(transaction.get(db.collection('deviceTransferRequests').doc(fallbackPendingId)));
    }
    const [pointerSnap, oldLicenseSnap, newLicenseSnap, fallbackSnap] = await Promise.all(reads);

    const oldLicense = oldLicenseSnap.exists ? oldLicenseSnap.data() : null;
    if (!isLicenseActive(oldLicense, now)) {
      return {
        error: {
          code: 'old-license-inactive',
          status: 409,
          message: `Thiết bị cũ ${normalizedOld} hiện không có bản quyền đang hoạt động (chưa kích hoạt, đã hết hạn hoặc đã thu hồi).`,
        },
      };
    }

    const newLicense = newLicenseSnap.exists ? newLicenseSnap.data() : null;
    if (hasActivePermanentLicense(newLicense, now)) {
      return {
        error: {
          code: 'new-device-permanent',
          status: 409,
          message: `Thiết bị mới ${normalizedNew} đã có bản quyền vĩnh viễn đang hoạt động; không cần chuyển máy.`,
        },
      };
    }

    const matchesRequest = (snap) => {
      if (!snap || !snap.exists) return false;
      const data = snap.data();
      return (
        data.status === 'pending' &&
        data.oldDeviceId === normalizedOld &&
        data.newDeviceId === normalizedNew &&
        String(data.telegramUserId || '') === normalizedUserId
      );
    };

    const pointerRequestId = pointerSnap.exists ? String(pointerSnap.get('requestId') || '') : '';
    if (isValidTransferRequestId(pointerRequestId)) {
      const pointedSnap = pointerRequestId === fallbackPendingId
        ? fallbackSnap
        : await transaction.get(db.collection('deviceTransferRequests').doc(pointerRequestId));
      if (matchesRequest(pointedSnap)) {
        return {
          reused: true,
          requestId: pointedSnap.id,
          request: { requestId: pointedSnap.id, ...pointedSnap.data() },
        };
      }
    }

    if (matchesRequest(fallbackSnap)) {
      transaction.set(pointerRef, {
        requestId: fallbackSnap.id,
        oldDeviceId: normalizedOld,
        newDeviceId: normalizedNew,
        telegramUserId: normalizedUserId,
        updatedAt: FieldValue.serverTimestamp(),
      });
      return {
        reused: true,
        requestId: fallbackSnap.id,
        request: { requestId: fallbackSnap.id, ...fallbackSnap.data() },
      };
    }

    const requestId = `TR${crypto.randomBytes(6).toString('hex').toUpperCase()}`;
    const planId = String(oldLicense.plan || ownedOrder.plan || '').trim().toUpperCase();
    const rawExpiresAt = planId === 'PERM' ? null : timestampMillis(oldLicense.expiresAt);
    const isPermanent = planId === 'PERM' || rawExpiresAt == null;
    const record = {
      requestId,
      oldDeviceId: normalizedOld,
      newDeviceId: normalizedNew,
      telegramUserId: normalizedUserId,
      telegramChatId: normalizedChatId,
      telegramUsername: normalizedUsername,
      planId,
      expiresAt: isPermanent ? null : rawExpiresAt,
      isPermanent,
      sourceOrderId: ownedOrder.id,
      status: 'pending',
      createdAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    };

    transaction.create(db.collection('deviceTransferRequests').doc(requestId), record);
    transaction.set(pointerRef, {
      requestId,
      oldDeviceId: normalizedOld,
      newDeviceId: normalizedNew,
      telegramUserId: normalizedUserId,
      updatedAt: FieldValue.serverTimestamp(),
    });

    return {
      reused: false,
      requestId,
      request: record,
    };
  });
}

async function listPendingDeviceTransfers(db, limit = 20) {
  const snapshot = await db.collection('deviceTransferRequests')
    .where('status', '==', 'pending')
    .limit(50)
    .get();

  const items = snapshot.docs.map((doc) => ({ requestId: doc.id, ...doc.data() }));
  items.sort((a, b) => (timestampMillis(b.createdAt) || 0) - (timestampMillis(a.createdAt) || 0));
  return items.slice(0, limit);
}

async function approveDeviceTransfer(
  db,
  requestId,
  approvedBy,
  approvalMethod = 'telegram',
  now = Date.now(),
) {
  const normalizedRequestId = String(requestId || '').trim();
  if (!isValidTransferRequestId(normalizedRequestId)) {
    return {
      status: 'invalid-request-id',
      error: { status: 400, message: 'Mã yêu cầu chuyển máy không hợp lệ.' },
    };
  }

  const requestRef = db.collection('deviceTransferRequests').doc(normalizedRequestId);
  const auditRef = db.collection('auditLogs').doc();

  return db.runTransaction(async (transaction) => {
    const requestSnap = await transaction.get(requestRef);
    if (!requestSnap.exists) {
      return {
        status: 'not-found',
        error: { status: 404, message: `Không tìm thấy yêu cầu chuyển máy ${normalizedRequestId}.` },
      };
    }

    const reqData = requestSnap.data();
    const telegramUserId = String(reqData.telegramUserId || '');
    const telegramChatId = String(reqData.telegramChatId || telegramUserId);

    if (reqData.status === 'approved') {
      return {
        status: 'already-approved',
        alreadyResolved: true,
        resolution: 'approved',
        requestId: normalizedRequestId,
        oldDeviceId: reqData.oldDeviceId,
        newDeviceId: reqData.newDeviceId,
        planId: reqData.planId,
        expiresAt: timestampMillis(reqData.expiresAt),
        isPermanent: Boolean(reqData.isPermanent || reqData.planId === 'PERM' || reqData.expiresAt == null),
        telegramUserId,
        telegramChatId,
      };
    }
    if (reqData.status === 'rejected') {
      return {
        status: 'already-rejected',
        alreadyResolved: true,
        resolution: 'rejected',
        requestId: normalizedRequestId,
        oldDeviceId: reqData.oldDeviceId,
        newDeviceId: reqData.newDeviceId,
        planId: reqData.planId,
        telegramUserId,
        telegramChatId,
      };
    }
    if (reqData.status !== 'pending') {
      return {
        status: 'invalid-state',
        error: { status: 409, message: 'Yêu cầu chuyển máy không còn ở trạng thái chờ duyệt.' },
      };
    }

    const oldLicenseRef = db.collection('licenses').doc(reqData.oldDeviceId);
    const newLicenseRef = db.collection('licenses').doc(reqData.newDeviceId);
    const [oldLicenseSnap, newLicenseSnap] = await Promise.all([
      transaction.get(oldLicenseRef),
      transaction.get(newLicenseRef),
    ]);

    const oldLicense = oldLicenseSnap.exists ? oldLicenseSnap.data() : null;
    if (!isLicenseActive(oldLicense, now)) {
      return {
        status: 'old-license-inactive',
        error: {
          status: 409,
          message: `Bản quyền của máy cũ ${reqData.oldDeviceId} không còn hoạt động (đã hết hạn hoặc bị thu hồi).`,
        },
      };
    }

    const newLicense = newLicenseSnap.exists ? newLicenseSnap.data() : null;
    if (hasActivePermanentLicense(newLicense, now)) {
      return {
        status: 'new-device-permanent',
        error: {
          status: 409,
          message: `Máy mới ${reqData.newDeviceId} đã có bản quyền vĩnh viễn đang hoạt động.`,
        },
      };
    }

    const inheritedPlan = String(oldLicense.plan || reqData.planId || '').trim().toUpperCase();
    const inheritedExpiresAt = inheritedPlan === 'PERM' ? null : timestampMillis(oldLicense.expiresAt);
    const isPermanent = inheritedPlan === 'PERM' || inheritedExpiresAt == null;
    const sourceOrderId = reqData.sourceOrderId || oldLicense.sourceOrderId || null;

    const revokedOldRecord = {
      ...oldLicense,
      deviceId: reqData.oldDeviceId,
      status: 'revoked',
      revokedAt: FieldValue.serverTimestamp(),
      revokedReason: `transferred_to:${reqData.newDeviceId}`,
      transferredTo: reqData.newDeviceId,
      transferRequestId: normalizedRequestId,
      updatedAt: FieldValue.serverTimestamp(),
    };

    const newLicenseRecord = {
      deviceId: reqData.newDeviceId,
      plan: inheritedPlan,
      planId: inheritedPlan,
      status: 'active',
      isPermanent,
      startedAt: timestampMillis(oldLicense.startedAt) || now,
      expiresAt: isPermanent ? null : inheritedExpiresAt,
      source: 'device-transfer',
      sourceOrderId,
      lastTransactionId: oldLicense.lastTransactionId || null,
      transferredFrom: reqData.oldDeviceId,
      transferRequestId: normalizedRequestId,
      transferredAt: FieldValue.serverTimestamp(),
      createdAt: newLicense?.createdAt || FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    };

    transaction.set(oldLicenseRef, revokedOldRecord);
    transaction.set(newLicenseRef, newLicenseRecord);
    transaction.update(requestRef, {
      status: 'approved',
      planId: inheritedPlan,
      expiresAt: isPermanent ? null : inheritedExpiresAt,
      isPermanent,
      approvedBy,
      approvalMethod,
      approvedAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    });
    transaction.create(auditRef, {
      adminEmail: approvedBy,
      action: 'approve-device-transfer',
      approvalMethod,
      requestId: normalizedRequestId,
      deviceId: reqData.newDeviceId,
      oldDeviceId: reqData.oldDeviceId,
      newDeviceId: reqData.newDeviceId,
      plan: inheritedPlan,
      planId: inheritedPlan,
      expiresAt: isPermanent ? null : inheritedExpiresAt,
      isPermanent,
      sourceOrderId,
      telegramUserId,
      createdAt: FieldValue.serverTimestamp(),
    });

    return {
      status: 'approved',
      alreadyResolved: false,
      requestId: normalizedRequestId,
      oldDeviceId: reqData.oldDeviceId,
      newDeviceId: reqData.newDeviceId,
      planId: inheritedPlan,
      expiresAt: isPermanent ? null : inheritedExpiresAt,
      isPermanent,
      sourceOrderId,
      telegramUserId,
      telegramChatId,
    };
  });
}

async function rejectDeviceTransfer(
  db,
  requestId,
  rejectedBy,
  approvalMethod = 'telegram',
  reason = '',
) {
  const normalizedRequestId = String(requestId || '').trim();
  if (!isValidTransferRequestId(normalizedRequestId)) {
    return {
      status: 'invalid-request-id',
      error: { status: 400, message: 'Mã yêu cầu chuyển máy không hợp lệ.' },
    };
  }

  const requestRef = db.collection('deviceTransferRequests').doc(normalizedRequestId);
  const auditRef = db.collection('auditLogs').doc();

  return db.runTransaction(async (transaction) => {
    const requestSnap = await transaction.get(requestRef);
    if (!requestSnap.exists) {
      return {
        status: 'not-found',
        error: { status: 404, message: `Không tìm thấy yêu cầu chuyển máy ${normalizedRequestId}.` },
      };
    }

    const reqData = requestSnap.data();
    const telegramUserId = String(reqData.telegramUserId || '');
    const telegramChatId = String(reqData.telegramChatId || telegramUserId);

    if (reqData.status === 'rejected') {
      return {
        status: 'already-rejected',
        alreadyResolved: true,
        resolution: 'rejected',
        requestId: normalizedRequestId,
        oldDeviceId: reqData.oldDeviceId,
        newDeviceId: reqData.newDeviceId,
        planId: reqData.planId,
        telegramUserId,
        telegramChatId,
      };
    }
    if (reqData.status === 'approved') {
      return {
        status: 'already-approved',
        alreadyResolved: true,
        resolution: 'approved',
        requestId: normalizedRequestId,
        oldDeviceId: reqData.oldDeviceId,
        newDeviceId: reqData.newDeviceId,
        planId: reqData.planId,
        telegramUserId,
        telegramChatId,
      };
    }
    if (reqData.status !== 'pending') {
      return {
        status: 'invalid-state',
        error: { status: 409, message: 'Yêu cầu chuyển máy không còn ở trạng thái chờ duyệt.' },
      };
    }

    transaction.update(requestRef, {
      status: 'rejected',
      rejectedBy,
      rejectionMethod: approvalMethod,
      rejectedReason: reason || null,
      rejectedAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    });
    transaction.create(auditRef, {
      adminEmail: rejectedBy,
      action: 'reject-device-transfer',
      approvalMethod,
      requestId: normalizedRequestId,
      deviceId: reqData.oldDeviceId,
      oldDeviceId: reqData.oldDeviceId,
      newDeviceId: reqData.newDeviceId,
      plan: reqData.planId || null,
      planId: reqData.planId || null,
      sourceOrderId: reqData.sourceOrderId || null,
      telegramUserId,
      reason: reason || null,
      createdAt: FieldValue.serverTimestamp(),
    });

    return {
      status: 'rejected',
      alreadyResolved: false,
      requestId: normalizedRequestId,
      oldDeviceId: reqData.oldDeviceId,
      newDeviceId: reqData.newDeviceId,
      planId: reqData.planId,
      telegramUserId,
      telegramChatId,
    };
  });
}

function buildCustomerApprovalMessage(result, now = Date.now()) {
  const expiryText = formatExpiryLabel(result.expiresAt, result.isPermanent, now);
  return [
    `✅ Yêu cầu chuyển máy ${result.requestId} đã được duyệt.`,
    `Máy cũ ${result.oldDeviceId} đã được thu hồi bản quyền.`,
    `Máy mới ${result.newDeviceId} đã nhận gói ${formatPlanLabel(result.planId)} (${expiryText}).`,
    'Hãy mở lại app trên máy mới > Bản quyền SMS để tự đồng bộ bản quyền.',
  ].join('\n');
}

function buildCustomerRejectionMessage(result) {
  return [
    `❌ Yêu cầu chuyển máy ${result.requestId} (${result.oldDeviceId} → ${result.newDeviceId}) đã bị từ chối.`,
    'Bản quyền trên máy cũ vẫn giữ nguyên. Vui lòng liên hệ quản lý nếu cần hỗ trợ.',
  ].join('\n');
}

async function handleTransferTelegramMessage({
  db,
  message,
  adminUserId,
  isAdmin,
  telegram,
  now = Date.now(),
}) {
  const chatId = String(message?.chat?.id || '');
  const userId = String(message?.from?.id || '');
  const username = String(message?.from?.username || '');
  const text = String(message?.text || '').trim();
  if (!text) return false;

  const chuyenMay = parseChuyenMayCommand(text);
  if (chuyenMay) {
    if (chuyenMay.partsCount !== 2) {
      await telegram.sendMessage(
        chatId,
        'Cú pháp: /chuyenmay <MÃ_MÁY_CŨ> <MÃ_MÁY_MỚI>\nVí dụ: /chuyenmay SMS-11112222-33334444 SMS-55556666-77778888',
      );
      return true;
    }

    const result = await createOrReuseDeviceTransferRequest({
      db,
      oldDeviceId: chuyenMay.oldDeviceId,
      newDeviceId: chuyenMay.newDeviceId,
      telegramUserId: userId,
      telegramChatId: chatId,
      telegramUsername: username,
      now,
    });

    if (result.error) {
      await telegram.sendMessage(chatId, result.error.message);
      return true;
    }

    const expiryText = formatExpiryLabel(result.request.expiresAt, result.request.isPermanent, now);
    if (result.reused) {
      await telegram.sendMessage(
        chatId,
        `Yêu cầu chuyển máy ${result.requestId} (${result.request.oldDeviceId} → ${result.request.newDeviceId}) đã được ghi nhận trước đó và đang chờ quản lý duyệt.`,
      );
      return true;
    }

    await telegram.sendMessage(
      chatId,
      [
        `Đã gửi yêu cầu chuyển máy #${result.requestId}.`,
        `Máy cũ: ${result.request.oldDeviceId}`,
        `Máy mới: ${result.request.newDeviceId}`,
        `Gói: ${formatPlanLabel(result.request.planId)} · ${expiryText}`,
        'Quản lý sẽ kiểm tra và duyệt yêu cầu; bạn sẽ nhận thông báo tại đây ngay khi hoàn tất.',
      ].join('\n'),
    );

    const trimmedAdminId = String(adminUserId || '').trim();
    if (trimmedAdminId && trimmedAdminId !== '0') {
      try {
        const card = formatAdminTransferCard(result.request, now);
        await telegram.sendMessage(trimmedAdminId, card.text, { reply_markup: card.reply_markup });
      } catch (error) {
        console.error('Could not notify admin of device transfer request', error);
      }
    }
    return true;
  }

  const command = text.match(/^\/(\w+)(?:@\w+)?(?:\s+([A-Za-z0-9_-]+))?/i);
  const commandName = command?.[1]?.toLowerCase() || '';
  const commandArg = String(command?.[2] || '').trim().toUpperCase();

  if (isAdmin && commandName === 'chuyenmay_cho') {
    const pending = await listPendingDeviceTransfers(db);
    if (!pending.length) {
      await telegram.sendMessage(chatId, 'Hiện không có yêu cầu chuyển máy nào đang chờ.');
      return true;
    }
    const rows = pending.map((item) => {
      const expiryText = formatExpiryLabel(item.expiresAt, item.isPermanent, now);
      const who = item.telegramUsername ? `@${item.telegramUsername}` : `ID ${item.telegramUserId}`;
      return `🔄 ${item.requestId}\n${item.oldDeviceId} → ${item.newDeviceId}\n${formatPlanLabel(item.planId)} · ${expiryText} · ${who}`;
    });
    await telegram.sendMessage(
      chatId,
      `Yêu cầu chuyển máy đang chờ (${pending.length}):\n\n${rows.join('\n\n')}\n\nDùng /duyetchuyen MÃ_YC hoặc /tuchoichuyen MÃ_YC.`,
    );
    return true;
  }

  if (isAdmin && commandName === 'duyetchuyen') {
    if (!isValidTransferRequestId(commandArg)) {
      await telegram.sendMessage(chatId, 'Cú pháp: /duyetchuyen <MÃ_YÊU_CẦU>');
      return true;
    }
    const result = await approveDeviceTransfer(db, commandArg, `telegram:${userId}`, 'telegram-command', now);
    if (result.error) {
      await telegram.sendMessage(chatId, result.error.message);
      return true;
    }
    if (result.alreadyResolved) {
      const stateLabel = result.resolution === 'approved' ? 'đã được duyệt' : 'đã bị từ chối';
      await telegram.sendMessage(chatId, `Yêu cầu ${result.requestId} ${stateLabel} trước đó.`);
      return true;
    }
    if (result.telegramChatId) {
      try {
        await telegram.sendMessage(result.telegramChatId, buildCustomerApprovalMessage(result, now));
      } catch (error) {
        console.error('Could not notify customer of approved device transfer', error);
      }
    }
    await telegram.sendMessage(
      chatId,
      `Đã duyệt chuyển máy ${result.requestId}: ${result.oldDeviceId} (thu hồi) → ${result.newDeviceId} (${formatPlanLabel(result.planId)}).`,
    );
    return true;
  }

  if (isAdmin && commandName === 'tuchoichuyen') {
    if (!isValidTransferRequestId(commandArg)) {
      await telegram.sendMessage(chatId, 'Cú pháp: /tuchoichuyen <MÃ_YÊU_CẦU>');
      return true;
    }
    const result = await rejectDeviceTransfer(db, commandArg, `telegram:${userId}`, 'telegram-command');
    if (result.error) {
      await telegram.sendMessage(chatId, result.error.message);
      return true;
    }
    if (result.alreadyResolved) {
      const stateLabel = result.resolution === 'approved' ? 'đã được duyệt' : 'đã bị từ chối';
      await telegram.sendMessage(chatId, `Yêu cầu ${result.requestId} ${stateLabel} trước đó.`);
      return true;
    }
    if (result.telegramChatId) {
      try {
        await telegram.sendMessage(result.telegramChatId, buildCustomerRejectionMessage(result));
      } catch (error) {
        console.error('Could not notify customer of rejected device transfer', error);
      }
    }
    await telegram.sendMessage(
      chatId,
      `Đã từ chối yêu cầu chuyển máy ${result.requestId} (${result.oldDeviceId} → ${result.newDeviceId}).`,
    );
    return true;
  }

  return false;
}

async function handleTransferCallbackQuery({
  db,
  callbackQuery,
  adminUserId,
  telegram,
  now = Date.now(),
}) {
  if (!callbackQuery) return { handled: false };
  const callbackId = String(callbackQuery.id || '');
  const fromUserId = String(callbackQuery.from?.id || '').trim();
  const trimmedAdminId = String(adminUserId || '').trim();
  const isAdmin = trimmedAdminId !== '' && trimmedAdminId !== '0' && fromUserId === trimmedAdminId;

  if (!isAdmin) {
    if (callbackId) {
      await telegram.answerCallbackQuery(callbackId, 'Bạn không có quyền thực hiện thao tác này.', true).catch(() => {});
    }
    return { handled: true, authorized: false };
  }

  const data = String(callbackQuery.data || '').trim();
  const match = data.match(/^(approve_transfer|reject_transfer):([A-Za-z0-9_-]{4,40})$/);
  if (!match) {
    if (callbackId) {
      await telegram.answerCallbackQuery(callbackId, 'Thao tác không được hỗ trợ.', false).catch(() => {});
    }
    return { handled: true, authorized: true, action: 'unknown' };
  }

  const [, action, requestId] = match;
  const adminActor = `telegram:${fromUserId}`;
  const result = action === 'approve_transfer'
    ? await approveDeviceTransfer(db, requestId, adminActor, 'telegram-callback', now)
    : await rejectDeviceTransfer(db, requestId, adminActor, 'telegram-callback');

  if (result.error) {
    if (callbackId) {
      await telegram.answerCallbackQuery(callbackId, result.error.message, true).catch(() => {});
    }
    return { handled: true, authorized: true, action, result };
  }

  const msgChatId = callbackQuery.message?.chat?.id;
  const msgId = callbackQuery.message?.message_id;
  const originalText = String(callbackQuery.message?.text || '').trim();

  if (result.alreadyResolved) {
    const statusLine = result.resolution === 'approved'
      ? `✅ Yêu cầu ${requestId} đã được duyệt trước đó.`
      : `❌ Yêu cầu ${requestId} đã bị từ chối trước đó.`;
    if (callbackId) {
      await telegram.answerCallbackQuery(callbackId, statusLine, false).catch(() => {});
    }
    if (msgChatId != null && msgId != null) {
      const updatedText = originalText ? `${originalText}\n\n${statusLine}` : statusLine;
      await telegram.editMessageText(String(msgChatId), msgId, updatedText, {
        reply_markup: { inline_keyboard: [] },
      }).catch(() => {});
    }
    return { handled: true, authorized: true, action, result };
  }

  if (result.status === 'approved') {
    const summaryLine = `✅ Đã duyệt chuyển máy ${result.oldDeviceId} → ${result.newDeviceId} (${formatPlanLabel(result.planId)}).`;
    if (callbackId) {
      await telegram.answerCallbackQuery(callbackId, 'Đã duyệt chuyển máy thành công.', false).catch(() => {});
    }
    if (msgChatId != null && msgId != null) {
      const updatedText = originalText ? `${originalText}\n\n${summaryLine}` : summaryLine;
      await telegram.editMessageText(String(msgChatId), msgId, updatedText, {
        reply_markup: { inline_keyboard: [] },
      }).catch(() => {});
    }
    if (result.telegramChatId) {
      try {
        await telegram.sendMessage(result.telegramChatId, buildCustomerApprovalMessage(result, now));
      } catch (error) {
        console.error('Could not notify customer of approved device transfer', error);
      }
    }
    return { handled: true, authorized: true, action, result };
  }

  const rejectedLine = `❌ Đã từ chối yêu cầu chuyển máy ${requestId}.`;
  if (callbackId) {
    await telegram.answerCallbackQuery(callbackId, 'Đã từ chối yêu cầu chuyển máy.', false).catch(() => {});
  }
  if (msgChatId != null && msgId != null) {
    const updatedText = originalText ? `${originalText}\n\n${rejectedLine}` : rejectedLine;
    await telegram.editMessageText(String(msgChatId), msgId, updatedText, {
      reply_markup: { inline_keyboard: [] },
    }).catch(() => {});
  }
  if (result.telegramChatId) {
    try {
      await telegram.sendMessage(result.telegramChatId, buildCustomerRejectionMessage(result));
    } catch (error) {
      console.error('Could not notify customer of rejected device transfer', error);
    }
  }
  return { handled: true, authorized: true, action, result };
}

module.exports = {
  approveDeviceTransfer,
  createOrReuseDeviceTransferRequest,
  deviceTransferPointerId,
  formatAdminTransferCard,
  formatExpiryLabel,
  handleTransferCallbackQuery,
  handleTransferTelegramMessage,
  isLicenseActive,
  isValidDeviceId,
  isValidTransferRequestId,
  listPendingDeviceTransfers,
  normalizeDeviceId,
  parseChuyenMayCommand,
  rejectDeviceTransfer,
};
