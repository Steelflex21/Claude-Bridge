import { EvenApp, TextContainerProperty, GestureType } from '@evenrealities/even_hub_sdk';

const BRIDGE = 'http://127.0.0.1:3010';
const POLL_MS = 30_000;

const app = new EvenApp();

const headerProp = new TextContainerProperty('header');
const bodyProp   = new TextContainerProperty('body');

let polling: ReturnType<typeof setInterval> | null = null;

async function fetchModel(): Promise<{ header: string; tagline: string } | null> {
  try {
    const r = await fetch(`${BRIDGE}/model-data`);
    if (!r.ok) return null;
    return await r.json();
  } catch {
    return null;
  }
}

async function nextModel(): Promise<void> {
  try {
    await fetch(`${BRIDGE}/next-model`, { method: 'POST' });
  } catch {}
}

async function refresh() {
  const data = await fetchModel();
  if (!data) {
    headerProp.setText('Bridge offline');
    bodyProp.setText('Start Claude Bridge on your phone.');
    updateStatus('Bridge offline — start Claude Bridge (port 3010).');
    return;
  }
  headerProp.setText(data.header);
  bodyProp.setText(data.tagline);
  updateStatus(`Active: ${data.header}`);
}

function updateStatus(msg: string) {
  const el = document.getElementById('status');
  if (el) el.textContent = msg;
}

app.onReady(async () => {
  await refresh();
  polling = setInterval(refresh, POLL_MS);

  app.onGesture(async (gesture: GestureType) => {
    if (gesture === GestureType.SWIPE_LEFT || gesture === GestureType.SWIPE_RIGHT) {
      await nextModel();
      await refresh();
    }
  });
});
