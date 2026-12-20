import React, { useEffect, useId, useRef, useState } from 'react';
import { api, errorMessage } from './api.js';
import { ErrorText, Icon, JobBadge, Modal, numbers, operationName } from './ui.jsx';

const MAX_UPLOAD_BYTES = 100 * 1024 * 1024;
const FILE_EXTENSIONS = ['csv', 'tsv', 'xls', 'xlsx', 'xlsm', 'ods'];
const fileKey = (file) => `${file.name}:${file.size}:${file.lastModified}`;

function SelectField({ label, children, ...props }) {
  const id = useId();
  return <div className="select-field"><label htmlFor={id}>{label}</label><select id={id} {...props}>{children}</select></div>;
}

export function AnalysisDialog({ token, datasets, dataset: initialDataset, onClose, onUpload, onCreated }) {
  const [dataset, setDataset] = useState(initialDataset ?? null);
  const [files, setFiles] = useState([]);
  const [operation, setOperation] = useState('COUNT');
  const [valueColumn, setValueColumn] = useState('');
  const [groupBy, setGroupBy] = useState('');
  const [schedulingMode, setSchedulingMode] = useState('ADAPTIVE');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [dragging, setDragging] = useState(false);

  function addFiles(incoming) {
    const selected = [...new Map([...files, ...incoming].map((file) => [fileKey(file), file])).values()];
    if (selected.some((file) => !FILE_EXTENSIONS.includes(file.name.split('.').pop().toLowerCase()) || !file.name.includes('.'))) {
      setError('Choose CSV, TSV, XLS, XLSX, XLSM, or ODS files.');
      return;
    }
    if (selected.length > 5 || selected.reduce((size, file) => size + file.size, 0) > MAX_UPLOAD_BYTES) {
      setError('Choose up to five data files totaling 100 MiB or less.');
      return;
    }
    setFiles(selected);
    setError('');
  }

  function useDataset(selected) {
    setDataset(selected);
    setValueColumn('');
    setGroupBy('');
    setError('');
  }

  async function upload(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    const data = new FormData();
    files.forEach((file) => data.append('files', file));
    try {
      useDataset(await api('/datasets', { method: 'POST', token, data }));
      setFiles([]);
      onUpload();
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  }

  async function start(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    const data = { datasetId: dataset.id, operation, schedulingMode };
    if (operation !== 'COUNT') data.valueColumn = valueColumn;
    if (groupBy) data.groupBy = groupBy;
    try {
      onCreated(await api('/jobs', { method: 'POST', token, data }));
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  }

  return <Modal title="New analysis" description={dataset ? 'Choose how the worker pool should analyze these rows.' : 'Upload data files together or reuse a recent dataset.'} onClose={onClose}>
    {dataset ? <form className="form-stack dialog-body" onSubmit={start}>
      <div className="selected-dataset"><Icon name="file" /><div><strong>Dataset #{dataset.id.slice(0, 8)}</strong>
        <small>{numbers.format(dataset.rowCount)} rows · {dataset.fileCount} {dataset.fileCount === 1 ? 'file' : 'files'}</small></div>
        <button type="button" className="btn secondary mini" disabled={busy} onClick={() => useDataset(null)}>Change</button>
      </div>
      <SelectField label="Operation" value={operation} onChange={(event) => setOperation(event.target.value)}>
        <option value="COUNT">Count rows</option><option value="SUM">Sum a column</option><option value="AVERAGE">Average a column</option>
      </SelectField>
      {operation !== 'COUNT' && <SelectField label="Value column" required value={valueColumn} onChange={(event) => setValueColumn(event.target.value)}>
        <option value="">Choose a column</option>{dataset.columns.map((column) => <option key={column}>{column}</option>)}
      </SelectField>}
      <SelectField label="Group results by" value={groupBy} onChange={(event) => setGroupBy(event.target.value)}>
        <option value="">Entire dataset</option>{dataset.columns.map((column) => <option key={column}>{column}</option>)}
      </SelectField>
      <SelectField label="Scheduling" value={schedulingMode} onChange={(event) => setSchedulingMode(event.target.value)}>
        <option value="ADAPTIVE">Adaptive · adjusts to worker speed</option><option value="FIXED">Fixed · up to four batches per claim</option>
      </SelectField>
      <ErrorText>{error}</ErrorText>
      <div className="dialog-actions"><button className="btn primary" disabled={busy}>{busy ? 'Queuing…' : 'Start analysis'}<Icon name="arrow" size={17} /></button></div>
    </form> : <form className="form-stack dialog-body" onSubmit={upload}>
      <label className={`dropzone ${dragging ? 'dragging' : ''}`} onDragOver={(event) => { event.preventDefault(); setDragging(true); }}
        onDragLeave={() => setDragging(false)} onDrop={(event) => {
          event.preventDefault(); setDragging(false); if (!busy) addFiles(event.dataTransfer.files);
        }}>
        <input className="sr-only" type="file" accept={FILE_EXTENSIONS.map((extension) => `.${extension}`).join(',')}
          multiple aria-label="Choose data files" disabled={busy}
          onChange={(event) => { addFiles(event.target.files); event.target.value = ''; }} />
        <Icon name="upload" size={24} /><strong>Choose data files or drop them here</strong>
        <span>CSV, TSV, Excel, or ODS. Up to five files and 100 MiB total.</span>
        <span>Workbooks use the first worksheet. Use matching column names in every file.</span>
      </label>
      {!!files.length && <ul className="selected-files">{files.map((file) => <li key={fileKey(file)}><Icon name="file" size={17} /><span>{file.name}</span>
        <button type="button" className="btn icon-btn" disabled={busy} aria-label={`Remove ${file.name}`}
          onClick={() => setFiles(files.filter((selected) => fileKey(selected) !== fileKey(file)))}><Icon name="x" size={15} /></button></li>)}</ul>}
      {!!datasets.length && <SelectField label="Or use a recent dataset" value="" disabled={busy} onChange={(event) => useDataset(datasets.find(({ id }) => id === event.target.value) ?? null)}>
        <option value="">Choose a dataset</option>{datasets.map(({ id, rowCount }) => <option key={id} value={id}>Dataset #{id.slice(0, 8)} · {numbers.format(rowCount)} rows</option>)}
      </SelectField>}
      <ErrorText>{error}</ErrorText>
      <div className="dialog-actions"><button className="btn primary" disabled={!files.length || busy}>{busy ? 'Uploading…' : 'Upload & continue'}<Icon name="arrow" size={17} /></button></div>
    </form>}
  </Modal>;
}

function isLocalOnly(url) {
  const host = url.hostname.replace(/\.$/, '');
  return host === 'localhost' || host.endsWith('.localhost') || /^127(?:\.\d+){3}$/.test(host)
    || ['0.0.0.0', '[::1]', '[::]'].includes(host);
}

function shareAddress(value) {
  try {
    const url = new URL(value.trim());
    if (['http:', 'https:'].includes(url.protocol) && !url.username && !url.password && !isLocalOnly(url)) return url;
  } catch {
    // A partial address is expected while the owner types.
  }
  return null;
}

function inviteLink(address, code) {
  const url = new URL(address);
  url.hash = `worker?invite=${encodeURIComponent(code)}`;
  return url.href;
}

export function InviteDialog({ token, onClose }) {
  const [invite, setInvite] = useState(null);
  const [networkAddress, setNetworkAddress] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [copyMessage, setCopyMessage] = useState('');
  const linkInput = useRef(null);
  const currentAddress = new URL(location.href);
  const localOnly = isLocalOnly(currentAddress);
  const address = localOnly ? shareAddress(networkAddress) : currentAddress;
  const shareLink = invite && address ? inviteLink(address, invite.code) : null;
  const localLink = invite ? inviteLink(currentAddress, invite.code) : null;

  async function generate() {
    setBusy(true);
    setError('');
    setCopyMessage('');
    try {
      setInvite(await api('/worker-pool/invites', { method: 'POST', token }));
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  }

  async function copyLink() {
    const input = linkInput.current;
    if (navigator.clipboard?.writeText) {
      try {
        await navigator.clipboard.writeText(shareLink);
        setCopyMessage('Invite link copied.');
        return;
      } catch {
        // Try the copy command while the user gesture is still active.
      }
    }

    if (!input || linkInput.current !== input) return;
    const previousFocus = document.activeElement;
    input.focus({ preventScroll: true });
    input.select();
    input.setSelectionRange(0, input.value.length);
    try {
      // The Clipboard API is unavailable on ordinary HTTP network addresses.
      if (document.execCommand?.('copy')) {
        previousFocus?.focus({ preventScroll: true });
        setCopyMessage('Invite link copied.');
        return;
      }
    } catch {
      // Leave the link selected when the browser blocks automatic copying.
    }
    setCopyMessage('Link selected. Use your browser’s copy command.');
  }

  return <Modal title="Invite a worker" description="Each link can enroll one device and expires in five minutes." onClose={onClose}>
    <div className="form-stack dialog-body">
      {localOnly && <div className="invite-field">
        <label htmlFor="invite-network-address">Workmesh network address</label>
        <input id="invite-network-address" type="url" inputMode="url" autoComplete="off" spellCheck={false}
          placeholder={`http://192.168.1.10${location.port ? `:${location.port}` : ''}/`} value={networkAddress}
          aria-describedby="invite-network-hint" onChange={(event) => { setNetworkAddress(event.target.value); setCopyMessage(''); }} />
        <p className="muted" id="invite-network-hint">Enter the Workmesh address your other device can open on the same Wi-Fi. Localhost only works on this device.</p>
        {networkAddress.trim() && !address && <p className="muted">Use a full HTTP or HTTPS address with a network host.</p>}
      </div>}
      {shareLink && <div className="invite-field">
        <label htmlFor="invite-link">Invite link</label>
        <div className="field-inline">
          <input id="invite-link" ref={linkInput} readOnly value={shareLink} />
          <button type="button" className="btn secondary" onClick={copyLink}><Icon name="copy" size={17} /> Copy</button>
        </div>
      </div>}
      {invite && <p className="muted">Expires at {new Date(invite.expiresAt).toLocaleTimeString()}.</p>}
      {copyMessage && <p className="notice" role="status">{copyMessage}</p>}
      <ErrorText>{error}</ErrorText>
      <div className="dialog-actions">
        {localLink && <a className="btn secondary" href={localLink} target="_blank" rel="noreferrer">Open on this device</a>}
        <button className="btn primary" onClick={generate} disabled={busy}><Icon name="link" size={17} />{busy ? 'Generating…' : invite ? 'Generate another' : 'Generate invite'}</button>
      </div>
    </div>
  </Modal>;
}

export function JobDialog({ token, job, onClose, onCancelled }) {
  const [progress, setProgress] = useState(job);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const [confirmCancel, setConfirmCancel] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [cancelError, setCancelError] = useState('');
  const cancelled = progress.status === 'CANCELLED';
  const canCancel = progress.status === 'QUEUED' || progress.status === 'RUNNING';

  useEffect(() => {
    if (cancelled || cancelling) return;
    const controller = new AbortController();
    const options = { token, signal: controller.signal };
    let timer;
    async function read() {
      let delay = 4000;
      try {
        const next = await api(`/jobs/${job.id}`, options);
        if (controller.signal.aborted) return;
        setProgress(next);
        setError('');
        if (next.status === 'CANCELLED') return;
        if (next.status === 'COMPLETED') {
          setResult(await api(`/jobs/${job.id}/results`, options));
          return;
        }
      } catch (failure) {
        if (controller.signal.aborted) return;
        setError(errorMessage(failure));
        if ([401, 403, 404].includes(failure.status)) return;
        delay = Math.max(delay, failure.retryAfter * 1000 || 0);
      }
      timer = setTimeout(read, delay);
    }
    read();
    return () => { controller.abort(); clearTimeout(timer); };
  }, [job.id, token, cancelled, cancelling]);

  async function cancelJob() {
    setCancelling(true);
    setCancelError('');
    try {
      setProgress(await api(`/jobs/${job.id}/cancel`, { method: 'POST', token }));
      setError('');
      onCancelled();
    } catch (failure) {
      setCancelError(errorMessage(failure));
    } finally {
      setCancelling(false);
    }
  }

  const percent = progress.totalBatches ? Math.round(100 * progress.completedBatches / progress.totalBatches) : 0;
  return <Modal wide title={`${operationName[job.operation]} analysis`} description={`Job #${job.id.slice(0, 8)}`} onClose={onClose}>
    <div className="dialog-body report">
      <div className="report-head"><JobBadge status={progress.status} /><span>{percent}% complete</span></div>
      <progress value={percent} max={100} aria-label="Job progress" />
      <div className="report-stats"><div><small>Batches complete</small><strong>{progress.completedBatches} / {progress.totalBatches}</strong></div>
        <div><small>Rows processed</small><strong>{numbers.format(progress.processedRows)} / {numbers.format(progress.totalRows)}</strong></div>
        <div><small>Reassigned batches</small><strong>{progress.reassignments ?? '—'}</strong></div></div>
      {!!progress.workers?.length && <section><h3>Worker contributions</h3><ul className="simple-list">
        {progress.workers.map(({ id, name, completedBatches, processedRows }) => <li key={id}><strong>{name}</strong>
          <span>{completedBatches} {completedBatches === 1 ? 'batch' : 'batches'} · {numbers.format(processedRows)} rows</span></li>)}
      </ul></section>}
      {progress.status === 'QUEUED' && <p className="notice">Waiting for an enrolled worker to claim the first batch.</p>}
      {cancelled && <p className="notice" role="status">Job cancelled. You can start a new analysis using the same dataset.</p>}
      {result && <section><h3>Combined results</h3><div className="table-scroll report-table"><table><thead><tr><th>Group</th><th>Rows</th><th>{operationName[result.operation]}</th></tr></thead>
        <tbody>{result.groups.map((group) => <tr key={group.group === null ? 'all' : `group:${group.group}`}>
          <td>{group.group === null ? 'All rows' : group.group || '(empty)'}</td><td>{numbers.format(group.rowCount)}</td><td className="numeric">{group.value ?? '—'}</td>
        </tr>)}</tbody></table></div>
        {result.skippedNumericRows > 0 && <p className="muted">{numbers.format(result.skippedNumericRows)} rows had no supported numeric value.</p>}
      </section>}
      <ErrorText>{error}</ErrorText>
      <ErrorText>{cancelError}</ErrorText>
      {canCancel && (confirmCancel ? <section className="cancel-job" aria-label="Confirm job cancellation">
        <h3>Cancel this job?</h3>
        <p className="muted">Workers will move on to other jobs. You can reuse the dataset in a new analysis.</p>
        <div className="dialog-actions">
          <button type="button" className="btn secondary" disabled={cancelling} onClick={() => {
            setConfirmCancel(false);
            setCancelError('');
          }}>Keep job</button>
          <button type="button" className="btn danger" disabled={cancelling} onClick={cancelJob}>
            {cancelling ? 'Cancelling…' : 'Confirm cancellation'}
          </button>
        </div>
      </section> : <div className="dialog-actions">
        <button type="button" className="btn danger" onClick={() => setConfirmCancel(true)}>Cancel job</button>
      </div>)}
    </div>
  </Modal>;
}

export function RemoveDialog({ token, worker, onClose, onRemoved }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function remove() {
    setBusy(true);
    setError('');
    try {
      await api(`/worker-pool/workers/${worker.id}`, { method: 'DELETE', token });
      onRemoved();
    } catch (failure) {
      setError(errorMessage(failure));
      setBusy(false);
    }
  }

  return <Modal title="Remove this device?" description={`${worker.name} will need a fresh invite to rejoin.`} onClose={onClose}>
    <div className="dialog-body"><ErrorText>{error}</ErrorText><div className="dialog-actions">
      <button className="btn secondary" onClick={onClose}>Cancel</button><button className="btn danger" disabled={busy} onClick={remove}>{busy ? 'Removing…' : 'Remove device'}</button>
    </div></div>
  </Modal>;
}
