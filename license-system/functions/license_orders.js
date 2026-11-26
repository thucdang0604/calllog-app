const { FieldValue } = require('@google-cloud/firestore');
const { hasActivePermanentLicense, isValidPaymentCode } = require('./pending_orders');

const PLANS = Object.freeze({
  '30D': { title: '30 ngày', amount: 50000, days: 30 },
  '90D': { title: '90 ngày', amount: 140000, days: 90 },
  '1Y': { title: '1 năm', amount: 365000, days: 365 },
  PERM: { title: 'Vĩnh viễn', amount: 999999, days: null },
});

function planDetails(planId) {
  return Object.prototype.hasOwnProperty.call(PLANS, planId) ? PLANS[planId] : null;
}

function nextExpiry(existing, planId, now = Date.now()) {
  if (planId === 'PERM' || existing?.plan === 'PERM' && existing?.status === 'active') {
    return null;
  }
  const plan = planDetails(planId);
  const previousExpiry = existing?.status === 'active' ? existing.expiresAt : null;
  const start = previousExpiry && previousExpiry > now ? previousExpiry : now;
  return start + plan.days * 24 * 60 * 60 * 1000;
}

function makeLicenseRecord(deviceId, planId, existing, source, transactionId = null, now = Date.now()) {
  const effectivePlan = existing?.plan === 'PERM' && existing?.status === 'active' ? 'PERM' : planId;
  return {
    deviceId,
    plan: effectivePlan,
    status: 'active',
    startedAt: existing?.status === 'active' && existing.startedAt ? existing.startedAt : now,
    expiresAt: nextExpiry(existing, effectivePlan, now),
    source,
    lastTransactionId: transactionId,
    createdAt: existing?.createdAt || FieldValue.serverTimestamp(),
    updatedAt: FieldValue.serverTimestamp(),
  };
}

async function approvePendingOrderInTransaction(transaction, db, {
  paymentCode,
  approvedBy,
  approvalMethod = 'dashboard',
  provider = 'manual',
  providerTransactionId = `manual-${paymentCode}`,
  licenseSource = 'manual-payment',
  transferAmount = null,
  content = paymentCode,
  accountNumber = '',
  extraOrderFields = {},
  extraTransactionFields = {},
  extraAuditFields = {},
  prefetched = {},
  now = Date.now(),
}) {
  if (!isValidPaymentCode(paymentCode)) {
    return { error: { status: 400, code: 'invalid-payment-code', message: 'Mã đơn thanh toán không hợp lệ.' } };
  }

  const orderRef = db.collection('orders').doc(paymentCode);
  const transactionRef = db.collection('transactions').doc(providerTransactionId);
  const auditRef = db.collection('auditLogs').doc();

  const [orderSnapshot, transactionSnapshot] = await Promise.all([
    prefetched.orderSnapshot ? Promise.resolve(prefetched.orderSnapshot) : transaction.get(orderRef),
    prefetched.transactionSnapshot ? Promise.resolve(prefetched.transactionSnapshot) : transaction.get(transactionRef),
  ]);
  if (!orderSnapshot.exists) {
    return { error: { status: 404, code: 'order-not-found', message: 'Không tìm thấy đơn thanh toán.' } };
  }

  const order = orderSnapshot.data();
  if (order.status === 'paid') {
    return {
      alreadyPaid: true,
      deviceId: order.deviceId,
      plan: order.plan,
      amount: order.amount,
      telegramChatId: String(order.telegramChatId || ''),
    };
  }
  if (order.status !== 'pending') {
    return { error: { status: 409, code: 'order-not-pending', message: 'Đơn này không còn ở trạng thái chờ duyệt.' } };
  }
  if (transactionSnapshot.exists) {
    return { error: { status: 409, code: 'transaction-exists', message: 'Đơn đã có giao dịch ghi nhận, hãy tải lại dữ liệu.' } };
  }

  const licenseRef = db.collection('licenses').doc(order.deviceId);
  const licenseSnapshot = prefetched.licenseSnapshot || await transaction.get(licenseRef);
  const existingLicense = licenseSnapshot.exists ? licenseSnapshot.data() : null;
  if (hasActivePermanentLicense(existingLicense, now)) {
    return {
      error: {
        status: 409,
        code: 'permanent-license',
        message: 'Thiết bị đã có bản quyền vĩnh viễn; hãy kiểm tra khoản chuyển trước khi xử lý đơn này.',
      },
    };
  }
  const licenseRecord = makeLicenseRecord(
    order.deviceId,
    order.plan,
    existingLicense,
    licenseSource,
    providerTransactionId,
    now,
  );

  transaction.update(orderRef, {
    status: 'paid',
    paidAt: FieldValue.serverTimestamp(),
    approvedAt: FieldValue.serverTimestamp(),
    approvedBy,
    approvalMethod,
    updatedAt: FieldValue.serverTimestamp(),
    ...extraOrderFields,
  });
  transaction.set(licenseRef, licenseRecord);
  transaction.create(transactionRef, {
    provider,
    providerTransactionId,
    paymentCode,
    deviceId: order.deviceId,
    plan: order.plan,
    accountNumber: String(accountNumber || order.accountNumber || '').replace(/\D/g, ''),
    transferType: 'in',
    transferAmount: transferAmount == null ? order.amount : transferAmount,
    content,
    status: 'matched',
    approvedBy,
    approvalMethod,
    receivedAt: FieldValue.serverTimestamp(),
    ...extraTransactionFields,
  });
  transaction.create(auditRef, {
    adminEmail: approvedBy,
    action: 'approve-payment',
    approvalMethod,
    paymentCode,
    deviceId: order.deviceId,
    plan: order.plan,
    amount: order.amount,
    createdAt: FieldValue.serverTimestamp(),
    ...extraAuditFields,
  });
  return {
    alreadyPaid: false,
    deviceId: order.deviceId,
    plan: order.plan,
    amount: order.amount,
    license: licenseRecord,
    telegramChatId: String(order.telegramChatId || ''),
  };
}

async function approvePendingOrder(db, paymentCode, approvedBy, approvalMethod = 'dashboard') {
  if (!isValidPaymentCode(paymentCode)) {
    return { error: { status: 400, message: 'Mã đơn thanh toán không hợp lệ.' } };
  }

  return db.runTransaction((transaction) => approvePendingOrderInTransaction(transaction, db, {
    paymentCode,
    approvedBy,
    approvalMethod,
    provider: 'manual',
    providerTransactionId: `manual-${paymentCode}`,
    licenseSource: 'manual-payment',
  }));
}

module.exports = {
  PLANS,
  approvePendingOrder,
  approvePendingOrderInTransaction,
  makeLicenseRecord,
  planDetails,
};
