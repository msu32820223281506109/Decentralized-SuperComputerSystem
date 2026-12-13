import React, { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { OwnerApp } from './owner.jsx';
import { WorkerApp } from './worker.jsx';
import './style.css';

function readRoute() {
  const [view, query] = location.hash.slice(1).split('?');
  return { view: view || 'overview', invite: new URLSearchParams(query).get('invite') ?? '' };
}

function App() {
  const [route, setRoute] = useState(readRoute);
  useEffect(() => {
    const update = () => setRoute(readRoute());
    window.addEventListener('hashchange', update);
    return () => window.removeEventListener('hashchange', update);
  }, []);

  return route.view === 'worker' ? <WorkerApp invite={route.invite} /> : <OwnerApp view={route.view} />;
}

createRoot(document.getElementById('root')).render(<App />);
