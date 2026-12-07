// Constant request rate against WALLETS wallets (default 1: the worst case, every request fights for one row).
// MODE=mixed (default): half deposits, half withdrawals; MODE=deposit: incoming payments only.
// SHARDS=N creates the wallets with N credit shards.
// docker run --rm -i --network wallet-service_default -e BASE_URL=http://app:8080 -e WALLETS=100 grafana/k6 run - < load/wallet-load.js
import http from 'k6/http';
import { check } from 'k6';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const RATE = Number(__ENV.RATE || 1000);
const WALLETS = Number(__ENV.WALLETS || 1);
const SHARDS = Number(__ENV.SHARDS || 0);
const MODE = __ENV.MODE || 'mixed';
const JSON_HEADERS = { 'Content-Type': 'application/json' };

export const options = {
  scenarios: {
    hot_wallet: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: __ENV.DURATION || '30s',
      preAllocatedVUs: 300,
      maxVUs: 1000,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<200'],
  },
};

export function setup() {
  const walletIds = [];
  for (let i = 0; i < WALLETS; i++) {
    const wallet = http.post(`${BASE}/api/v1/wallets`, JSON.stringify({ creditShards: SHARDS }),
      { headers: JSON_HEADERS }).json();
    http.post(`${BASE}/api/v1/wallets/${wallet.id}/operations`,
      JSON.stringify({ type: 'DEPOSIT', amount: 1000000.0 }),
      { headers: { ...JSON_HEADERS, 'Idempotency-Key': uuidv4() } });
    walletIds.push(wallet.id);
  }
  return { walletIds };
}

export default function (data) {
  const type = MODE === 'deposit' || Math.random() < 0.5 ? 'DEPOSIT' : 'WITHDRAW';
  const walletId = data.walletIds[Math.floor(Math.random() * data.walletIds.length)];
  const response = http.post(`${BASE}/api/v1/wallets/${walletId}/operations`,
    JSON.stringify({ type, amount: 0.01 }),
    { headers: { ...JSON_HEADERS, 'Idempotency-Key': uuidv4() } });
  check(response, { 'created': (r) => r.status === 201 });
}
