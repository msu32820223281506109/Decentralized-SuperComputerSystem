import React, { useEffect, useState } from 'react';
import { api, errorMessage } from './api.js';
import { AnalysisDialog, InviteDialog, JobDialog, RemoveDialog } from './dialogs.jsx';
import { Badge, Brand, Empty, ErrorText, Icon, JobBadge, MeshGraphic, Metric, formatDate, numbers, operationName } from './ui.jsx';

const OWNER_SESSION = 'workmesh.owner';
const navigation = [
  { id: 'overview', label: 'Overview', icon: 'home' },
  { id: 'datasets', label: 'Datasets', icon: 'files' },
  { id: 'jobs', label: 'Job history', icon: 'chart' },
  { id: 'pool', label: 'Worker pool', icon: 'nodes' },
];

function storedSession() {
  try {
    const session = JSON.parse(sessionStorage.getItem(OWNER_SESSION));
    return session?.accessToken && Date.parse(session.expiresAt) > Date.now() ? session : null;
  } catch {
    return null;
  }
}

export function OwnerApp({ view }) {
  const [session, setSession] = useState(storedSession);
  const [sessionMessage, setSessionMessage] = useState('');

  function signIn(auth, username) {
    const next = { ...auth, username };
    sessionStorage.setItem(OWNER_SESSION, JSON.stringify(next));
    setSessionMessage('');
    setSession(next);
  }

  function signOut(expired = false) {
    sessionStorage.removeItem(OWNER_SESSION);
    setSessionMessage(expired ? 'Your session expired. Sign in to reconnect.' : '');
    setSession(null);
  }

  if (!session) {
    return <>
      <header className="topbar"><Brand /></header>
      <SignIn onSuccess={signIn} message={sessionMessage} />
    </>;
  }

  const page = navigation.find((item) => item.id === view) ?? navigation[0];
  return <div className="app-shell">
    <aside className="sidebar">
      <Brand />
      <nav className="navigation" aria-label="Owner workspace">
        {navigation.map(({ id, label, icon }) => <a key={id} href={`#${id}`} aria-current={page.id === id ? 'page' : undefined}>
          <Icon name={icon} size={18} /><span>{label}</span>{page.id === id && <i />}
        </a>)}
      </nav>
      <div className="sidebar-bottom">
        <a href="#worker" className="worker-link"><Icon name="monitor" size={19} /> Worker console <Icon name="arrow" size={15} /></a>
        <button type="button" className="sign-out" onClick={() => signOut()}><Icon name="power" size={17} /> Sign out</button>
      </div>
    </aside>
    <div className="workspace">
      <header className="topbar">
        <div className="breadcrumb"><span>Workspace</span><Icon name="chevron" size={13} /><strong>{page.label}</strong></div>
        <div className="profile"><span className="avatar"><Icon name="mesh" size={15} /></span>
          <span>{session.username}</span></div>
      </header>
      <Dashboard key={session.accessToken} page={page.id} token={session.accessToken} onExpire={() => signOut(true)} />
    </div>
  </div>;
}

function SignIn({ onSuccess, message }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function submit(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    try {
      const auth = await api('/auth/login', { method: 'POST', data: { username: username.trim(), password } });
      onSuccess(auth, username.trim());
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  }

  return <main className="content welcome">
    <section className="welcome-hero">
      <div><span className="overline"><Icon name="nodes" size={17} /> Distributed data analysis</span>
        <h1>Analyze data<br className="desktop-break" /> across devices.</h1>
        <p>Upload a dataset, connect your workers, and watch them process batches together.</p>
        <MeshGraphic />
      </div>
    </section>
    <section className="panel auth-card">
      <span className="metric-icon green"><Icon name="lock" size={21} /></span>
      <h2>Owner sign in</h2>
      <p className="muted">Manage datasets, jobs, and connected devices.</p>
      {message && <p className="notice" role="status">{message}</p>}
      <form className="form-stack" onSubmit={submit}>
        <label>Username<input autoComplete="username" placeholder="Enter your username"
          value={username} onChange={(event) => setUsername(event.target.value)} required maxLength={128} /></label>
        <label>Password<input type="password" autoComplete="current-password" placeholder="Enter your password"
          value={password} onChange={(event) => setPassword(event.target.value)} required maxLength={128} /></label>
        <ErrorText>{error}</ErrorText>
        <button className="btn primary full" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}<Icon name="arrow" size={17} /></button>
      </form>
      <a href="#worker" className="auth-worker">Joining with an invite? <strong>Open worker console</strong><Icon name="arrow" size={15} /></a>
    </section>
  </main>;
}

function Dashboard({ page, token, onExpire }) {
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  const [modal, setModal] = useState(null);

  useEffect(() => {
    const controller = new AbortController();
    let timer;
    async function read() {
      const options = { token, signal: controller.signal };
      try {
        const [jobs, pool, datasets] = await Promise.all([
          api('/jobs?limit=50', options), api('/worker-pool', options), api('/datasets?limit=50', options),
        ]);
        if (controller.signal.aborted) return;
        setData({ jobs, pool, datasets });
        setError('');
      } catch (failure) {
        if (controller.signal.aborted) return;
        if (failure.status === 401) { onExpire(); return; }
        setError(errorMessage(failure));
        if (failure.retryAfter) {
          timer = setTimeout(read, Math.max(6000, failure.retryAfter * 1000));
          return;
        }
      }
      timer = setTimeout(read, 6000);
    }
    read();
    return () => { controller.abort(); clearTimeout(timer); };
  }, [token, refresh, onExpire]);

  const close = () => setModal(null);
  const reload = () => setRefresh((count) => count + 1);
  const analyze = (dataset) => setModal({ kind: 'analysis', dataset });
  const invite = () => setModal({ kind: 'invite' });
  const openJob = (job) => setModal({ kind: 'job', job });
  const jobs = data?.jobs ?? [];
  const pool = data?.pool;
  const datasets = data?.datasets ?? [];
  const titles = {
    overview: ['Compute overview', 'Run data analysis and see what your devices are processing.'],
    datasets: ['Datasets', 'Browse your recent uploads and start a new analysis from an existing dataset.'],
    jobs: ['Job history', 'Track progress and open completed reports for your latest 50 jobs.'],
    pool: ['Worker pool', 'Invite devices once and see which ones are available for new jobs.'],
  };

  return <main className="content">
    <header className="page-heading"><div><h1>{titles[page][0]}</h1><p>{titles[page][1]}</p></div>
      {page === 'pool' ? <button className="btn primary" onClick={invite}><Icon name="link" size={17} /> Invite worker</button>
        : <button className="btn primary" onClick={() => analyze()}><Icon name="plus" size={19} /> New analysis</button>}
    </header>
    <ErrorText>{error}</ErrorText>
    {page === 'overview' && <>
      <section className="pool-banner">
        <div><Badge kind={pool?.onlineWorkers ? 'green' : 'neutral'}>{pool?.onlineWorkers ? 'Pool online' : data ? 'Waiting for workers' : 'Worker pool'}</Badge>
          <h2>Your devices, one worker pool</h2>
          <p>Enrolled devices automatically pick up batches while their worker console is running.</p>
          <button className="btn secondary" onClick={invite}><Icon name="link" size={16} /> Invite a device <Icon name="arrow" size={15} /></button>
        </div><MeshGraphic online={pool?.onlineWorkers} />
      </section>
      <div className="metrics">
        <Metric icon="monitor" label="Workers online" value={pool?.onlineWorkers} note={pool ? `${pool.workers.length} enrolled` : 'Loading pool'} />
        <Metric icon="activity" label="Open jobs" tone="blue" value={data && jobs.filter(({ status }) => status === 'QUEUED' || status === 'RUNNING').length} note="Queued or running in recent jobs" />
        <Metric icon="check" label="Completed jobs" tone="violet" value={data && jobs.filter(({ status }) => status === 'COMPLETED').length} note="In the latest 50 jobs" />
      </div>
      <div className="overview-grid">
        <JobsPanel jobs={jobs.slice(0, 6)} loaded={!!data} openJob={openJob} recent />
        <WorkersPanel pool={pool} compact />
      </div>
    </>}
    {page === 'jobs' && <JobsPanel jobs={jobs} loaded={!!data} openJob={openJob} />}
    {page === 'datasets' && <DatasetsPanel datasets={datasets} loaded={!!data} analyze={analyze} />}
    {page === 'pool' && <WorkersPanel pool={pool} onRemove={(worker) => setModal({ kind: 'remove', worker })} />}
    {modal?.kind === 'analysis' && <AnalysisDialog token={token} datasets={datasets} dataset={modal.dataset}
      onClose={close} onUpload={reload} onCreated={(job) => { reload(); openJob(job); }} />}
    {modal?.kind === 'invite' && <InviteDialog token={token} onClose={close} />}
    {modal?.kind === 'job' && <JobDialog token={token} job={modal.job} onClose={close} onCancelled={reload} />}
    {modal?.kind === 'remove' && <RemoveDialog token={token} worker={modal.worker} onClose={close}
      onRemoved={() => { reload(); close(); }} />}
  </main>;
}

function PanelHeading({ title, description, children }) {
  return <header className="panel-head"><div><h2>{title}</h2><p>{description}</p></div>{children}</header>;
}

function JobsPanel({ jobs, loaded, openJob, recent }) {
  return <section className="panel">
    <PanelHeading title={recent ? 'Recent jobs' : 'Analysis jobs'} description="Processing and results">
      {recent && <a className="text-link" href="#jobs">View history <Icon name="arrow" size={15} /></a>}
    </PanelHeading>
    {jobs.length ? <div className="table-scroll"><table><thead><tr><th>Job</th><th>Status</th><th>Batches</th><th><span className="sr-only">Open</span></th></tr></thead>
      <tbody>{jobs.map((job) => <tr key={job.id}><td><strong>{operationName[job.operation]} analysis</strong><small>#{job.id.slice(0, 8)} · {formatDate(job.createdAt)}</small></td>
        <td><JobBadge status={job.status} /></td><td className="numeric">{numbers.format(job.completedBatches)} / {numbers.format(job.totalBatches)}</td>
        <td><button className="btn icon-btn" aria-label={`Open ${operationName[job.operation]} job ${job.id.slice(0, 8)}`} onClick={() => openJob(job)}><Icon name="chevron" size={17} /></button></td></tr>)}</tbody>
    </table></div> : <Empty icon="chart" title={loaded ? 'No analysis jobs yet' : 'Loading jobs…'} description={loaded ? 'Start a new analysis to send batches to your worker pool.' : ''} />}
  </section>;
}

function WorkersPanel({ pool, compact, onRemove }) {
  const workers = compact ? pool?.workers.slice(0, 5) : pool?.workers;
  return <section className="panel">
    <PanelHeading title="Device status" description={pool ? `${pool.onlineWorkers} online · ${pool.workers.length} enrolled` : 'Worker pool availability'}>
      {compact && <a className="text-link" href="#pool">View pool <Icon name="arrow" size={15} /></a>}
    </PanelHeading>
    {workers?.length ? <ul className="device-list">{workers.map((worker) => <li key={worker.id}>
      <span className="metric-icon green"><Icon name="monitor" size={18} /></span>
      <div className="device-name"><strong>{worker.name}</strong><small>Last seen {formatDate(worker.lastSeenAt)}</small></div>
      <Badge kind={worker.online ? 'green' : 'neutral'}>{worker.online ? 'Online' : 'Offline'}</Badge>
      {onRemove && <button className="btn secondary mini" onClick={() => onRemove(worker)}>Remove</button>}
    </li>)}</ul> : <Empty icon="monitor" title={pool ? 'No devices enrolled' : 'Loading devices…'} description={pool ? 'Create an invite and open it on a device you want to join.' : ''} />}
  </section>;
}

function DatasetsPanel({ datasets, loaded, analyze }) {
  return <section className="panel">
    <PanelHeading title="Recent uploads" description="Up to 50 datasets" />
    {datasets.length ? <div className="table-scroll"><table><thead><tr><th>Dataset</th><th>Files</th><th>Rows</th><th>Columns</th><th><span className="sr-only">Action</span></th></tr></thead>
      <tbody>{datasets.map((dataset) => <tr key={dataset.id}><td><strong>Dataset #{dataset.id.slice(0, 8)}</strong><small>{formatDate(dataset.createdAt)}</small></td>
        <td>{dataset.fileCount}</td><td className="numeric">{numbers.format(dataset.rowCount)}</td><td title={dataset.columns.join(', ')}>{dataset.columns.length}</td>
        <td><button className="btn secondary mini" onClick={() => analyze(dataset)}>Analyze</button></td></tr>)}</tbody>
    </table></div> : <Empty icon="files" title={loaded ? 'No datasets uploaded' : 'Loading datasets…'} description={loaded ? 'Choose one or more data files when you start a new analysis.' : ''} />}
  </section>;
}
