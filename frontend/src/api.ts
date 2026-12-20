export type SchedulingMode = 'FIXED' | 'ADAPTIVE';

export interface RenderSpec {
  width: number;
  height: number;
  maxIterations: number;
  minReal: number;
  maxReal: number;
  minImaginary: number;
  maxImaginary: number;
}

export interface TileRegion {
  index: number;
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface Job {
  id: string;
  render: RenderSpec;
  schedulingMode: SchedulingMode;
  status: 'QUEUED' | 'RUNNING' | 'COMPLETED';
  totalTiles: number;
  completedTiles: number;
  reassignments: number;
  startedAt: string | null;
  finishedAt: string | null;
}

export interface TileResult {
  tile: TileRegion;
  workerName: string;
  iterations: string;
}

interface Claim {
  leaseId: string;
  render: RenderSpec;
  tiles: TileRegion[];
}

export interface TileTask {
  render: RenderSpec;
  tile: TileRegion;
}

export interface ComputedTile {
  iterations: string;
  elapsedMillis: number;
}

export class ApiError extends Error {
  constructor(public readonly status: number, message: string) {
    super(message);
  }
}

async function request(path: string, init?: RequestInit): Promise<Response> {
  const response = await fetch('/api/v1' + path, init);
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new ApiError(response.status, problem?.detail ?? ('Request failed (' + response.status + ').'));
  }
  return response;
}

async function json<T>(path: string, init?: RequestInit): Promise<T> {
  return (await request(path, init)).json();
}

function post(signal?: AbortSignal, payload?: unknown, token?: string): RequestInit {
  const headers = new Headers();
  if (payload !== undefined) headers.set('Content-Type', 'application/json');
  if (token) headers.set('X-Worker-Token', token);
  return { method: 'POST', headers, signal, body: JSON.stringify(payload) };
}

export const api = {
  create: (schedulingMode: SchedulingMode) => json<Job>('/jobs',
    post(undefined, { width: 640, height: 416, maxIterations: 320, schedulingMode })),
  job: (id: string, signal: AbortSignal) => json<Job>('/jobs/' + encodeURIComponent(id), { signal }),
  tiles: (id: string, after: number, signal: AbortSignal) =>
    json<{ tiles: TileResult[]; nextAfter: number }>('/jobs/' + encodeURIComponent(id) + '/tiles?limit=64&after=' + after,
      { signal }),
  register: (name: string, signal: AbortSignal) => json<{ token: string }>('/workers', post(signal, { name })),
  async claim(id: string, token: string, signal: AbortSignal): Promise<Claim | null> {
    const response = await request('/workers/jobs/' + encodeURIComponent(id) + '/claims', post(signal, undefined, token));
    return response.status === 204 ? null : response.json();
  },
  submit: (id: string, index: number, token: string, leaseId: string, result: ComputedTile, signal: AbortSignal) =>
    request('/workers/jobs/' + encodeURIComponent(id) + '/tiles/' + index + '/result',
      post(signal, { leaseId, ...result }, token)),
};

export function pause(milliseconds: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    signal.throwIfAborted();
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', abort);
      resolve();
    }, milliseconds);
    function abort() {
      clearTimeout(timer);
      reject(signal.reason);
    }
    signal.addEventListener('abort', abort, { once: true });
  });
}
