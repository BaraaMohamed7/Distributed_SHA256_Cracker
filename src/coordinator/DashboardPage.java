package coordinator;

final class DashboardPage {
    private DashboardPage() {}

    // Embedded so the same javac and jar commands package the entire dashboard.
    static final String HTML = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="color-scheme" content="dark">
              <title>Cluster Monitor</title>
              <style>
                :root {
                  color-scheme: dark;
                  --bg: #0a1018; --surface: #101923; --line: #243343;
                  --ink: #edf5fb; --muted: #a0b2c3; --accent: #5ce6c2; --amber: #ffcf83;
                }
                * { box-sizing: border-box; }
                body { margin: 0; background: var(--bg); color: var(--ink);
                  font: 14px/1.5 system-ui, sans-serif; }
                header { border-bottom: 1px solid var(--line); background: #0e1721; }
                header > div, main { width: min(1240px, 100%); margin: auto; padding: 0 36px; }
                header > div { height: 68px; display: flex; align-items: center; justify-content: space-between; gap: 12px; }
                .brand { display: flex; align-items: center; gap: 12px; font-weight: 680; letter-spacing: .01em; }
                .mark { border: 1px solid #376353; background: #17352f; border-radius: 9px; color: var(--accent);
                  display: grid; place-items: center; width: 32px; height: 32px; font: 700 16px monospace; }
                main { padding-top: 38px; padding-bottom: 40px; }
                .heading, .panel-heading { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
                h1 { font-size: clamp(26px, 4vw, 38px); margin: 0; letter-spacing: -.035em; }
                h2 { font-size: 16px; margin: 0; font-weight: 650; }
                .muted, th, small { color: var(--muted); }
                .metric-grid, .middle { display: grid; gap: 16px; margin-top: 20px; }
                .metric-grid { grid-template-columns: 1.28fr 1fr 1fr; }
                .middle { grid-template-columns: 1.55fr 1fr; margin-bottom: 16px; }
                .panel { min-width: 0; background: var(--surface); border: 1px solid var(--line); border-radius: 13px; padding: 20px; }
                .metric-label, th { font-size: 12px; font-weight: 650; letter-spacing: .045em; }
                .metric-label { color: var(--muted); }
                .number { font-weight: 690; font-size: clamp(24px, 4vw, 37px); letter-spacing: -.05em; line-height: 1.18;
                  margin-top: 9px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
                .unit { color: var(--muted); font-size: 13px; letter-spacing: normal; font-weight: 500; }
                .accent { color: var(--accent); }
                .pill { display: inline-flex; align-items: center; gap: 7px; padding: 4px 9px; border-radius: 100px;
                  background: #202c39; color: var(--muted); font-size: 12px; white-space: nowrap; font-weight: 600; }
                .pill::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
                .pill.good { background: #12362e; color: var(--accent); }
                .pill.warn { background: #392c19; color: var(--amber); }
                canvas { width: 100%; height: 154px; display: block; margin-top: 8px; }
                .progress-value { margin: 22px 0 12px; }
                progress { width: 100%; height: 10px; appearance: none; border: 0; border-radius: 100px; background: #233240; display: block; }
                progress::-webkit-progress-bar { background: #233240; border-radius: 100px; }
                progress::-webkit-progress-value { background: var(--accent); border-radius: 100px; }
                progress::-moz-progress-bar { background: var(--accent); border-radius: 100px; }
                #coverage { margin-top: 12px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
                .workers { padding: 0; }
                .workers .panel-heading { padding: 18px 20px 14px; }
                .scroll { overflow-x: auto; }
                table { border-collapse: collapse; width: 100%; white-space: nowrap; text-align: left; font-variant-numeric: tabular-nums; }
                th, td { padding: 11px 20px; border-top: 1px solid var(--line); }
                td:first-child { font-weight: 650; }
                td small { display: block; font-weight: 450; }
                th:last-child, td:last-child { text-align: right; }
                #empty { text-align: left; color: var(--muted); padding: 24px 20px; }
                @media (max-width: 740px) {
                  header > div, main { padding-left: 17px; padding-right: 17px; }
                  main { padding-top: 24px; }
                  .middle { grid-template-columns: 1fr; }
                  .metric-grid { grid-template-columns: 1fr 1fr; gap: 10px; }
                  .metric-grid > :first-child { grid-column: 1 / -1; }
                  .panel { padding: 15px; }
                  .workers { padding: 0; }
                  table, tbody { display: block; white-space: normal; }
                  thead { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
                  tbody tr { display: grid; grid-template-columns: 1fr 1fr; gap: 13px; padding: 15px;
                    border-top: 1px solid var(--line); }
                  td, td:last-child { border: 0; padding: 0; text-align: left; overflow-wrap: anywhere; }
                  td::before { content: attr(data-label); color: var(--muted); margin-bottom: 3px;
                    display: block; font-size: 11px; font-weight: 600; }
                  #empty { grid-column: 1 / -1; padding: 4px 0; }
                  #empty::before { display: none; }
                }
              </style>
            </head>
            <body>
              <header><div>
                <div class="brand"><span class="mark" aria-hidden="true">#</span> SHA-256 Cluster</div>
                <span id="status" class="pill" role="status">Connecting</span>
              </div></header>
              <main>
                <div class="heading"><h1>Cluster monitor</h1><small id="updated">Waiting for data</small></div>
                <section class="metric-grid" aria-label="Cluster totals">
                  <div class="panel"><div class="metric-label">Aggregate throughput</div>
                    <div class="number accent"><span id="rate">0</span> <span class="unit">hashes/s</span></div></div>
                  <div class="panel"><div class="metric-label">Connected workers</div><div class="number" id="connected">0</div></div>
                  <div class="panel"><div class="metric-label">Active cores</div><div class="number" id="cores">0</div></div>
                </section>
                <section class="middle" aria-label="Search metrics">
                  <div class="panel"><div class="panel-heading"><h2>Throughput history</h2><small>Last 60 seconds</small></div>
                    <canvas id="chart" role="img" aria-label="Aggregate hashes per second over the last 60 seconds"></canvas></div>
                  <div class="panel"><h2>Keyspace searched</h2><div class="number progress-value" id="percent">0%</div>
                    <progress id="progress" max="100" value="0" aria-label="Keyspace searched"></progress>
                    <div class="muted" id="coverage">Waiting for job information</div></div>
                </section>
                <section class="panel workers" aria-labelledby="worker-heading">
                  <div class="panel-heading"><h2 id="worker-heading">Connected devices</h2></div>
                  <div class="scroll"><table>
                    <thead><tr><th scope="col">Device</th><th scope="col">IP address</th><th scope="col">Active / configured cores</th>
                      <th scope="col">Health</th><th scope="col">State</th><th scope="col">Hashes/s</th></tr></thead>
                    <tbody id="devices"><tr><td colspan="6" id="empty">Waiting for workers to connect.</td></tr></tbody>
                  </table></div>
                </section>
              </main>
              <script>
                const el = id => document.getElementById(id);
                const number = new Intl.NumberFormat('en', { maximumFractionDigits: 0 });
                const compact = new Intl.NumberFormat('en', { notation: 'compact' });
                const status = {
                  waiting: ['Waiting for workers', ''], running: ['Search running', 'good'],
                  found: ['Match found', 'good'], exhausted: ['Keyspace exhausted', 'good'], failed: ['Search failed', 'warn']
                };
                const history = [];
                const canvas = el('chart');
                const columnLabels = [...document.querySelectorAll('th')].map(header => header.textContent);
                function drawChart() {
                  const { width, height } = canvas.getBoundingClientRect();
                  const scale = window.devicePixelRatio || 1;
                  canvas.width = Math.round(width * scale); canvas.height = Math.round(height * scale);
                  const ctx = canvas.getContext('2d');
                  ctx.scale(scale, scale);
                  const left = 42, top = 11, bottom = height - 24, right = width - 9;
                  const maximum = Math.max(1, ...history);
                  ctx.font = '11px system-ui'; ctx.fillStyle = '#a0b2c3'; ctx.strokeStyle = '#243343';
                  ctx.textBaseline = 'middle';
                  for (let i = 0; i < 3; i++) {
                    const y = top + i * (bottom - top) / 2;
                    ctx.fillText(compact.format(maximum * (1 - i / 2)), 0, y);
                    ctx.beginPath(); ctx.moveTo(left, y); ctx.lineTo(right, y); ctx.stroke();
                  }
                  ctx.fillText('−60s', left, height - 8);
                  ctx.textAlign = 'right'; ctx.fillText('Now', right, height - 8);
                  if (history.length === 0) return;
                  const points = history.map((rate, i) => [right - (history.length - 1 - i) * (right - left) / 59,
                                                          bottom - rate / maximum * (bottom - top)]);
                  ctx.beginPath(); ctx.moveTo(...points[0]);
                  for (const point of points.slice(1)) ctx.lineTo(...point);
                  ctx.strokeStyle = '#5ce6c2'; ctx.lineWidth = 2; ctx.stroke();
                  ctx.beginPath(); ctx.arc(...points.at(-1), 3, 0, 2 * Math.PI);
                  ctx.fillStyle = '#5ce6c2'; ctx.fill();
                }
                function update(data) {
                  const [label, tone] = status[data.status];
                  el('status').className = 'pill ' + tone;
                  el('status').textContent = label;
                  el('updated').textContent = 'Updated ' + new Date().toLocaleTimeString();
                  el('rate').textContent = number.format(data.hashesPerSecond);
                  el('connected').textContent = number.format(data.workers.length);
                  el('cores').textContent = number.format(data.workers.reduce((sum, worker) => sum + worker.activeCores, 0));
                  const searched = BigInt(data.searched), keyspace = BigInt(data.keyspace);
                  const percent = Number(searched * 10000n / keyspace) / 100;
                  el('percent').textContent = percent.toFixed(2) + '%';
                  el('progress').value = percent;
                  el('coverage').textContent = number.format(searched) + ' / ' + number.format(keyspace) + ' candidates';
                  const rows = data.workers.map(worker => {
                    const row = document.createElement('tr');
                    const device = row.insertCell();
                    device.textContent = worker.device === 'waiting for heartbeat' ? 'Worker ' + worker.id : worker.device;
                    const identifier = document.createElement('small');
                    identifier.textContent = 'Session ' + worker.id;
                    device.append(identifier);
                    row.insertCell().textContent = worker.ip;
                    row.insertCell().textContent = worker.activeCores + ' / ' + worker.threads;
                    const heartbeat = row.insertCell();
                    const healthy = worker.heartbeatSeconds < 2;
                    const badge = document.createElement('span');
                    badge.className = 'pill ' + (healthy ? 'good' : 'warn');
                    badge.textContent = healthy ? 'Healthy' : 'Delayed';
                    const age = document.createElement('small');
                    age.textContent = worker.heartbeatSeconds.toFixed(1) + ' s since heartbeat';
                    heartbeat.append(badge, age);
                    row.insertCell().textContent = worker.state[0].toUpperCase() + worker.state.slice(1);
                    row.insertCell().textContent = number.format(worker.hashesPerSecond);
                    for (const [index, cell] of [...row.cells].entries()) cell.dataset.label = columnLabels[index];
                    return row;
                  });
                  if (!rows.length) {
                    const row = document.createElement('tr'), cell = row.insertCell();
                    cell.colSpan = 6; cell.id = 'empty';
                    cell.textContent = data.status === 'waiting' ? 'Waiting for workers to connect.' : 'No workers connected.';
                    rows.push(row);
                  }
                  el('devices').replaceChildren(...rows);
                  history.push(data.hashesPerSecond);
                  if (history.length > 60) history.shift();
                  drawChart();
                }
                async function refresh() {
                  let finished = false;
                  try {
                    const response = await fetch('/api/status', { cache: 'no-store' });
                    if (!response.ok) throw new Error('Status unavailable');
                    const data = await response.json();
                    update(data);
                    finished = ['found', 'exhausted', 'failed'].includes(data.status) && data.workers.length === 0;
                  } catch {
                    el('status').className = 'pill warn'; el('status').textContent = 'Connection lost · retrying';
                  }
                  if (!finished) setTimeout(refresh, 1000);
                }
                new ResizeObserver(drawChart).observe(canvas);
                refresh();
              </script>
            </body>
            </html>
            """;
}
