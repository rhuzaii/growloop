import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './app/App';
import './styles/index.css';

async function enableMocks(): Promise<void> {
  // Checked inline on import.meta.env so production builds drop the mock code entirely (no mocks in prod paths).
  if (!(import.meta.env.DEV && import.meta.env.VITE_ENABLE_MSW === 'true')) return;
  const { worker } = await import('./mocks/browser');
  await worker.start({ onUnhandledFrame: 'bypass' });
}

void enableMocks().then(() => {
  const container = document.getElementById('root');
  if (!container) throw new Error('Root element #root not found');
  createRoot(container).render(
    <StrictMode>
      <App />
    </StrictMode>,
  );
});
