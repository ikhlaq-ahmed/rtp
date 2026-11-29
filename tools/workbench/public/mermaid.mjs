// Mermaid diagrams, loaded on first use from a pinned CDN version. Offline, the diagram source is shown instead.
import { esc } from './ui.mjs';

const MERMAID = 'https://cdn.jsdelivr.net/npm/mermaid@11.4.1/dist/mermaid.esm.min.mjs';
let loading = null;
let seq = 0;

const dark = () => document.documentElement.dataset.theme === 'dark'
  || (!document.documentElement.dataset.theme && matchMedia('(prefers-color-scheme: dark)').matches);

async function mermaid() {
  if (!loading) {
    loading = import(MERMAID).then((m) => m.default).catch((e) => {
      loading = null;
      throw e;
    });
  }
  const m = await loading;
  m.initialize({
    startOnLoad: false,
    securityLevel: 'strict',
    theme: dark() ? 'dark' : 'neutral',
    fontFamily: 'Archivo, Segoe UI, sans-serif',
    er: { useMaxWidth: false },
    flowchart: { useMaxWidth: true, htmlLabels: false },
    sequence: { useMaxWidth: true },
  });
  return m;
}

/** Renders `source` into `host`. */
export async function renderDiagram(host, source) {
  host.innerHTML = '<p class="empty">Drawing…</p>';
  try {
    const m = await mermaid();
    const { svg } = await m.render(`mmd-${++seq}`, source);
    host.innerHTML = svg;
    host.classList.add('diagram');
  } catch (e) {
    host.innerHTML = `<p class="small muted">The diagram could not be drawn (${esc(e.message ?? e)}). It needs internet access to load Mermaid. Its source:</p>
      <pre class="xml">${esc(source)}</pre>`;
  }
}
