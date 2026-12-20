import { api, ApiError, pause, type ComputedTile, type TileTask } from './api';

type Update = (status: string, completed: number) => void;

function calculate(worker: Worker, task: TileTask, signal: AbortSignal): Promise<ComputedTile> {
  return new Promise((resolve, reject) => {
    signal.throwIfAborted();
    function cleanup() {
      worker.onmessage = null;
      worker.onerror = null;
      signal.removeEventListener('abort', abort);
    }
    function abort() {
      cleanup();
      reject(signal.reason);
    }
    worker.onmessage = (event: MessageEvent<ComputedTile>) => {
      cleanup();
      resolve(event.data);
    };
    worker.onerror = (event) => {
      cleanup();
      reject(new Error(event.message || 'The browser worker stopped.'));
    };
    signal.addEventListener('abort', abort, { once: true });
    worker.postMessage(task);
  });
}

export async function contribute(id: string, name: string, paced: boolean, signal: AbortSignal, update: Update) {
  const { token } = await api.register(name, signal);
  const worker = new Worker(new URL('./render.worker.ts', import.meta.url), { type: 'module' });
  let completed = 0;
  try {
    while (!signal.aborted) {
      try {
        const claim = await api.claim(id, token, signal);
        if (!claim) {
          update('Waiting for available tiles', completed);
          await pause(850, signal);
          continue;
        }
        for (const tile of claim.tiles) {
          update('Rendering tile ' + (tile.index + 1), completed);
          if (paced) await pause(160, signal);
          const result = await calculate(worker, { tile, render: claim.render }, signal);
          await api.submit(id, tile.index, token, claim.leaseId, result, signal);
          update('Tile ' + (tile.index + 1) + ' sent', ++completed);
        }
      } catch (error) {
        if (error instanceof ApiError && error.status === 409) continue;
        if (error instanceof TypeError || (error instanceof ApiError && error.status >= 500)) {
          update('Connection interrupted. Retrying…', completed);
          await pause(1500, signal);
          continue;
        }
        throw error;
      }
    }
  } finally {
    worker.terminate();
  }
}
