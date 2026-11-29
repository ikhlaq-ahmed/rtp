// Line chart in plain SVG: one y-axis, 2px lines, recessive grid, legend + direct end labels (identity is never
// colour alone), crosshair tooltip on hover, and a table view for the same numbers.
const NS = 'http://www.w3.org/2000/svg';
const el = (tag, attrs = {}) => {
  const e = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v);
  return e;
};
const nice = (max) => {
  if (max <= 0) return 1;
  const p = 10 ** Math.floor(Math.log10(max));
  for (const m of [1, 2, 2.5, 5, 10]) if (m * p >= max) return m * p;
  return 10 * p;
};

/**
 * series: [{ key, label, color (css var), values: [y per x] }], xs: [x], format: { x: fn, y: fn }
 */
export function lineChart(host, { xs, series, height = 260, format = {}, yLabel = '', minY }) {
  host.innerHTML = '';
  host.classList.add('chart');
  const fx = format.x ?? ((x) => x);
  const fy = format.y ?? ((y) => y.toLocaleString());
  const legend = document.createElement('div');
  legend.className = 'legend';
  legend.innerHTML = series.map((s) => `<span><i style="background:${s.color}"></i>${s.label}</span>`).join('');
  host.append(legend);
  if (!xs.length) {
    host.insertAdjacentHTML('beforeend', '<p class="empty">No samples yet.</p>');
    return;
  }
  const W = 760;
  const H = height;
  const m = { l: 56, r: 150, t: 10, b: 28 };
  const iw = W - m.l - m.r;
  const ih = H - m.t - m.b;
  const xMax = Math.max(...xs, 1);
  const yMax = nice(Math.max(minY ?? 1, ...series.flatMap((s) => s.values.filter((v) => v != null))));
  const X = (x) => m.l + (x / xMax) * iw;
  const Y = (y) => m.t + ih - (y / yMax) * ih;

  const svg = el('svg', { viewBox: `0 0 ${W} ${H}`, role: 'img', 'aria-label': `${yLabel} over time` });
  const grid = el('g', { class: 'grid' });
  const axis = el('g', { class: 'axis' });
  for (let i = 0; i <= 4; i++) {
    const v = (yMax / 4) * i;
    grid.append(el('line', { x1: m.l, x2: m.l + iw, y1: Y(v), y2: Y(v) }));
    const t = el('text', { x: m.l - 8, y: Y(v) + 4, 'text-anchor': 'end' });
    t.textContent = fy(v);
    axis.append(t);
  }
  for (let i = 0; i <= 5; i++) {
    const v = (xMax / 5) * i;
    const t = el('text', { x: X(v), y: H - 8, 'text-anchor': 'middle' });
    t.textContent = fx(v);
    axis.append(t);
  }
  svg.append(grid, axis);

  const lines = el('g', { class: 'series' });
  const labels = [];
  for (const s of series) {
    const pts = xs.map((x, i) => [x, s.values[i]]).filter(([, v]) => v != null);
    if (!pts.length) continue;
    lines.append(el('path', { d: pts.map(([x, v], i) => `${i ? 'L' : 'M'}${X(x).toFixed(1)},${Y(v).toFixed(1)}`).join(''), stroke: s.color }));
    const [lx, lv] = pts.at(-1);
    labels.push({ x: X(lx) + 8, y: Y(lv) + 4, text: s.short ?? s.label });
  }
  svg.append(lines);
  // direct end labels, nudged apart so they never collide
  labels.sort((a, b) => a.y - b.y);
  for (let i = 1; i < labels.length; i++) if (labels[i].y - labels[i - 1].y < 14) labels[i].y = labels[i - 1].y + 14;
  for (const l of labels) {
    const t = el('text', { x: l.x, y: l.y, class: 'end-label' });
    t.textContent = l.text;
    svg.append(t);
  }

  const cross = el('line', { class: 'cross', y1: m.t, y2: m.t + ih, visibility: 'hidden' });
  const hit = el('rect', { x: m.l, y: m.t, width: iw, height: ih, fill: 'transparent' });
  svg.append(cross, hit);
  const wrap = document.createElement('div');
  wrap.style.position = 'relative';
  const tip = document.createElement('div');
  tip.className = 'tooltip';
  tip.hidden = true;
  wrap.append(svg, tip);
  host.append(wrap);

  const show = (clientX) => {
    const r = svg.getBoundingClientRect();
    const vx = ((clientX - r.left) / r.width) * W;
    const x = ((vx - m.l) / iw) * xMax;
    let i = 0;
    for (let k = 0; k < xs.length; k++) if (Math.abs(xs[k] - x) < Math.abs(xs[i] - x)) i = k;
    cross.setAttribute('x1', X(xs[i]));
    cross.setAttribute('x2', X(xs[i]));
    cross.setAttribute('visibility', 'visible');
    tip.hidden = false;
    tip.innerHTML = `<strong>${fx(xs[i])}</strong><br>` + series.map((s) =>
      `<span class="sw" style="background:${s.color}"></span>${s.label}: ${s.values[i] == null ? '–' : fy(s.values[i])}`).join('<br>');
    const px = (X(xs[i]) / W) * r.width;
    tip.style.left = `${Math.min(px + 12, r.width - 180)}px`;
    tip.style.top = '8px';
  };
  hit.addEventListener('pointermove', (e) => show(e.clientX));
  hit.addEventListener('pointerleave', () => { tip.hidden = true; cross.setAttribute('visibility', 'hidden'); });

  // the same numbers as a table (every 5th sample keeps it readable)
  const details = document.createElement('details');
  details.innerHTML = `<summary class="small muted">Show as a table</summary>`;
  const rows = xs.map((x, i) => ({ x, i })).filter((r, k) => k % 5 === 0 || k === xs.length - 1);
  details.insertAdjacentHTML('beforeend', `<div class="wrap-table"><table><thead><tr><th>${yLabel ? 'Time' : 'x'}</th>${series.map((s) => `<th class="r">${s.label}</th>`).join('')}</tr></thead><tbody>`
    + rows.map(({ x, i }) => `<tr><td>${fx(x)}</td>${series.map((s) => `<td class="r">${s.values[i] == null ? '–' : fy(s.values[i])}</td>`).join('')}</tr>`).join('')
    + '</tbody></table></div>');
  host.append(details);
}
