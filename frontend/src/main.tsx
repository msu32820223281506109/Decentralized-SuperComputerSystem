import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { api, ApiError, pause, type Job, type SchedulingMode, type TileResult } from './api';
import { contribute } from './contribution';
import './styles.css';

function currentJobId() {
  return new URLSearchParams(window.location.search).get('job');
}

function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : 'Something went wrong.';
}

function tileCount(count: number) {
  return count + (count === 1 ? ' tile' : ' tiles');
}

function App() {
  const [jobId, setJobId] = useState(currentJobId);
  const [scheduling, setScheduling] = useState<SchedulingMode>('ADAPTIVE');
  const [creating, setCreating] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    function navigate() {
      setJobId(currentJobId());
    }
    window.addEventListener('popstate', navigate);
    return () => window.removeEventListener('popstate', navigate);
  }, []);

  async function create(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setCreating(true);
    setError('');
    try {
      const job = await api.create(scheduling);
      const url = new URL(window.location.href);
      url.searchParams.set('job', job.id);
      window.history.pushState(null, '', url);
      setJobId(job.id);
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setCreating(false);
    }
  }

  return <div className="shell">
    <header className="topbar">
      <a className="brand" href="/">
        <span className="brand-mark" aria-hidden="true"><i /><i /><i /><i /></span>
        Distributed Compute
      </a>
      <a className="docs-link" href="/swagger-ui.html">API docs <span aria-hidden="true">↗</span></a>
    </header>
    <main>
      <section className="intro" aria-labelledby="page-title">
        <div><h1 id="page-title">Render together</h1>
          <p>Split a fractal into tiles and let connected browsers render them.</p>
        </div>
        <form className="create-form" onSubmit={create}>
          <label>Scheduling
            <select value={scheduling} onChange={(event) => setScheduling(event.target.value as SchedulingMode)}>
              <option value="ADAPTIVE">Adaptive</option>
              <option value="FIXED">Fixed</option>
            </select>
          </label>
          <button className="primary" disabled={creating}>{creating ? 'Creating…' : 'Create render'}</button>
        </form>
      </section>
      {error && <p className="notice" role="alert">{error}</p>}
      {jobId ? <JobView jobId={jobId} key={jobId} /> : <div className="dashboard">
        <section className="panel">
          <div className="panel-heading"><h2>Render preview</h2></div>
          <div className="render-surface blank"><span>Create a render to see its tiles here.</span></div>
        </section>
        <section className="panel body-panel">
          <h2>Run on two devices</h2>
          <ol className="steps">
            <li>Create a render.</li>
            <li>Open the job link on another device.</li>
            <li>Choose <strong>Join as worker</strong> on both.</li>
          </ol>
        </section>
      </div>}
    </main>
  </div>;
}

function JobView({ jobId }: { jobId: string }) {
  const [job, setJob] = useState<Job>();
  const [tiles, setTiles] = useState<TileResult[]>([]);
  const [error, setError] = useState('');
  const contributors = useMemo(() => {
    const counts = new Map<string, number>();
    for (const { workerName } of tiles) counts.set(workerName, (counts.get(workerName) ?? 0) + 1);
    return [...counts].sort((left, right) => right[1] - left[1]);
  }, [tiles]);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let after = 0;
    async function poll() {
      while (!signal.aborted) {
        try {
          const next = await api.job(jobId, signal);
          const page = await api.tiles(jobId, after, signal);
          if (signal.aborted) return;
          setJob(next);
          setError('');
          if (page.tiles.length > 0) {
            setTiles((previous) => [...previous, ...page.tiles]);
            after = page.nextAfter;
          }
          if (next.status === 'COMPLETED' && after >= next.totalTiles) return;
          if (after < next.completedTiles && page.tiles.length) continue;
        } catch (failure) {
          if (signal.aborted) return;
          setError(errorMessage(failure));
          if (failure instanceof ApiError && failure.status < 500) return;
        }
        await pause(500, signal).catch(() => {});
      }
    }
    void poll();
    return () => controller.abort();
  }, [jobId]);

  if (!job) return <p className={error ? 'notice' : 'loading'} role={error ? 'alert' : 'status'}>
    {error || 'Loading render…'}
  </p>;

  const complete = job.status === 'COMPLETED';
  const ready = complete && tiles.length === job.totalTiles;
  const status = { QUEUED: 'Waiting for workers', RUNNING: 'Rendering',
    COMPLETED: ready ? 'Complete' : 'Loading tiles' }[job.status];
  const statusStyle = ready ? 'completed' : job.status === 'QUEUED' ? 'queued' : 'running';
  const elapsed = job.startedAt && job.finishedAt
    ? ((Date.parse(job.finishedAt) - Date.parse(job.startedAt)) / 1000).toFixed(2) + ' s'
    : '—';

  return <>
    {error && <p className="notice" role="alert">{error} Reconnecting…</p>}
    <div className="dashboard">
      <div className="render-column">
        <section className="panel" aria-labelledby="preview-heading">
          <div className="panel-heading">
            <div><h2 id="preview-heading">Render preview</h2>
              <p>{job.render.width} × {job.render.height} · {job.schedulingMode === 'FIXED' ? 'Fixed' : 'Adaptive'}</p>
            </div>
            <span className={'job-status ' + statusStyle}><i aria-hidden="true" />{status}</span>
          </div>
          <RenderCanvas job={job} tiles={tiles} />
          <div className="progress-area">
            <label htmlFor="render-progress"><strong>{tiles.length} / {job.totalTiles}</strong> tiles displayed</label>
            <progress id="render-progress" value={tiles.length} max={job.totalTiles} />
          </div>
        </section>
        <dl className="metrics">
          <div><dt>Contributors</dt><dd>{contributors.length}</dd></div>
          <div><dt>Reassigned tiles</dt><dd>{job.reassignments}</dd></div>
          <div><dt>Render time</dt><dd>{elapsed}</dd></div>
        </dl>
      </div>
      <aside className="sidebar">
        <WorkerPanel id={jobId} complete={complete} />
        <section className="panel body-panel">
          <h2>Share this render</h2>
          <p>Open the same job link on each device you want to join.</p>
          <ShareLink />
        </section>
        <section className="panel body-panel">
          <h2>Tile contributions</h2>
          {contributors.length
            ? <ul className="contributors">{contributors.map(([name, count]) =>
                <li key={name}><span>{name}</span><strong>{tileCount(count)}</strong></li>)}</ul>
            : <p>Completed tiles will appear by worker name.</p>}
        </section>
      </aside>
    </div>
  </>;
}

function ShareLink() {
  const [copied, setCopied] = useState(false);
  const field = useRef<HTMLInputElement>(null);
  async function copy() {
    const input = field.current;
    if (!input) return;
    try {
      await navigator.clipboard.writeText(input.value);
      setCopied(true);
    } catch {
      input.focus();
      input.select();
    }
  }
  return <div className="share">
    <input ref={field} readOnly value={window.location.href} aria-label="Render link"
      onFocus={(event) => event.currentTarget.select()} />
    <button type="button" onClick={copy}>{copied ? 'Copied' : 'Copy link'}</button>
  </div>;
}

function WorkerPanel({ id, complete }: { id: string; complete: boolean }) {
  const [name, setName] = useState(window.matchMedia('(pointer: coarse)').matches ? 'Phone' : 'Laptop');
  const [paced, setPaced] = useState(true);
  const [active, setActive] = useState(false);
  const [status, setStatus] = useState('');
  const [completed, setCompleted] = useState(0);
  const [error, setError] = useState('');
  const session = useRef<AbortController>(null);
  useEffect(() => () => session.current?.abort(), []);
  useEffect(() => {
    if (complete) session.current?.abort();
  }, [complete]);

  function join(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (session.current && !session.current.signal.aborted) return;
    const controller = new AbortController();
    session.current = controller;
    setError('');
    setCompleted(0);
    setStatus('Joining…');
    setActive(true);
    void contribute(id, name.trim(), paced, controller.signal, (nextStatus, count) => {
      if (controller.signal.aborted) return;
      setStatus(nextStatus);
      setCompleted(count);
    }).catch((failure: unknown) => {
      if (!controller.signal.aborted) {
        controller.abort();
        setError(errorMessage(failure));
        setStatus('');
        setActive(false);
      }
    });
  }

  function disconnect() {
    session.current?.abort();
    setActive(false);
    setStatus('Disconnected. Unfinished tiles can be reclaimed when their lease expires.');
  }

  return <section className="panel body-panel worker-panel" aria-labelledby="device-heading">
    <h2 id="device-heading">This device</h2>
    <form onSubmit={join}>
      <label>Worker name
        <input value={name} onChange={(event) => setName(event.target.value)} disabled={active || complete}
          maxLength={60} required />
      </label>
      <label className="check"><input type="checkbox" checked={paced} disabled={active || complete}
        onChange={(event) => setPaced(event.target.checked)} /> Slow demo</label>
      <p className="hint">Adds a short pause per tile so you can see work move between devices.</p>
      {active && !complete
        ? <button type="button" onClick={disconnect}>Disconnect this worker</button>
        : <button className="primary" disabled={complete || !name.trim()}>Join as worker</button>}
    </form>
    {error && <p className="notice" role="alert">{error}</p>}
    <div className="worker-status" role="status">
      {complete ? 'Render complete' : status || 'Ready to join'}
      {completed > 0 && <span>{tileCount(completed)} sent from this device</span>}
    </div>
  </section>;
}

function RenderCanvas({ job, tiles }: { job: Job; tiles: TileResult[] }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const painted = useRef(0);
  const maxIterations = job.render.maxIterations;
  const palette = useMemo(() => Array.from({ length: maxIterations + 1 }, (_, count) => {
    if (count === maxIterations) return [7, 19, 24];
    const tone = Math.min(1, Math.log2(count + 1) / Math.log2(maxIterations + 1));
    return [Math.round(23 + 227 * tone ** 2.7), Math.round(60 + 184 * tone), Math.round(74 + 116 * tone)];
  }), [maxIterations]);

  useEffect(() => {
    const context = canvas.current?.getContext('2d');
    if (!context) return;
    for (const { tile, iterations } of tiles.slice(painted.current)) {
      const bytes = atob(iterations);
      const image = context.createImageData(tile.width, tile.height);
      for (let pixel = 0; pixel < tile.width * tile.height; pixel++) {
        const count = bytes.charCodeAt(pixel * 2) | (bytes.charCodeAt(pixel * 2 + 1) << 8);
        const [red, green, blue] = palette[count];
        image.data.set([red, green, blue, 255], pixel * 4);
      }
      context.putImageData(image, tile.x, tile.y);
    }
    painted.current = tiles.length;
  }, [palette, tiles]);

  return <div className="render-surface">
    <canvas ref={canvas} width={job.render.width} height={job.render.height}
      role="img" aria-label="Mandelbrot fractal assembled from the completed tiles" />
    {tiles.length === 0 && <span className="empty-render">Waiting for the first tile</span>}
  </div>;
}

createRoot(document.getElementById('root')!).render(<App />);
