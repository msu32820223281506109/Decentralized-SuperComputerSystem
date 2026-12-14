import React, { useEffect, useState } from 'react';
import { api, errorMessage } from './api.js';
import { Badge, Brand, Empty, ErrorText, Icon, MeshGraphic, Metric, formatDate, numbers, operationName } from './ui.jsx';

const WORKER_DEVICE = 'workmesh.device';
const initialStats = { batches: 0, rows: 0, activity: [] };
const INVITE_CODE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const stateLabels = {
  starting: ['blue', 'Connecting'], waiting: ['green', 'Online · Waiting'], working: ['green', 'Processing'],
  reconnecting: ['amber', 'Reconnecting'], paused: ['neutral', 'Paused'], error: ['amber', 'Needs attention'],
};

function savedDevice() {
  try {
    const device = JSON.parse(localStorage.getItem(WORKER_DEVICE));
    return device?.name && device?.renewalKey ? device : null;
  } catch {
    return null;
  }
}

function rememberDevice(device) {
  try {
    if (device) localStorage.setItem(WORKER_DEVICE, JSON.stringify(device));
    else localStorage.removeItem(WORKER_DEVICE);
  } catch {
    // The current enrollment can still work if the browser blocks storage.
  }
}

export function WorkerApp({ invite }) {
  const [device, setDevice] = useState(savedDevice);
  const [running, setRunning] = useState(() => !!savedDevice());
  const [session, setSession] = useState(null);
  const [state, setState] = useState('starting');
  const [message, setMessage] = useState('');
  const [stats, setStats] = useState(initialStats);
  const [jobId, setJobId] = useState(null);

  useEffect(() => {
    if (!running || !device) return;
    const runtime = new Worker(new URL('./worker-runtime.js', import.meta.url), { type: 'module' });
    runtime.onmessage = ({ data }) => {
      if (data.batch) {
        const item = { ...data.batch, timestamp: new Date().toISOString() };
        setStats((current) => ({ batches: current.batches + 1, rows: current.rows + item.rows,
          activity: [item, ...current.activity].slice(0, 15) }));
        return;
      }
      setState(data.status);
      setMessage(data.message ?? '');
      setJobId(data.jobId ?? null);
      if (data.status === 'revoked') {
        rememberDevice(null);
        setDevice(null);
        setSession(null);
        setRunning(false);
      }
      if (data.status === 'error') setRunning(false);
    };
    runtime.onerror = () => {
      setState('error');
      setMessage('The browser worker could not start. Reload the page or try a different browser.');
      setRunning(false);
    };
    runtime.postMessage({ renewalKey: device.renewalKey, session });
    return () => runtime.terminate();
  }, [device, running, session]);

  function enrolled(response, name) {
    const next = { workerId: response.workerId, renewalKey: response.renewalKey, name };
    rememberDevice(next);
    setDevice(next);
    setSession({ accessToken: response.accessToken, expiresAt: response.expiresAt });
    setMessage('');
    setState('starting');
    setStats(initialStats);
    setRunning(true);
    if (invite) location.replace('#worker');
  }

  function toggle() {
    setMessage('');
    setJobId(null);
    setState(running ? 'paused' : 'starting');
    setRunning(!running);
  }

  return <div className="worker-shell">
    <header className="worker-top"><Brand /><a className="btn secondary" href="#overview">Owner console <Icon name="arrow" size={16} /></a></header>
    <main className="worker-content">
      {!device ? <div className="worker-join">
        <section className="join-hero"><div><span className="overline"><Icon name="monitor" size={18} /> Worker console</span>
          <h1>Connect this device</h1><p>Enroll once and leave this console open to help process CSV analysis batches.</p></div><MeshGraphic /></section>
        <JoinForm key={invite} invite={invite} onEnrolled={enrolled} notice={message} />
      </div> : <>
        <header className="page-heading"><div><h1>Worker console</h1><p>Keep this page open to claim available batches.</p></div>
          <button className={`btn ${running ? 'secondary' : 'primary'}`} onClick={toggle}>
            <Icon name={running ? 'pause' : 'play'} size={17} />{running ? 'Pause worker' : 'Resume worker'}</button>
        </header>
        <section className="pool-banner worker-banner"><div>
          <Badge kind={stateLabels[state]?.[0]}>{stateLabels[state]?.[1]}</Badge>
          <h2>{device.name}</h2><p>{jobId ? `Working on job #${jobId.slice(0, 8)}.` : state === 'waiting' ? 'This device will start as soon as a batch is available.' : 'Device enrolled in the worker pool.'}</p>
        </div><MeshGraphic online={['waiting', 'working'].includes(state) ? 1 : 0} /></section>
        <ErrorText>{message}</ErrorText>
        <div className="metrics worker-metrics">
          <Metric icon="check" label="Batches submitted" value={numbers.format(stats.batches)} note="This session" />
          <Metric icon="chart" label="Rows processed" value={numbers.format(stats.rows)} note="This session" tone="blue" />
        </div>
        <section className="panel"><header className="panel-head"><div><h2>Recent activity</h2><p>Completed batches from this browser session</p></div></header>
          {stats.activity.length ? <div className="table-scroll"><table><thead><tr><th>Job</th><th>Operation</th><th>Rows</th><th>Submitted</th></tr></thead>
            <tbody>{stats.activity.map((batch) => <tr key={`${batch.jobId}-${batch.batchId}-${batch.timestamp}`}>
              <td>#{batch.jobId.slice(0, 8)}<small>Batch {batch.batchId + 1}</small></td><td>{operationName[batch.operation]}</td>
              <td>{numbers.format(batch.rows)}</td><td>{formatDate(batch.timestamp)}</td></tr>)}</tbody></table></div>
            : <Empty icon="activity" title="No batches submitted yet" description="Your work will appear here as soon as the backend accepts it." />}
        </section>
      </>}
    </main>
  </div>;
}

function readInviteCode(value) {
  const input = value.trim();
  if (INVITE_CODE.test(input)) return input;

  try {
    const url = new URL(input);
    if (!['http:', 'https:'].includes(url.protocol)) return null;
    const [, query] = url.hash.split('?');
    const code = new URLSearchParams(query).get('invite') ?? url.searchParams.get('invite');
    return code && INVITE_CODE.test(code) ? code : null;
  } catch {
    return null;
  }
}

function JoinForm({ invite, onEnrolled, notice }) {
  const [name, setName] = useState('');
  const [code, setCode] = useState(invite);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function enroll(event) {
    event.preventDefault();
    const inviteCode = readInviteCode(code);
    if (!inviteCode) {
      setError('Enter a valid invite code or paste the full invite link.');
      return;
    }
    setError('');
    setBusy(true);
    try {
      const response = await api('/worker-pool/enroll', { method: 'POST', data: { code: inviteCode, name: name.trim() } });
      onEnrolled(response, name.trim());
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  }

  return <section className="panel auth-card"><span className="metric-icon green"><Icon name="monitor" size={21} /></span>
    <h2>Join the worker pool</h2><p className="muted">Give this device a name the owner will recognize.</p>
    <form className="form-stack" onSubmit={enroll}>
      <label>Device name<input value={name} onChange={(event) => setName(event.target.value)} placeholder="e.g. Lab laptop" required maxLength={60} /></label>
      <label>Invite code or link<input value={code} onChange={(event) => setCode(event.target.value)} placeholder="Paste the invite code or full link"
        required spellCheck={false} autoComplete="off" /></label>
      <ErrorText>{error || notice}</ErrorText>
      <button className="btn primary full" disabled={busy}>{busy ? 'Enrolling…' : 'Enroll device'}<Icon name="arrow" size={17} /></button>
    </form>
  </section>;
}
