import { api, errorMessage } from './api.js';
import { aggregate } from './aggregate.js';

const POLL_DELAY = 2500;

async function work({ renewalKey, session }) {
  let credentials = session;
  let failures = 0;

  async function call(path, options) {
    if (!credentials || Date.parse(credentials.expiresAt) <= Date.now() + 30_000) {
      credentials = await renew();
    }
    try {
      return await api(path, { ...options, token: credentials.accessToken });
    } catch (error) {
      if (error.status !== 401) throw error;
      credentials = await renew();
      return api(path, { ...options, token: credentials.accessToken });
    }
  }

  function renew() {
    return api('/worker-pool/sessions', { method: 'POST', data: { renewalKey } });
  }

  while (true) {
    let delay = POLL_DELAY;
    try {
      const { jobId, claim } = await call('/worker-pool/claims', { method: 'POST' });
      failures = 0;
      if (claim.status === 'WORK') {
        self.postMessage({ status: 'working', jobId });
        for (const { batchId, rows } of claim.batches) {
          const started = performance.now();
          const groups = aggregate(rows, claim.operation);
          await call(`/jobs/${jobId}/batches/${batchId}/result`, {
            method: 'PUT',
            data: { leaseId: claim.leaseId, elapsedMillis: Math.max(1, Math.round(performance.now() - started)), groups },
          });
          self.postMessage({ batch: { jobId, batchId, rows: rows.length, operation: claim.operation } });
        }
        delay = 400;
      } else {
        self.postMessage({ status: 'waiting' });
      }
    } catch (error) {
      if ([401, 403].includes(error.status)) {
        self.postMessage({ status: 'revoked', message: 'This enrollment has expired or been revoked. Ask the owner for a new invite.' });
        return;
      }
      if (error.status === 400) {
        self.postMessage({ status: 'error', message: errorMessage(error) });
        return;
      }
      if (error.status === 409) {
        self.postMessage({ status: 'waiting' });
      } else {
        failures += 1;
        delay = Math.max(error.retryAfter * 1000 || 0, Math.min(30_000, 2000 * 2 ** failures));
        self.postMessage({ status: 'reconnecting', message: errorMessage(error) });
      }
    }
    await new Promise((resolve) => setTimeout(resolve, delay));
  }
}

self.onmessage = ({ data }) => work(data);
