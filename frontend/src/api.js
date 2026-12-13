const API = '/api/v1/analysis';

export class ApiError extends Error {
  constructor(message, status, retryAfter) {
    super(message);
    this.status = status;
    this.retryAfter = retryAfter;
  }
}

export async function api(path, { method = 'GET', token, data, signal } = {}) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const form = data instanceof FormData;
  if (data !== undefined && !form) headers['Content-Type'] = 'application/json';

  const timeout = AbortSignal.timeout(data instanceof FormData ? 90_000 : 15_000);
  const response = await fetch(`${API}${path}`, {
    method,
    headers,
    body: form ? data : JSON.stringify(data),
    signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
  });
  if (response.status === 204) return;

  const isJson = response.headers.get('Content-Type')?.includes('json');
  const payload = isJson ? await response.json() : null;
  if (!response.ok || !isJson) {
    const fallback = {
      401: 'Your credentials are invalid or your session has expired.',
      403: 'This session no longer has access.',
      429: 'Too many requests. Please wait and try again.',
      502: 'The backend is unavailable. Check that Spring Boot is running.',
      504: 'The backend took too long to respond.',
    };
    const retryAfter = Number(response.headers.get('Retry-After')) || 0;
    throw new ApiError(payload?.detail ?? fallback[response.status] ?? `Request failed (${response.status}).`,
      response.status, retryAfter);
  }
  return payload;
}

export function errorMessage(error) {
  if (error instanceof ApiError) return error.message;
  if (error.name === 'TimeoutError') return 'The backend took too long to respond.';
  if (error instanceof TypeError) return 'Could not reach the backend. Check your connection and try again.';
  return error.message || 'Something went wrong.';
}
