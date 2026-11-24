const crypto = require('node:crypto');
const assert = require('node:assert/strict');
const { test } = require('node:test');
const { consumeTrialUsage } = require('../trial_usage');

function createInMemoryTrialDb() {
  const collections = new Map();
  const getCollectionMap = (name) => {
    if (!collections.has(name)) collections.set(name, new Map());
    return collections.get(name);
  };
  const makeRef = (collectionName, id) => ({
    collectionName,
    id,
    async get() {
      const store = getCollectionMap(collectionName);
      const exists = store.has(id);
      const record = store.get(id);
      return {
        exists,
        data: () => (exists ? { ...record } : undefined),
        get: (field) => (exists ? record[field] : undefined),
      };
    },
    async set(data, options = {}) {
      const store = getCollectionMap(collectionName);
      const previous = options.merge && store.has(id) ? store.get(id) : {};
      store.set(id, { ...previous, ...data });
    },
  });

  return {
    collection: (name) => ({ doc: (id) => makeRef(name, id) }),
    async runTransaction(fn) {
      const tx = {
        get: (ref) => ref.get(),
        set: (ref, data, options) => ref.set(data, options),
        create: (ref, data) => ref.set(data),
      };
      return fn(tx);
    },
  };
}

test('unit: consumeTrialUsage clamps client reportedUsed jumps to +1 per valid request', async () => {
  const db = createInMemoryTrialDb();
  const deviceId = 'SMS-A1B2-C3D4';

  const first = await consumeTrialUsage({
    db,
    deviceId,
    requestId: crypto.randomUUID(),
    maxTrialCount: 10,
    reportedUsed: 10,
  });
  assert.equal(first.status, 'consumed');
  assert.equal(first.trialUsed, 1);

  const second = await consumeTrialUsage({
    db,
    deviceId,
    requestId: crypto.randomUUID(),
    maxTrialCount: 10,
    reportedUsed: 8,
  });
  assert.equal(second.status, 'consumed');
  assert.equal(second.trialUsed, 2);

  await db.collection('trialUsage').doc(deviceId).set({ deviceId, used: 99 });
  const clamped = await consumeTrialUsage({
    db,
    deviceId,
    requestId: crypto.randomUUID(),
    maxTrialCount: 10,
    reportedUsed: 10,
  });
  assert.equal(clamped.status, 'exhausted');
  assert.equal(clamped.trialUsed, 10);
});
