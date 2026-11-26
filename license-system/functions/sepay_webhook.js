const crypto = require('node:crypto');
const { FieldValue } = require('@google-cloud/firestore');
const { isValidPaymentCode } = require('./pending_orders');
const { approvePendingOrderInTransaction } = require('./license_orders');

function getSePayWebhookSecret() {
  return String(process.env.SEPAY_WEBHOOK_SECRET || '').trim();
}

function extractSePaySecret(req) {
  const getHeader = typeof req?.get === 'function'
    ? (name) => req.get(name)
    : (name) => req?.headers?.[String(name).toLowerCase()];

  const authorization = String(getHeader('Authorization') || '').trim();
  const apiKeyMatch = authorization.match(/^Apikey\s+(.+)$/i);
  if (apiKeyMatch) return apiKeyMatch[1].trim();

  return String(getHeader('X-SePay-Secret') || '').trim();
}

function verifySePaySecret(expectedSecret, suppliedSecret) {
  const expected = String(expectedSecret || '').trim();
  const supplied = String(suppliedSecret || '').trim();
  if (!expected || !supplied) return false;
  const expectedBytes = Buffer.from(expected, 'utf8');
  const suppliedBytes = Buffer.from(supplied, 'utf8');
  if (expectedBytes.length !== suppliedBytes.length) {
    crypto.timingSafeEqual(expectedBytes, expectedBytes);
    return false;
  }
  return crypto.timingSafeEqual(expectedBytes, suppliedBytes);
}

function extractPaymentCodeFromText(text) {
  const match = String(text || '').match(/\bNVPTTT[A-F0-9]{15,16}\b/i);
  if (!match) return '';
  const code = match[0].toUpperCase();
  return isValidPaymentCode(code) ? code : '';
}

function extractPaymentCode(payload) {
  if (!payload || typeof payload !== 'object') return '';
  const fromContent = extractPaymentCodeFromText(payload.content);
  if (fromContent) return fromContent;
  const fromDescription = extractPaymentCodeFromText(payload.description);
  if (fromDescription) return fromDescription;
  const fromCodeField = String(payload.code || '').trim().toUpperCase();
  return isValidPaymentCode(fromCodeField) ? fromCodeField : '';
}

function parseSePayPayload(payload) {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
    return { valid: false, error: 'invalid_payload' };
  }
  const txId = payload.id == null ? '' : String(payload.id).trim();
  const transferType = String(payload.transferType || '').trim().toLowerCase();
  const transferAmount = Number(payload.transferAmount);
  const content = String(payload.content || '').trim();
  const description = String(payload.description || '').trim();
  const gateway = String(payload.gateway || '').trim();
  const transactionDate = String(payload.transactionDate || '').trim();
  const referenceCode = String(payload.referenceCode || '').trim();
  const accountNumber = String(payload.accountNumber || '').replace(/\D/g, '');
  const paymentCode = extractPaymentCode(payload);

  return {
    valid: true,
    txId,
    transferType,
    transferAmount,
    content,
    description,
    gateway,
    transactionDate,
    referenceCode,
    accountNumber,
    paymentCode,
  };
}

function isValidSePayTransactionId(txId) {
  return typeof txId === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(txId);
}

async function processSePayWebhook({ db, payload, now = Date.now() }) {
  const parsed = parseSePayPayload(payload);
  if (!parsed.valid) {
    return {
      httpStatus: 400,
      body: { success: false, error: parsed.error },
    };
  }

  if (parsed.transferType !== 'in') {
    return {
      httpStatus: 200,
      body: { success: true, ignored: true, reason: 'non_incoming_transfer' },
    };
  }

  if (!Number.isFinite(parsed.transferAmount) || parsed.transferAmount <= 0) {
    return {
      httpStatus: 200,
      body: { success: true, ignored: true, reason: 'non_positive_amount' },
    };
  }

  if (!isValidSePayTransactionId(parsed.txId)) {
    return {
      httpStatus: 400,
      body: { success: false, error: 'invalid_transaction_id' },
    };
  }

  if (!parsed.paymentCode) {
    return {
      httpStatus: 200,
      body: { success: true, ignored: true, reason: 'missing_payment_code' },
    };
  }

  const webhookDocId = `sepay_${parsed.txId}`;
  const providerTransactionId = `sepay-${parsed.txId}`;
  const webhookTxRef = db.collection('webhookTransactions').doc(webhookDocId);
  const orderRef = db.collection('orders').doc(parsed.paymentCode);
  const transactionRef = db.collection('transactions').doc(providerTransactionId);

  return db.runTransaction(async (transaction) => {
    const [webhookTxSnap, orderSnap, txSnap] = await Promise.all([
      transaction.get(webhookTxRef),
      transaction.get(orderRef),
      transaction.get(transactionRef),
    ]);

    if (webhookTxSnap.exists) {
      return {
        httpStatus: 200,
        body: { success: true, duplicate: true, txId: parsed.txId },
      };
    }

    const baseWebhookRecord = {
      provider: 'sepay',
      txId: parsed.txId,
      paymentCode: parsed.paymentCode,
      transferType: parsed.transferType,
      transferAmount: parsed.transferAmount,
      content: parsed.content || null,
      description: parsed.description || null,
      gateway: parsed.gateway || null,
      transactionDate: parsed.transactionDate || null,
      referenceCode: parsed.referenceCode || null,
      accountNumber: parsed.accountNumber || null,
      processedAt: FieldValue.serverTimestamp(),
    };

    const recordUnmatchedTransaction = (reason, order = null) => {
      if (txSnap.exists) return;
      transaction.create(transactionRef, {
        provider: 'sepay',
        providerTransactionId,
        sepayTransactionId: parsed.txId,
        paymentCode: parsed.paymentCode,
        deviceId: order?.deviceId || null,
        plan: order?.plan || null,
        accountNumber: parsed.accountNumber || String(order?.accountNumber || '').replace(/\D/g, ''),
        transferType: 'in',
        transferAmount: parsed.transferAmount,
        expectedAmount: order?.amount ?? null,
        content: parsed.content || parsed.description || parsed.paymentCode,
        description: parsed.description || null,
        gateway: parsed.gateway || null,
        transactionDate: parsed.transactionDate || null,
        referenceCode: parsed.referenceCode || null,
        status: 'unmatched',
        unmatchedReason: reason,
        receivedAt: FieldValue.serverTimestamp(),
      });
    };

    if (!orderSnap.exists) {
      transaction.create(webhookTxRef, {
        ...baseWebhookRecord,
        status: 'ignored',
        reason: 'order_not_found',
      });
      return {
        httpStatus: 200,
        body: {
          success: true,
          ignored: true,
          reason: 'order_not_found',
          txId: parsed.txId,
          paymentCode: parsed.paymentCode,
        },
      };
    }

    const order = orderSnap.data();
    if (order.status !== 'pending') {
      const reason = order.status === 'paid' ? 'order_already_paid' : 'order_not_pending';
      transaction.create(webhookTxRef, {
        ...baseWebhookRecord,
        deviceId: order.deviceId || null,
        plan: order.plan || null,
        status: 'ignored',
        reason,
      });
      return {
        httpStatus: 200,
        body: {
          success: true,
          ignored: true,
          reason,
          txId: parsed.txId,
          paymentCode: parsed.paymentCode,
        },
      };
    }

    const expectedAccount = String(order.accountNumber || '').replace(/\D/g, '');
    if (parsed.accountNumber && expectedAccount && parsed.accountNumber !== expectedAccount) {
      transaction.create(webhookTxRef, {
        ...baseWebhookRecord,
        deviceId: order.deviceId || null,
        plan: order.plan || null,
        expectedAccountNumber: expectedAccount,
        status: 'ignored',
        reason: 'account_mismatch',
      });
      recordUnmatchedTransaction('account_mismatch', order);
      return {
        httpStatus: 200,
        body: {
          success: true,
          ignored: true,
          reason: 'account_mismatch',
          txId: parsed.txId,
          paymentCode: parsed.paymentCode,
        },
      };
    }

    const requiredAmount = Number(order.amount || 0);
    if (!Number.isFinite(requiredAmount) || requiredAmount <= 0 || parsed.transferAmount < requiredAmount) {
      transaction.create(webhookTxRef, {
        ...baseWebhookRecord,
        deviceId: order.deviceId || null,
        plan: order.plan || null,
        expectedAmount: requiredAmount,
        status: 'ignored',
        reason: 'insufficient_amount',
      });
      recordUnmatchedTransaction('insufficient_amount', order);
      return {
        httpStatus: 200,
        body: {
          success: true,
          ignored: true,
          reason: 'insufficient_amount',
          txId: parsed.txId,
          paymentCode: parsed.paymentCode,
        },
      };
    }

    const approval = await approvePendingOrderInTransaction(transaction, db, {
      paymentCode: parsed.paymentCode,
      approvedBy: 'sepay-webhook',
      approvalMethod: 'sepay-webhook',
      provider: 'sepay',
      providerTransactionId,
      licenseSource: 'sepay-webhook',
      transferAmount: parsed.transferAmount,
      content: parsed.content || parsed.description || parsed.paymentCode,
      accountNumber: parsed.accountNumber,
      extraOrderFields: {
        sepayTransactionId: parsed.txId,
        sepayReferenceCode: parsed.referenceCode || null,
      },
      extraTransactionFields: {
        sepayTransactionId: parsed.txId,
        gateway: parsed.gateway || null,
        transactionDate: parsed.transactionDate || null,
        referenceCode: parsed.referenceCode || null,
        description: parsed.description || null,
      },
      extraAuditFields: {
        sepayTransactionId: parsed.txId,
        transferAmount: parsed.transferAmount,
        gateway: parsed.gateway || null,
        referenceCode: parsed.referenceCode || null,
      },
      prefetched: {
        orderSnapshot: orderSnap,
        transactionSnapshot: txSnap,
      },
      now,
    });

    if (approval.error) {
      const reason = approval.error.code || 'approval_rejected';
      transaction.create(webhookTxRef, {
        ...baseWebhookRecord,
        deviceId: order.deviceId || null,
        plan: order.plan || null,
        status: 'ignored',
        reason,
        errorMessage: approval.error.message,
      });
      recordUnmatchedTransaction(reason, order);
      return {
        httpStatus: 200,
        body: {
          success: true,
          ignored: true,
          reason,
          txId: parsed.txId,
          paymentCode: parsed.paymentCode,
        },
      };
    }

    transaction.create(webhookTxRef, {
      ...baseWebhookRecord,
      deviceId: approval.deviceId,
      plan: approval.plan,
      amount: approval.amount,
      status: 'approved',
    });

    return {
      httpStatus: 200,
      telegramChatId: approval.telegramChatId,
      body: {
        success: true,
        approved: true,
        txId: parsed.txId,
        paymentCode: parsed.paymentCode,
        deviceId: approval.deviceId,
        plan: approval.plan,
        amount: approval.amount,
        transferAmount: parsed.transferAmount,
      },
    };
  });
}

function createSePayWebhookHandlers({
  db,
  getSecret = getSePayWebhookSecret,
  rateLimiter,
  onApproved = null,
}) {
  const authGuard = (req, res, next) => {
    const expectedSecret = String(getSecret() || '').trim();
    if (!expectedSecret) {
      return res.status(503).json({ success: false, error: 'sepay_webhook_disabled' });
    }
    const suppliedSecret = extractSePaySecret(req);
    if (!verifySePaySecret(expectedSecret, suppliedSecret)) {
      return res.status(401).json({ success: false, error: 'unauthorized' });
    }
    return next();
  };

  const handler = async (req, res) => {
    try {
      const result = await processSePayWebhook({ db, payload: req.body });
      if (result.body?.approved && result.telegramChatId && typeof onApproved === 'function') {
        try {
          await onApproved(result);
        } catch (error) {
          console.error('Could not run post-approval SePay hook', error);
        }
      }
      return res.status(result.httpStatus).json(result.body);
    } catch (error) {
      console.error('Could not process SePay webhook', error);
      return res.status(500).json({ success: false, error: 'sepay_webhook_error' });
    }
  };

  return rateLimiter ? [authGuard, rateLimiter, handler] : [authGuard, handler];
}

module.exports = {
  createSePayWebhookHandlers,
  extractPaymentCode,
  extractPaymentCodeFromText,
  extractSePaySecret,
  getSePayWebhookSecret,
  isValidSePayTransactionId,
  parseSePayPayload,
  processSePayWebhook,
  verifySePaySecret,
};
