const { isIP } = require('node:net');

function trustedClientIp(req) {
  const getHeader = typeof req?.get === 'function' ? (name) => req.get(name) : () => '';
  const fastlyIp = String(getHeader('fastly-client-ip') || '').trim();
  if (isIP(fastlyIp)) return fastlyIp;

  const addresses = String(getHeader('X-Forwarded-For') || getHeader('x-forwarded-for') || '')
    .split(',')
    .map((value) => value.trim())
    .filter(Boolean);
  // Google Front End appends the immediate client IP as the rightmost X-Forwarded-For entry.
  const clientIp = addresses.length >= 1 ? addresses[addresses.length - 1] : '';
  return isIP(clientIp) ? clientIp : String(req?.ip || req?.socket?.remoteAddress || '');
}

function createInstanceRateLimiter(maxRequests, windowMs = 60_000) {
  let windowStartedAt = 0;
  let requestCount = 0;
  return (_req, res, next) => {
    const now = Date.now();
    if (now - windowStartedAt >= windowMs) {
      windowStartedAt = now;
      requestCount = 0;
    }
    if (requestCount >= maxRequests) {
      res.set('Retry-After', String(Math.max(1, Math.ceil((windowStartedAt + windowMs - now) / 1000))));
      return res.status(429).json({ success: false, error: 'Máy chủ đang nhận quá nhiều yêu cầu. Hãy thử lại sau.' });
    }
    requestCount += 1;
    return next();
  };
}

function createKeyedRateLimiter(maxRequests, windowMs, keyForRequest, options = {}) {
  const buckets = new Map();
  const maxKeys = Number.isInteger(options.maxKeys) && options.maxKeys > 0 ? options.maxKeys : 4096;
  return (req, res, next) => {
    const key = keyForRequest(req);
    if (!key) return next();
    const now = Date.now();
    let bucket = buckets.get(key);
    if (!bucket || now >= bucket.resetAt) {
      if (bucket) {
        buckets.delete(key);
      } else if (buckets.size >= maxKeys) {
        for (const [existingKey, existingBucket] of buckets) {
          if (now >= existingBucket.resetAt) buckets.delete(existingKey);
        }
        if (buckets.size >= maxKeys) {
          const oldestKey = buckets.keys().next().value;
          if (oldestKey !== undefined) buckets.delete(oldestKey);
        }
      }
      bucket = { count: 0, resetAt: now + windowMs };
      buckets.set(key, bucket);
    } else {
      buckets.delete(key);
      buckets.set(key, bucket);
    }
    if (bucket.count >= maxRequests) {
      res.set('Retry-After', String(Math.max(1, Math.ceil((bucket.resetAt - now) / 1000))));
      return res.status(429).json({ success: false, error: 'Bạn thao tác quá nhanh. Hãy thử lại sau.' });
    }
    bucket.count += 1;
    return next();
  };
}

module.exports = { createInstanceRateLimiter, createKeyedRateLimiter, trustedClientIp };
