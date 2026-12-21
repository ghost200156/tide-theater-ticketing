import assert from 'node:assert/strict';
import { performance } from 'node:perf_hooks';
import { randomUUID } from 'node:crypto';
import { setTimeout as sleep } from 'node:timers/promises';

const base = process.env.TIDE_BASE_URL || 'http://127.0.0.1:8080';
const session = Number(process.env.TIDE_SESSION || 4);
const tierId = Number(process.env.TIDE_TIER || 41);
const prefix = 'load-' + randomUUID().slice(0, 8);

async function request(path, { token, body } = {}) {
  const headers = new Headers();
  if (token) headers.set('Authorization', 'Bearer ' + token);
  if (body) headers.set('Content-Type', 'application/json');
  const start = performance.now();
  const reply = await fetch(base + '/api' + path, {
    method: body ? 'POST' : 'GET', headers, body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(15000)
  });
  return { code: reply.status, data: await reply.json(), ms: performance.now() - start,
    retryAfter: reply.headers.get('Retry-After') };
}
async function login(i, organizerCode) {
  const reply = await request('/auth/login', { body: { username: prefix + '-' + i, organizerCode } });
  assert.equal(reply.code, 200, JSON.stringify(reply.data));
  return reply.data.token;
}
function grab(token) {
  return request('/shows/' + session + '/grab', { token, body: { tierId } });
}
const stats = async token => {
  const reply = await request('/organizer/stats', { token });
  assert.equal(reply.code, 200, JSON.stringify(reply.data));
  return reply.data.tiers.find(row => row.sessionId === session && row.tier === tier.name);
};
function p99(values) {
  const sorted = values.toSorted((a, b) => a - b);
  return +sorted[Math.ceil(sorted.length * .99) - 1].toFixed(2);
}

const detail = await request('/shows/' + session);
assert.equal(detail.code, 200);
const tier = detail.data.tiers.find(row => row.id === tierId);
assert.ok(tier?.stock > 0 && tier.stock <= 100, 'Use a test tier with 1–100 available seats');
const organizer = await login('host', process.env.ORGANIZER_CODE || 'tide-host');
const before = await stats(organizer);
assert.equal(before.databaseStock, tier.stock, 'Run against an idle instance without pending orders');
const count = Math.max(40, tier.stock + 20);
const tokens = await Promise.all(Array.from({ length: count }, (_, i) => login(i)));
const start = performance.now();
const replies = await Promise.all(tokens.map(grab));
const elapsed = performance.now() - start;
const accepted = replies.map((reply, i) => ({ reply, token: tokens[i] })).filter(({ reply }) => reply.code === 202);
const soldOut = replies.filter(reply => reply.code === 409 && reply.data.status === 'SOLD_OUT').length;
assert.equal(accepted.length, tier.stock);
assert.equal(soldOut, count - tier.stock);
assert.equal(new Set(accepted.map(({ reply }) => reply.data.orderId)).size, tier.stock);

const confirmations = accepted.map(async ({ reply, token }) => {
  while (performance.now() - start < 25000) {
    const order = await request('/orders/' + reply.data.orderId, { token });
    assert.equal(order.code, 200);
    if (order.data.status === 'CONFIRMED') return performance.now() - start;
    assert.equal(order.data.status, 'PENDING');
    await sleep(250);
  }
  throw new Error('Timed out waiting for order ' + reply.data.orderId);
});
const { reply: first, token: buyer } = accepted[0];
const replays = Promise.all(Array.from({ length: 4 }, () => grab(buyer))).then(async repeats => {
  assert.ok(repeats.every(reply => reply.code === 200 && reply.data.orderId === first.data.orderId));
  const limited = await grab(buyer);
  assert.equal(limited.code, 429);
  assert.ok(Number(limited.retryAfter) > 0);
  return { repeats, limited };
});
const [endToEnd, { repeats, limited }] = await Promise.all([Promise.all(confirmations), replays]);
const final = await stats(organizer);
assert.equal(final.databaseStock, 0);
assert.equal(final.available, 0);
assert.equal(final.confirmed - before.confirmed, tier.stock);
console.log(JSON.stringify({
  session, tierId, requests: count, initialStock: tier.stock, accepted: accepted.length, soldOut,
  duplicateReplays: repeats.length, limitedStatus: limited.code, retryAfterSeconds: Number(limited.retryAfter),
  elapsedMs: +elapsed.toFixed(2), requestsPerSecond: +(count / elapsed * 1000).toFixed(2),
  httpP99Ms: p99(replies.map(reply => reply.ms)), observedConfirmationP99Ms: p99(endToEnd),
  databaseStock: final.databaseStock, redisStock: final.available,
  newConfirmedRows: final.confirmed - before.confirmed
}, null, 2));
