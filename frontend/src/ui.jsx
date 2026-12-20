import React, { useEffect, useId, useRef } from 'react';

const paths = {
  mesh: 'M12 3 21 8v8l-9 5-9-5V8l9-5Zm0 9 9-4M12 12 3 8m9 4v9M7.5 5.5l9 5v8',
  home: 'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
  files: 'M20 7H10L8 4H4a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h16a1 1 0 0 0 1-1V8a1 1 0 0 0-1-1Z',
  chart: 'M4 3v17h17M8 16v-4m5 4V8m5 8V5',
  nodes: 'M9 4h6v5H9zM3 15h6v5H3zm12 0h6v5h-6zM12 9v3m-6 3v-3h12v3',
  monitor: 'M3 4h18v13H3zM8 21h8m-4-4v4',
  clock: 'M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Zm0-15v5l3 2',
  plus: 'M12 5v14M5 12h14',
  arrow: 'M5 12h14m-6-6 6 6-6 6',
  link: 'M10 13a4 4 0 0 0 6 0l4-4a4 4 0 0 0-6-6l-2 2m2 6a4 4 0 0 0-6 0l-4 4a4 4 0 0 0 6 6l2-2',
  power: 'M12 3v9m5-7a8 8 0 1 1-10 0',
  upload: 'M12 16V3m-5 5 5-5 5 5M4 15v5h16v-5',
  x: 'm6 6 12 12M18 6 6 18',
  file: 'M14 2H5v20h14V7zM14 2v6h5M8 13h8m-8 4h8',
  check: 'm5 12 4 4L19 6',
  activity: 'M3 12h4l3-7 4 14 3-7h4',
  chevron: 'm9 5 7 7-7 7',
  copy: 'M9 9h12v12H9zM5 15H3V3h12v2',
  pause: 'M9 5v14m6-14v14',
  play: 'm8 5 12 7-12 7V5Z',
  lock: 'M5 10h14v11H5zM8 10V6a4 4 0 1 1 8 0v4m-4 4v3',
};

export function Icon({ name, size = 20, className }) {
  return <svg className={className} width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor"
    strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={paths[name]} /></svg>;
}

export function Brand() {
  return <a href="#overview" className="brand"><span className="brand-icon"><Icon name="mesh" size={25} /></span>
    <span>Workmesh<small>Distributed compute</small></span></a>;
}

export const numbers = new Intl.NumberFormat();
const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });
export const formatDate = (instant) => dateFormat.format(new Date(instant));
export const operationName = { COUNT: 'Count', SUM: 'Sum', AVERAGE: 'Average' };

export function Badge({ kind = 'neutral', children }) {
  return <span className={`badge ${kind}`}><span />{children}</span>;
}

export function JobBadge({ status }) {
  const states = {
    QUEUED: ['amber', 'Queued'], RUNNING: ['blue', 'Running'], COMPLETED: ['green', 'Completed'],
    CANCELLED: ['neutral', 'Cancelled'],
  };
  const [kind, label] = states[status];
  return <Badge kind={kind}>{label}</Badge>;
}

export function Metric({ icon, label, value, note, tone = 'green' }) {
  return <div className="panel metric"><div className="metric-heading"><span className={`metric-icon ${tone}`}>
    <Icon name={icon} size={17} /></span><span>{label}</span></div>
    <strong>{value ?? '—'}</strong><span className="muted">{note}</span></div>;
}

export function Empty({ icon, title, description, action }) {
  return <div className="empty"><span className="empty-icon"><Icon name={icon} size={24} /></span>
    <strong>{title}</strong><p>{description}</p>{action}</div>;
}

export function ErrorText({ children }) {
  return children ? <p className="notice error" role="alert">{children}</p> : null;
}

export function Modal({ title, description, onClose, children, wide }) {
  const ref = useRef(null);
  const titleId = useId();
  useEffect(() => { ref.current.showModal(); }, []);
  return <dialog ref={ref} aria-labelledby={titleId} onClose={onClose} className={`dialog ${wide ? 'dialog-wide' : ''}`}>
    <header className="dialog-head"><div><h2 id={titleId}>{title}</h2>{description && <p className="muted">{description}</p>}</div>
      <button type="button" className="btn icon-btn" aria-label="Close dialog" onClick={onClose}><Icon name="x" /></button>
    </header>{children}
  </dialog>;
}

export function MeshGraphic({ online = 0 }) {
  return <div className="mesh-graphic" aria-hidden="true">
    <div className="mesh-ring ring-1" /><div className="mesh-ring ring-2" /><div className="mesh-ring ring-3" />
    <div className="mesh-line line-1" /><div className="mesh-line line-2" /><div className="mesh-line line-3" />
    <div className="mesh-center"><Icon name="mesh" size={40} /></div>
    {[0, 1, 2].map((index) => <div key={index} className={`mesh-node node-${index + 1} ${online > index ? 'node-online' : ''}`}>
      <Icon name="monitor" size={18} /></div>)}
  </div>;
}
