import {
  waitForEvenAppBridge,
  TextContainerProperty,
  TextContainerUpgrade,
  CreateStartUpPageContainer,
  OsEventTypeList,
} from '@evenrealities/even_hub_sdk';

const BRIDGE = 'http://127.0.0.1:3010';
const POLL_MS = 30_000;

let header = 'Claude Model';
let tagline = 'Connecting...';

async function fetchModel(): Promise<void> {
  try {
    const r = await fetch(`${BRIDGE}/model-data`);
    if (!r.ok) { header = 'Claude Model'; tagline = 'Bridge offline'; return; }
    const data = await r.json();
    header = data.header;
    tagline = data.tagline;
  } catch {
    header = 'Claude Model';
    tagline = 'Bridge offline. Start Claude Bridge on your phone.';
  }
}

async function cycleModel(): Promise<void> {
  try {
    await fetch(`${BRIDGE}/next-model`, { method: 'POST' });
  } catch {}
}

function render(): string {
  return `${header}\n\n${tagline}\n\nTap: switch model`;
}

async function main() {
  const statusEl = document.getElementById('status');
  const bridge = await waitForEvenAppBridge();

  await fetchModel();

  const mainText = new TextContainerProperty({
    xPosition: 0,
    yPosition: 0,
    width: 576,
    height: 288,
    borderWidth: 0,
    borderColor: 5,
    paddingLength: 4,
    containerID: 1,
    containerName: 'main',
    content: render(),
    isEventCapture: 1,
  });

  await bridge.createStartUpPageContainer(
    new CreateStartUpPageContainer({ containerTotalNum: 1, textObject: [mainText] }),
  );

  if (statusEl) statusEl.textContent = `Active: ${header}`;

  let busy = false;
  let dirty = false;
  const refresh = async () => {
    if (busy) { dirty = true; return; }
    busy = true;
    try {
      do {
        dirty = false;
        await bridge.textContainerUpgrade(
          new TextContainerUpgrade({ containerID: 1, containerName: 'main', content: render() }),
        );
        if (statusEl) statusEl.textContent = `Active: ${header}`;
      } while (dirty);
    } finally {
      busy = false;
    }
  };

  setInterval(async () => {
    await fetchModel();
    await refresh();
  }, POLL_MS);

  bridge.onEvenHubEvent((event) => {
    const te = event.textEvent;
    if (te && te.containerID === 1) {
      const isTap = te.eventType === OsEventTypeList.CLICK_EVENT || te.eventType === undefined;
      if (isTap) {
        cycleModel().then(fetchModel).then(refresh);
      }
    }
  });
}

main().catch((e) => {
  const statusEl = document.getElementById('status');
  if (statusEl) statusEl.textContent = 'Error: ' + String(e);
  console.error(e);
});
