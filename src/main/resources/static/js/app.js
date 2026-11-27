/* TwinSpace — digital twin front end.
 * Loads the static building model once (/api/twin), then listens to the live
 * Server-Sent-Event feed (/api/stream) and updates the floor plans, KPIs,
 * inspector, alerts and log in place on every simulation tick. */
(() => {
  'use strict';

  const SVGNS = 'http://www.w3.org/2000/svg';
  const $ = (s, el = document) => el.querySelector(s);
  const $$ = (s, el = document) => [...el.querySelectorAll(s)];
  const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
  const fmtKw = w => (w / 1000).toFixed(w >= 10000 ? 0 : 1);

  // ------------------------------------------------------------------ state
  const S = {
    model: null,
    snap: null,
    rooms: {},        // id -> static room (with floorId)
    devices: {},      // id -> static device (with roomId)
    live: { rooms: {}, devices: {} },
    view: 'building', // 'building' or a floor id
    metric: 'temperature',
    selected: null,   // room id
    alertFilter: 'active',
    bHist: [],
    rHist: [],
    lastTick: -1,
    planRefs: [],     // rendered room element refs for the current view
    insp: null,       // inspector refs
  };

  // ------------------------------------------------------------------ colour
  const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16));
  const toHex = c => '#' + c.map(v => Math.round(v).toString(16).padStart(2, '0')).join('');
  const mix = (a, b, t) => toHex(hex(a).map((v, i) => v + (hex(b)[i] - v) * t));
  function ramp(stops, t) {
    t = clamp(t, 0, 1) * (stops.length - 1);
    const i = Math.min(Math.floor(t), stops.length - 2);
    return mix(stops[i], stops[i + 1], t - i);
  }
  const SEQ = ['#262a30', '#184f95', '#2a78d6', '#6da7ec', '#b7d3f6'];         // sequential blue, dark mode
  const DIV_COLD = ['#3a3a37', '#256abf', '#3987e5'];                           // neutral -> blue
  const DIV_HOT = ['#3a3a37', '#a8433f', '#e34948'];                            // neutral -> red
  const STATUS = { OK: '#0ca30c', INFO: '#3987e5', WARNING: '#fab219', CRITICAL: '#d03b3b' };
  const HEALTH_FILL = { OK: '#24452a', INFO: '#1f3a5c', WARNING: '#5c4714', CRITICAL: '#6a2424' };
  const LINE = { temp: '#e66767', co2: '#9085e9', occ: '#3987e5', power: '#d95926', out: '#c98500' };

  function luminance(h) {
    const [r, g, b] = hex(h).map(v => { v /= 255; return v <= .03928 ? v / 12.92 : ((v + .055) / 1.055) ** 2.4; });
    return .2126 * r + .7152 * g + .0722 * b;
  }
  const inkFor = fill => luminance(fill) > 0.32 ? '#111110' : '#f6f5f2';

  const METRICS = {
    temperature: {
      label: 'Temperature',
      color: (l) => l.temperature >= 24 ? ramp(DIV_HOT, (l.temperature - 24) / 8) : ramp(DIV_COLD, (24 - l.temperature) / 6),
      value: l => l.temperature.toFixed(1) + '°',
      sub: (l, r) => `${l.humidity.toFixed(0)}% RH · ${l.occupancy}/${r.capacity} ppl`,
      legend: () => `<div>Cooler ← 24 °C → warmer</div><div class="ramp" style="background:linear-gradient(90deg,${DIV_COLD[2]},${DIV_COLD[1]},${DIV_COLD[0]},${DIV_HOT[1]},${DIV_HOT[2]})"></div><div class="ramp-labels"><span>18°</span><span>24°</span><span>32°</span></div>`,
    },
    occupancy: {
      label: 'Occupancy',
      color: (l, r) => ramp(SEQ, l.occupancy / Math.max(1, r.capacity)),
      value: (l, r) => `${l.occupancy}`,
      sub: (l, r) => `of ${r.capacity} · ${Math.round(100 * l.occupancy / Math.max(1, r.capacity))}% full`,
      legend: () => seqLegend('Share of capacity', '0%', '100%'),
    },
    co2: {
      label: 'Air quality (CO₂)',
      color: l => ramp(SEQ, (l.co2 - 420) / 1100),
      value: l => `${l.co2}`,
      sub: l => `ppm · ${co2Label(l.co2)}`,
      legend: () => seqLegend('CO₂ concentration', '420', '1500+ ppm'),
    },
    power: {
      label: 'Power draw',
      color: l => ramp(SEQ, l.power / 9000),
      value: l => fmtKw(l.power),
      sub: l => `kW · ${l.energyKwh.toFixed(1)} kWh today`,
      legend: () => seqLegend('Electrical load', '0', '9+ kW'),
    },
    health: {
      label: 'Alert status',
      color: l => HEALTH_FILL[l.health],
      value: l => ({ OK: 'OK', INFO: 'Info', WARNING: 'Warn', CRITICAL: 'Crit' }[l.health]),
      sub: (l, r) => `${l.temperature.toFixed(1)}° · ${l.co2} ppm · ${l.occupancy} ppl`,
      legend: () => ['OK', 'INFO', 'WARNING', 'CRITICAL'].map(s =>
        `<div class="leg-row"><span class="sw" style="background:${HEALTH_FILL[s]};box-shadow:inset 0 0 0 2px ${STATUS[s]}"></span>${sevIcon(s)}${sevName(s)}</div>`).join(''),
    },
  };
  const seqLegend = (title, lo, hi) => `<div>${title}</div><div class="ramp" style="background:linear-gradient(90deg,${SEQ.join(',')})"></div><div class="ramp-labels"><span>${lo}</span><span>${hi}</span></div>`;
  const co2Label = c => c < 800 ? 'good' : c < 1000 ? 'fair' : c < 1500 ? 'poor' : 'very poor';
  const sevName = s => ({ OK: 'Normal', INFO: 'Info', WARNING: 'Warning', CRITICAL: 'Critical' }[s] || s);
  const sevIcon = (s, cls = '') => {
    const id = { OK: 'i-ok', INFO: 'i-info', WARNING: 'i-warn', CRITICAL: 'i-crit' }[s] || 'i-info';
    return `<svg class="sev-icon sev-${s} ${cls}" aria-hidden="true"><use href="#${id}"/></svg>`;
  };

  // ------------------------------------------------------------------ api
  const csrfToken = () => (document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/) || [])[1];

  async function api(method, url, body, { raw = false } = {}) {
    const headers = {};
    if (body !== undefined && !raw) headers['Content-Type'] = 'application/json';
    if (method !== 'GET' && csrfToken()) headers['X-XSRF-TOKEN'] = decodeURIComponent(csrfToken());
    const res = await fetch(url, {
      method,
      headers,
      body: body === undefined ? undefined : raw ? body : JSON.stringify(body),
    });
    if (!res.ok) {
      let msg = res.statusText;
      try { const j = await res.json(); msg = j.message || j.detail || j.error || msg; } catch (_) { /* ignore */ }
      // Signed out elsewhere (or an admin changed this account): start again at the sign-in screen.
      if (res.status === 401 && S.me && !url.startsWith('/api/auth/')) { location.reload(); }
      if (res.status === 403 && (!msg || msg === 'Forbidden')) msg = `Your role (${S.me ? S.me.roleLabel : 'guest'}) can't do that`;
      const err = new Error(msg);
      err.status = res.status;
      throw err;
    }
    return res.status === 204 ? null : res.json();
  }

  // ------------------------------------------------------------------ roles
  /** What the signed-in user may do. The server enforces the same rules; this only shapes the UI. */
  const can = {
    get operate() { return S.me && (S.me.role === 'OPERATOR' || S.me.role === 'ADMIN'); },
    get admin() { return S.me && S.me.role === 'ADMIN'; },
  };
  const act = (p) => p.catch(e => toast(e.message, true));

  let toastTimer;
  function toast(text, error = false) {
    const t = $('#toast');
    t.textContent = text;
    t.className = 'toast show' + (error ? ' error' : '');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.className = 'toast', 3200);
  }

  // ------------------------------------------------------------------ sign-in
  async function start() {
    try {
      S.me = await api('GET', '/api/auth/me');
    } catch (e) {
      if (e.status === 401) { showLogin(); return; }
      $('#stage').innerHTML = `<div class="offline-banner"><div><b>Can't reach the TwinSpace server.</b><br>Start it with <code>mvnw spring-boot:run</code> and reload.</div></div>`;
      setConn('down', 'Offline');
      return;
    }
    showUser();
    boot();
  }

  function showLogin() {
    document.body.classList.add('signed-out');
    $('#login').hidden = false;
    const form = $('#loginForm'), err = $('#loginError'), btn = $('#loginBtn');
    api('GET', '/api/auth/demo').then(d => { $('#demoAccounts').hidden = !d.demoAccounts; }).catch(() => {});
    $('#demoAccounts').addEventListener('click', e => {
      const b = e.target.closest('button[data-user]');
      if (!b) return;
      $('#loginUser').value = b.dataset.user;
      $('#loginPass').value = b.dataset.pass;
      $('#loginPass').focus();
    });
    form.onsubmit = async e => {
      e.preventDefault();
      err.textContent = '';
      btn.disabled = true;
      try {
        await api('POST', '/api/auth/login', new URLSearchParams(new FormData(form)), { raw: true });
        location.reload();
      } catch (ex) {
        err.textContent = ex.status === 401 ? ex.message : `Couldn't sign in: ${ex.message}`;
        btn.disabled = false;
        $('#loginPass').select();
      }
    };
    $('#loginUser').focus();
  }

  function showUser() {
    const me = S.me;
    document.body.classList.add('role-' + me.role.toLowerCase());
    $('#userChip').hidden = false;
    $('#userName').textContent = me.displayName || me.username;
    $('#userRole').textContent = me.roleLabel;
    $('#userRole').className = 'role-badge ' + me.role;
    $('#userAvatar').textContent = (me.displayName || me.username).split(/\s+/).map(w => w[0]).join('').slice(0, 2).toUpperCase();
    $('#userChip').title = `Signed in as ${me.username} · ${me.roleDescription}`;
    $('#logoutBtn').onclick = () => api('POST', '/api/auth/logout').catch(() => {}).then(() => location.reload());
    if (!can.operate) {
      for (const el of $$('#speedSeg button, #pauseBtn, .toggles input')) el.disabled = true;
      $('.controls').title = 'Viewers can watch the simulation; operators and admins control it';
    }
  }

  // ------------------------------------------------------------------ boot
  function indexModel(model) {
    S.model = model;
    S.rooms = {};
    S.devices = {};
    for (const f of model.floors) {
      for (const r of f.rooms) {
        S.rooms[r.id] = { ...r, floorId: f.id, floorName: f.name };
        for (const d of r.devices) S.devices[d.id] = { ...d, roomId: r.id };
      }
    }
    $('#buildingName').textContent = [model.building.name, model.building.campus].filter(Boolean).join(' · ');
  }

  async function boot() {
    try {
      indexModel(await api('GET', '/api/twin'));
    } catch (e) {
      $('#stage').innerHTML = `<div class="offline-banner"><div><b>Can't load the digital twin.</b><br>${esc(e.message)}</div></div>`;
      setConn('down', 'Offline');
      return;
    }

    const [snap, hist] = await Promise.all([api('GET', '/api/snapshot'), api('GET', '/api/history')]);
    S.bHist = hist;
    applySnapshot(snap, true);
    buildNav();
    buildMetricList();
    bindControls();
    bindAssistant();
    setView('building');
    renderInspector();
    connect();
  }

  /**
   * An admin changed the building's structure (rooms, devices, floors): fetch the new model and rebuild the
   * views, keeping the current view and selection where they still exist.
   */
  function reloadModel() {
    if (S.reloading) return S.reloading;
    S.reloading = (async () => {
      const [model, snap] = await Promise.all([api('GET', '/api/twin'), api('GET', '/api/snapshot')]);
      indexModel(model);
      if (S.selected && !S.rooms[S.selected]) { S.selected = null; S.insp = null; }
      if (typeof S.view === 'number' && !model.floors.some(f => f.id === S.view)) S.view = 'building';
      snap.tick = S.lastTick;
      applySnapshot(snap, true);
      buildNavButtons();
      if (S.view === 'manage') window.TwinAdmin?.refresh(); else setView(S.view);
      renderInspector();
      applySnapshot(snap);
    })().catch(e => toast(e.message, true)).finally(() => { S.reloading = null; });
    return S.reloading;
  }

  function connect() {
    const es = new EventSource('/api/stream');
    es.addEventListener('snapshot', ev => {
      setConn('live', 'Live');
      applySnapshot(JSON.parse(ev.data));
    });
    es.onerror = () => setConn('down', 'Reconnecting…');
  }

  function setConn(cls, text) {
    $('#conn').className = 'conn ' + cls;
    $('#connText').textContent = text;
  }

  // ------------------------------------------------------------------ snapshot
  function applySnapshot(snap, initial = false) {
    if (!initial && snap.modelVersion !== S.model.version) { reloadModel(); return; }
    const newTick = snap.tick !== S.lastTick;
    S.snap = snap;
    S.live.rooms = Object.fromEntries(snap.rooms.map(r => [r.id, r]));
    S.live.devices = Object.fromEntries(snap.devices.map(d => [d.id, d]));
    if (newTick && !initial) {
      const s = snap.summary;
      pushHist(S.bHist, { time: snap.simTime, powerKw: s.powerKw, avgTemp: s.avgTemp, occupancy: s.occupancy, outdoorTemp: snap.outdoorTemp });
      if (S.selected) {
        const l = S.live.rooms[S.selected];
        pushHist(S.rHist, { time: snap.simTime, temperature: l.temperature, humidity: l.humidity, co2: l.co2, occupancy: l.occupancy, power: l.power });
      }
    }
    S.lastTick = snap.tick;
    if (initial) return;
    if (newTick && snap.tick % 5 === 0) loadForecasts();
    if (newTick && S.view === 'analytics' && snap.tick % 15 === 0) loadAnalytics();
    renderHeader();
    renderKpis();
    updateNav();
    updatePlan();
    updateInspector();
    renderAlerts();
    renderLog();
  }

  function pushHist(arr, p) {
    if (arr.length && arr[arr.length - 1].time === p.time) return;
    arr.push(p);
    if (arr.length > 240) arr.shift();
  }

  // ------------------------------------------------------------------ header + kpis
  function renderHeader() {
    const s = S.snap;
    $('#simTime').textContent = s.simTime;
    $('#simDate').textContent = s.simDate;
    $('#outdoor').textContent = `${s.outdoorTemp.toFixed(1)} °C`;
    $$('#speedSeg button').forEach(b => b.classList.toggle('on', +b.dataset.speed === s.settings.speed));
    $('#pauseIcon').innerHTML = s.settings.paused ? '<path d="M7 5l12 7-12 7z"/>' : '<path d="M8 5v14M16 5v14"/>';
    $('#pauseBtn').setAttribute('aria-label', s.settings.paused ? 'Resume simulation' : 'Pause simulation');
    $('#smartToggle').checked = s.settings.smartMode;
    $('#heatToggle').checked = s.settings.heatwave;
    $('#evacToggle').checked = s.settings.evacuation;
    if (s.settings.paused) setConn('live', 'Paused');
  }

  function renderKpis() {
    const s = S.snap.summary;
    $('#kPower').textContent = s.powerKw.toFixed(1);
    $('#kEnergy').textContent = s.energyKwh.toFixed(0);
    $('#kCost').textContent = `≈ ₹${Math.round(s.energyKwh * 8).toLocaleString('en-IN')} at ₹8/kWh`;
    $('#kOcc').textContent = s.occupancy;
    $('#kCap').textContent = `/ ${s.capacity}`;
    $('#kOccBar').style.width = `${(100 * s.occupancy / s.capacity).toFixed(1)}%`;
    $('#kTemp').textContent = s.avgTemp.toFixed(1);
    const d = s.avgTemp - S.snap.outdoorTemp;
    $('#kTempSub').textContent = `${Math.abs(d).toFixed(1)} °C ${d < 0 ? 'below' : 'above'} outdoor`;
    $('#kCo2').textContent = s.avgCo2;
    $('#kCo2Sub').textContent = `Air quality ${co2Label(s.avgCo2)}`;
    $('#kDevOn').textContent = s.devicesOn;
    $('#kDevTotal').textContent = `/ ${s.devicesTotal} on`;
    $('#kDevFault').innerHTML = s.devicesFault ? `${sevIcon('CRITICAL')} ${s.devicesFault} faulty` : `${sevIcon('OK')} No faults`;
    const active = S.snap.alerts.filter(a => a.active);
    const crit = active.filter(a => a.severity === 'CRITICAL').length;
    const warn = active.filter(a => a.severity === 'WARNING').length;
    $('#kAlerts').textContent = s.activeAlerts;
    $('#kAlertSub').innerHTML = s.activeAlerts
      ? `${crit ? sevIcon('CRITICAL') + crit + ' critical ' : ''}${warn ? sevIcon('WARNING') + warn + ' warning' : ''}${!crit && !warn ? sevIcon('INFO') + 'Info only' : ''}`
      : `${sevIcon('OK')} All clear`;
    $('#kAlertTile').classList.toggle('has-crit', crit > 0);
    sparkline($('#kPowerSpark'), S.bHist.map(p => p.powerKw), LINE.power);
  }

  function sparkline(svg, values, color) {
    const w = svg.clientWidth || 160, h = 28;
    svg.setAttribute('viewBox', `0 0 ${w} ${h}`);
    if (values.length < 2) { svg.innerHTML = ''; return; }
    const max = Math.max(...values) * 1.1 || 1, min = 0;
    const pts = values.map((v, i) => [i / (values.length - 1) * w, h - 2 - (v - min) / (max - min) * (h - 6)]);
    const d = 'M' + pts.map(p => p.map(n => n.toFixed(1)).join(',')).join('L');
    svg.innerHTML = `<path d="${d}L${w},${h}L0,${h}Z" fill="${color}" opacity=".14"/><path d="${d}" fill="none" stroke="${color}" stroke-width="1.5" opacity=".8"/>`;
  }

  // ------------------------------------------------------------------ nav
  const NAMED_VIEWS = ['building', 'analytics', 'manage'];

  function buildNav() {
    $('#viewNav').addEventListener('click', e => {
      const b = e.target.closest('.view-btn');
      if (b) setView(NAMED_VIEWS.includes(b.dataset.view) ? b.dataset.view : +b.dataset.view);
    });
    buildNavButtons();
  }

  function buildNavButtons() {
    const floors = [...S.model.floors].sort((a, b) => b.level - a.level);
    $('#viewNav').innerHTML = `<button class="view-btn" data-view="building"><span class="vb-name">Whole building <span class="badge">3D</span></span><span class="vb-meta" data-meta="building"></span></button>` +
      `<button class="view-btn" data-view="analytics"><span class="vb-name">Analytics</span><span class="vb-meta">Patterns, history &amp; rankings</span></button>` +
      floors.map(f => `<button class="view-btn" data-view="${f.id}"><span class="vb-name">${esc(f.name)}<span data-badge="${f.id}"></span></span><span class="vb-meta" data-meta="${f.id}"></span></button>`).join('') +
      (can.admin ? `<button class="view-btn manage-btn" data-view="manage"><span class="vb-name">Manage <span class="badge">Admin</span></span><span class="vb-meta">Building, rooms, devices &amp; users</span></button>` : '');
    updateNav();
  }

  function floorStats(floor) {
    let occ = 0, cap = 0, w = 0, worst = 'OK';
    const rank = { OK: 0, INFO: 1, WARNING: 2, CRITICAL: 3 };
    for (const r of floor.rooms) {
      const l = S.live.rooms[r.id];
      occ += l.occupancy; cap += r.capacity; w += l.power;
      if (rank[l.health] > rank[worst]) worst = l.health;
    }
    const alerts = S.snap.alerts.filter(a => a.active && floor.rooms.some(r => r.id === a.roomId)).length;
    return { occ, cap, w, worst, alerts };
  }

  function updateNav() {
    $$('.view-btn').forEach(b => b.classList.toggle('on', String(S.view) === b.dataset.view));
    const s = S.snap.summary;
    const bm = $('[data-meta="building"]');
    if (bm) bm.textContent = `${S.model.floors.length} floors · ${s.occupancy} people · ${s.powerKw.toFixed(1)} kW`;
    for (const f of S.model.floors) {
      const st = floorStats(f);
      $(`[data-meta="${f.id}"]`).textContent = `${st.occ} people · ${fmtKw(st.w)} kW`;
      $(`[data-badge="${f.id}"]`).innerHTML = st.alerts ? `<span class="badge">${sevIcon(st.worst)}${st.alerts}</span>` : '';
    }
  }

  function buildMetricList() {
    const el = $('#metricList');
    el.innerHTML = Object.entries(METRICS).map(([k, m]) =>
      `<button class="metric-btn" role="radio" data-metric="${k}">${m.label}</button>`).join('');
    el.addEventListener('click', e => {
      const b = e.target.closest('.metric-btn');
      if (!b) return;
      S.metric = b.dataset.metric;
      renderMetricUi();
      updatePlan();
    });
    renderMetricUi();
  }

  function renderMetricUi() {
    $$('.metric-btn').forEach(b => {
      const on = b.dataset.metric === S.metric;
      b.classList.toggle('on', on);
      b.setAttribute('aria-checked', on);
    });
    $('#legend').innerHTML = METRICS[S.metric].legend() +
      `<div class="leg-dev"><span><i class="dd" style="background:#2fd12f"></i>On</span><span><i class="dd" style="background:#5d5d57"></i>Off</span><span><i class="dd" style="background:${STATUS.CRITICAL}"></i>Fault</span><span><i class="dd" style="background:#f0efec"></i>Person</span></div>`;
  }

  // ------------------------------------------------------------------ views
  function setView(v) {
    S.view = v;
    const stage = $('#stage');
    stage.innerHTML = '';
    S.planRefs = [];
    hideTip();
    document.body.classList.toggle('analytics-mode', v === 'analytics');
    document.body.classList.toggle('manage-mode', v === 'manage');
    if (v === 'manage') {
      $('#stageTitle').textContent = 'Manage TwinSpace';
      $('#stageSub').textContent = 'Changes apply to the live twin straight away';
      $('#stageHint').textContent = 'Admin only';
      window.TwinAdmin.render(stage);
      updateNav();
      return;
    }
    if (v === 'analytics') {
      $('#stageTitle').textContent = 'Historical analytics';
      $('#stageSub').textContent = 'From stored sensor readings, sampled every 15 simulated minutes';
      $('#stageHint').textContent = 'Hover the bars for values · click a room to inspect it';
      renderAnalyticsShell(stage);
      loadAnalytics();
      updateNav();
      return;
    }
    if (v === 'building') {
      $('#stageTitle').textContent = S.model.building.name;
      $('#stageSub').textContent = `${S.model.floors.length} floors · ${Object.keys(S.rooms).length} rooms · ${Object.keys(S.devices).length} devices`;
      $('#stageHint').textContent = 'Hover a floor to lift it · click to open';
      const wrap = document.createElement('div');
      wrap.className = 'stack-wrap';
      const stack = document.createElement('div');
      stack.className = 'stack';
      // Keep the stack the same height however many floors an admin adds.
      const sorted = [...S.model.floors].sort((a, b) => a.level - b.level);
      const gap = sorted.length > 3 ? 250 / (sorted.length - 1) : 125;
      for (const [i, f] of sorted.entries()) {
        const slab = document.createElement('div');
        slab.className = 'slab';
        const z = i * gap;
        slab.style.setProperty('--z', z + 'px');
        slab.style.transform = `translateZ(${z}px)`;
        const plan = buildPlan(f, { mini: true });
        slab.appendChild(plan);
        slab.insertAdjacentHTML('beforeend', `<div class="slab-edge"></div><div class="slab-tag"><b>${esc(f.name)}</b><span data-slab="${f.id}"></span></div>`);
        slab.addEventListener('click', () => setView(f.id));
        stack.appendChild(slab);
      }
      wrap.appendChild(stack);
      stage.appendChild(wrap);
    } else {
      const f = S.model.floors.find(x => x.id === v);
      $('#stageTitle').textContent = `${f.name}`;
      $('#stageSub').textContent = `${S.model.building.name} · Level ${f.level} · ${f.rooms.length} rooms`;
      $('#stageHint').textContent = 'Click a room to inspect and control it';
      stage.appendChild(buildPlan(f, { mini: false }));
    }
    updateNav();
    updatePlan();
  }

  function buildPlan(floor, { mini }) {
    const svg = document.createElementNS(SVGNS, 'svg');
    svg.setAttribute('viewBox', '0 0 1000 600');
    svg.setAttribute('class', 'plan');
    svg.setAttribute('role', 'img');
    svg.setAttribute('aria-label', `${floor.name} floor plan`);
    let html = `<rect class="floor-bg" x="6" y="6" width="988" height="588" rx="14"/>
      <rect class="corridor" x="12" y="266" width="976" height="68"/>
      <rect class="core" x="12" y="270" width="64" height="60" rx="4"/><text class="core-label" x="44" y="304" text-anchor="middle">Stairs</text>
      <rect class="core" x="924" y="270" width="64" height="60" rx="4"/><text class="core-label" x="956" y="304" text-anchor="middle">Lift</text>`;
    if (!mini) html += `<text class="corridor-label" x="500" y="305" text-anchor="middle">Corridor</text>`;
    svg.innerHTML = html;

    for (const r of floor.rooms) {
      const g = document.createElementNS(SVGNS, 'g');
      g.setAttribute('class', 'room');
      g.dataset.room = r.id;
      const top = r.y < 270;
      const doorY = top ? r.y + r.h : r.y;
      const cx = r.x + r.w / 2;
      // pseudo-random but stable positions for people dots
      const people = [];
      for (let i = 0; i < 40; i++) {
        const px = r.x + 16 + rand(r.id * 97 + i) * (r.w - 32);
        const py = r.y + 70 + rand(r.id * 131 + i * 7) * (r.h - 120);
        people.push(`<circle class="person" cx="${px.toFixed(1)}" cy="${py.toFixed(1)}" r="${mini ? 5 : 3.6}" fill="#f0efec" opacity="0" style="animation-delay:-${(rand(i * 13 + r.id) * 6).toFixed(2)}s"/>`);
      }
      const devs = r.devices.map((d, i) => {
        const per = Math.max(1, Math.floor((r.w - 24) / 16));
        const dx = r.x + 14 + (i % per) * 16, dy = r.y + r.h - 14 - Math.floor(i / per) * 16;
        return `<circle class="dev OFF" data-dev="${d.id}" cx="${dx}" cy="${dy}" r="${mini ? 6 : 5}"><title>${esc(d.name)}</title></circle>`;
      }).join('');
      g.innerHTML = `
        <rect class="room-fill" x="${r.x}" y="${r.y}" width="${r.w}" height="${r.h}" rx="6"/>
        <line class="door" x1="${cx - 20}" y1="${doorY}" x2="${cx + 20}" y2="${doorY}"/>
        <g class="people">${people.join('')}</g>
        ${mini ? `<text class="r-name" x="${r.x + 12}" y="${r.y + 34}" style="font-size:24px">${esc(r.code)}</text>` : `
        <text class="r-code" x="${r.x + 12}" y="${r.y + 22}">${esc(r.code)} · ${esc(r.typeLabel)}</text>
        <text class="r-name" x="${r.x + 12}" y="${r.y + 42}">${esc(r.name)}</text>
        <text class="r-value" x="${r.x + r.w - 12}" y="${r.y + r.h - 34}" text-anchor="end"></text>
        <text class="r-sub" x="${r.x + r.w - 12}" y="${r.y + r.h - 16}" text-anchor="end"></text>`}
        <g class="devs">${devs}</g>
        <rect class="room-ring" x="${r.x + 2}" y="${r.y + 2}" width="${r.w - 4}" height="${r.h - 4}" rx="5" visibility="hidden"/>`;
      g.addEventListener('click', e => { e.stopPropagation(); selectRoom(r.id); });
      g.addEventListener('mousemove', e => showTip(e, r.id));
      g.addEventListener('mouseleave', hideTip);
      svg.appendChild(g);
      S.planRefs.push({
        id: r.id, g, mini,
        fill: g.querySelector('.room-fill'),
        ring: g.querySelector('.room-ring'),
        texts: [...g.querySelectorAll('text')],
        value: g.querySelector('.r-value'),
        sub: g.querySelector('.r-sub'),
        people: [...g.querySelectorAll('.person')],
        devs: [...g.querySelectorAll('.dev')],
      });
    }
    return svg;
  }

  function rand(seed) {
    const x = Math.sin(seed * 12.9898 + 78.233) * 43758.5453;
    return x - Math.floor(x);
  }

  function updatePlan() {
    if (!S.snap) return;
    const m = METRICS[S.metric];
    for (const ref of S.planRefs) {
      const r = S.rooms[ref.id], l = S.live.rooms[ref.id];
      const fill = m.color(l, r);
      ref.fill.setAttribute('fill', fill);
      const ink = inkFor(fill);
      ref.texts.forEach(t => t.setAttribute('fill', ink));
      if (ref.value) ref.value.textContent = m.value(l, r);
      if (ref.sub) ref.sub.textContent = m.sub(l, r);
      ref.people.forEach((p, i) => {
        p.setAttribute('fill', ink);
        p.setAttribute('opacity', i < l.occupancy ? .8 : 0);
      });
      ref.devs.forEach(d => d.setAttribute('class', 'dev ' + (S.live.devices[d.dataset.dev]?.status || 'OFF')));
      if (l.health !== 'OK') {
        ref.ring.setAttribute('visibility', 'visible');
        ref.ring.setAttribute('class', 'room-ring ' + l.health);
      } else {
        ref.ring.setAttribute('visibility', 'hidden');
      }
      ref.g.classList.toggle('selected', S.selected === ref.id);
    }
    for (const f of S.model.floors) {
      const tag = $(`[data-slab="${f.id}"]`);
      if (tag) {
        const st = floorStats(f);
        tag.textContent = `${st.occ} people · ${fmtKw(st.w)} kW${st.alerts ? ` · ${st.alerts} alert${st.alerts > 1 ? 's' : ''}` : ''}`;
      }
    }
  }

  // ------------------------------------------------------------------ tooltip
  function showTip(e, id) {
    const r = S.rooms[id], l = S.live.rooms[id];
    if (!l) return;
    const tip = $('#tooltip');
    const on = r.devices.filter(d => S.live.devices[d.id]?.status === 'ON').length;
    const fault = r.devices.filter(d => S.live.devices[d.id]?.status === 'FAULT').length;
    tip.innerHTML = `<div class="tt-title">${esc(r.name)} <span class="code-chip">${esc(r.code)}</span></div>
      <div class="tt-row">Temperature <b>${l.temperature.toFixed(1)} °C</b></div>
      <div class="tt-row">Humidity <b>${l.humidity.toFixed(0)} %</b></div>
      <div class="tt-row">CO₂ <b>${l.co2} ppm</b></div>
      <div class="tt-row">Occupancy <b>${l.occupancy} / ${r.capacity}</b></div>
      <div class="tt-row">Power <b>${fmtKw(l.power)} kW</b></div>
      <div class="tt-row">Devices <b>${on} on${fault ? ` · ${fault} fault` : ''}</b></div>
      <div class="tt-row">Status <b>${sevIcon(l.health)} ${sevName(l.health)}</b></div>`;
    const host = $('.stage-panel').getBoundingClientRect();
    let x = e.clientX - host.left + 16, y = e.clientY - host.top + 16;
    if (x + 220 > host.width) x -= 240;
    if (y + 200 > host.height) y -= 210;
    tip.style.left = x + 'px';
    tip.style.top = y + 'px';
    tip.classList.add('show');
  }
  function hideTip() { $('#tooltip').classList.remove('show'); }

  // ------------------------------------------------------------------ selection + inspector
  async function selectRoom(id) {
    const r = S.rooms[id];
    if (S.view !== r.floorId) setView(r.floorId);
    S.selected = id;
    S.rHist = [];
    S.rFc = null;
    renderInspector();
    updatePlan();
    try {
      S.rHist = await api('GET', `/api/rooms/${id}/history`);
      if (S.selected === id) updateInspector();
      loadForecasts();
    } catch (e) { toast(e.message, true); }
  }

  function clearSelection() {
    S.selected = null;
    renderInspector();
    updatePlan();
  }

  function renderInspector() {
    const el = $('#inspector');
    S.insp = null;
    if (!S.selected) { renderOverview(el); return; }
    const r = S.rooms[S.selected];
    el.innerHTML = `
      <div class="insp-head">
        <div>
          <span class="code-chip">${esc(r.code)}</span>
          <h2>${esc(r.name)}</h2>
          <div class="insp-sub">${esc(r.typeLabel)} · ${esc(r.floorName)} · seats ${r.capacity}</div>
        </div>
        <div style="display:flex;gap:4px;align-items:center"><span class="health" data-i="health"></span><button class="close-btn" data-i="close" aria-label="Close room">×</button></div>
      </div>
      <div class="stat-grid">
        <div class="stat"><div class="s-label">Temperature</div><div class="s-val" data-i="temp"></div><div class="s-note" data-i="tempNote"></div></div>
        <div class="stat"><div class="s-label">Humidity</div><div class="s-val" data-i="hum"></div><div class="s-note">relative</div></div>
        <div class="stat"><div class="s-label">CO₂</div><div class="s-val" data-i="co2"></div><div class="s-note" data-i="co2Note"></div></div>
        <div class="stat"><div class="s-label">Occupancy</div><div class="s-val" data-i="occ"></div><div class="s-note" data-i="occNote"></div></div>
        <div class="stat"><div class="s-label">Power</div><div class="s-val" data-i="power"></div><div class="s-note" data-i="energy"></div></div>
        <div class="stat"><div class="s-label">Light</div><div class="s-val" data-i="lux"></div><div class="s-note" data-i="luxNote"></div></div>
      </div>
      <div class="room-alerts" data-i="alerts"></div>

      ${can.operate ? `<div class="section">
        <div class="panel-title">Controls &amp; scenarios</div>
        <div class="control-row"><div class="cr-label">AC setpoint<small>Target temperature for running ACs</small></div>
          <div class="stepper"><button data-i="spDown" aria-label="Lower setpoint">−</button><span data-i="sp"></span><button data-i="spUp" aria-label="Raise setpoint">+</button></div></div>
        <div class="control-row"><div class="cr-label">Simulate head-count<small data-i="ovNote"></small></div>
          <div class="range-wrap"><input type="range" min="0" max="${Math.round(r.capacity * 1.3)}" data-i="ov" aria-label="Simulated occupancy"><output data-i="ovOut"></output></div></div>
        <div class="control-row"><div class="cr-label">Room power<small>Switch off everything non-essential</small></div>
          <div style="display:flex;gap:6px"><button class="btn" data-i="follow">Follow timetable</button><button class="btn danger" data-i="allOff">All off</button></div></div>
      </div>` : `<div class="readonly-note">${sevIcon('INFO')}<span>You're signed in as a viewer, so this room is read-only. Operators and admins can switch devices and run scenarios.</span></div>`}

      <div class="section">
        <div class="panel-title"><span>Devices</span><span data-i="devCount" style="text-transform:none;letter-spacing:0"></span></div>
        <ul class="dev-list">${r.devices.map(d => `
          <li class="dev-row" data-dev-row="${d.id}">
            <div class="dev-ico"><svg><use href="#i-${d.type}"/></svg></div>
            <div><div class="dev-name">${esc(d.name)}</div><div class="dev-meta"><span class="dev-state"></span><span class="dev-w"></span><span>${esc(d.typeLabel)}</span></div></div>
            <div class="dev-ctl"></div>
          </li>`).join('')}</ul>
      </div>

      <div class="section">
        <div class="panel-title"><span>Outlook · next hour</span><span class="pill-note">prediction</span></div>
        <div class="room-alerts" data-i="outlook"><div class="room-alert"><span>Computing forecast…</span></div></div>
      </div>

      <div class="section">
        <div class="panel-title"><span>Live trends</span><span class="pill-note">dashed = forecast</span></div>
        <div class="charts" data-i="charts"></div>
      </div>`;

    const q = k => el.querySelector(`[data-i="${k}"]`);
    S.insp = { el, q, charts: {} };
    q('close').onclick = clearSelection;
    if (can.operate) bindRoomControls(r, q);
    el.querySelector('.dev-list').addEventListener('click', e => {
      const b = e.target.closest('button[data-act]');
      if (!b) return;
      const id = +b.closest('[data-dev-row]').dataset.devRow;
      const a = b.dataset.act;
      const req = a === 'toggle' ? api('POST', `/api/devices/${id}/power`, { on: S.live.devices[id].status !== 'ON' })
        : a === 'repair' ? api('POST', `/api/devices/${id}/repair`).then(x => { toast('Device repaired'); return x; })
        : api('POST', `/api/devices/${id}/fault`);
      act(req.then(refresh));
    });

    const charts = q('charts');
    S.insp.charts.temp = makeChart(charts, 'Temperature', '°C', [{ key: 'temperature', color: LINE.temp, name: 'Indoor' }], { ref: () => S.live.rooms[r.id].setpoint, refLabel: 'setpoint', digits: 1 });
    S.insp.charts.co2 = makeChart(charts, 'CO₂', 'ppm', [{ key: 'co2', color: LINE.co2, name: 'CO₂' }], { ref: () => 1000, refLabel: 'limit', min: 400, digits: 0 });
    S.insp.charts.occ = makeChart(charts, 'Occupancy', 'people', [{ key: 'occupancy', color: LINE.occ, name: 'People' }], { ref: () => r.capacity, refLabel: 'capacity', min: 0, digits: 0 });
    S.insp.charts.power = makeChart(charts, 'Power', 'kW', [{ key: 'power', color: LINE.power, name: 'Power', scale: 0.001 }], { min: 0, digits: 2 });
    updateInspector();
  }

  function bindRoomControls(r, q) {
    const sp = d => act(api('PUT', `/api/rooms/${r.id}/setpoint`, { value: S.live.rooms[r.id].setpoint + d }).then(refresh));
    q('spDown').onclick = () => sp(-0.5);
    q('spUp').onclick = () => sp(0.5);
    const ov = q('ov');
    ov.oninput = () => { q('ovOut').textContent = ov.value; ov.dataset.dragging = '1'; };
    ov.onchange = () => { delete ov.dataset.dragging; act(api('PUT', `/api/rooms/${r.id}/occupancy`, { value: +ov.value }).then(refresh)); };
    q('follow').onclick = () => act(api('PUT', `/api/rooms/${r.id}/occupancy`, { value: null }).then(refresh));
    q('allOff').onclick = () => act(api('POST', `/api/rooms/${r.id}/all-off`).then(res => { toast(`Switched off ${res.switchedOff} device(s)`); refresh(); }));
  }

  function refresh() {
    return api('GET', '/api/snapshot').then(s => { s.tick = S.lastTick; applySnapshot(s); });
  }

  function updateInspector() {
    if (!S.insp) { if (!S.selected) updateOverview(); return; }
    const r = S.rooms[S.selected], l = S.live.rooms[S.selected];
    const q = S.insp.q;
    q('health').innerHTML = `${sevIcon(l.health)} ${sevName(l.health)}`;
    q('temp').innerHTML = `${l.temperature.toFixed(1)}<small>°C</small>`;
    q('tempNote').textContent = `setpoint ${l.setpoint.toFixed(1)}°`;
    q('hum').innerHTML = `${l.humidity.toFixed(0)}<small>%</small>`;
    q('co2').innerHTML = `${l.co2}<small>ppm</small>`;
    q('co2Note').textContent = co2Label(l.co2);
    q('occ').innerHTML = `${l.occupancy}<small>/ ${r.capacity}</small>`;
    q('occNote').textContent = l.occupancyOverride != null ? 'scenario override' : 'from timetable';
    q('power').innerHTML = `${fmtKw(l.power)}<small>kW</small>`;
    q('energy').textContent = `${l.energyKwh.toFixed(1)} kWh today`;
    q('lux').innerHTML = `${l.lux}<small>lux</small>`;
    q('luxNote').textContent = l.lux >= 300 ? 'well lit' : l.lux >= 100 ? 'dim' : 'dark';
    if (can.operate) {
      q('sp').textContent = `${l.setpoint.toFixed(1)} °C`;
      const ov = q('ov');
      if (!ov.dataset.dragging) { ov.value = l.occupancyOverride ?? l.occupancy; q('ovOut').textContent = ov.value; }
      q('ovNote').textContent = l.occupancyOverride != null ? `Override active: ${l.occupancyOverride} people` : 'Drag to send people into the room';
      q('follow').disabled = l.occupancyOverride == null;
    }

    const ra = S.snap.alerts.filter(a => a.active && a.roomId === r.id);
    q('alerts').innerHTML = ra.map(a => `<div class="room-alert">${sevIcon(a.severity)}<div><b>${esc(a.title)}</b><span>${esc(a.message)}</span></div></div>`).join('');

    let on = 0;
    for (const d of r.devices) {
      const ld = S.live.devices[d.id];
      const row = S.insp.el.querySelector(`[data-dev-row="${d.id}"]`);
      if (ld.status === 'ON') on++;
      if (row.dataset.status !== ld.status) {
        row.dataset.status = ld.status;
        row.className = 'dev-row ' + ld.status;
        row.querySelector('.dev-state').textContent = ld.status === 'FAULT' ? 'Fault' : ld.status === 'ON' ? 'On' : 'Off';
        row.querySelector('.dev-ctl').innerHTML = !can.operate ? (d.alwaysOn ? '<span class="dev-meta">24×7</span>' : '') : ld.status === 'FAULT'
          ? `<button class="btn primary" data-act="repair">Repair</button>`
          : `<button class="link-btn" data-act="fault" title="Inject a simulated fault">fault</button>${d.alwaysOn ? '<span class="dev-meta">24×7</span>' : `<button class="switch" role="switch" aria-checked="${ld.status === 'ON'}" data-act="toggle" aria-label="Power ${esc(d.name)}"></button>`}`;
      }
      row.querySelector('.dev-w').textContent = ld.status === 'ON' ? `${ld.watts >= 1000 ? (ld.watts / 1000).toFixed(2) + ' kW' : ld.watts + ' W'}` : '';
    }
    q('devCount').textContent = `${on} of ${r.devices.length} on`;

    const fcPts = S.rFc && S.rFc.roomId === r.id ? S.rFc.points : [];
    for (const c of Object.values(S.insp.charts)) c.update(S.rHist, fcPts);
    if (S.rFc && S.rFc.roomId === r.id) {
      const html = S.rFc.insights.map(i => `<div class="room-alert">${sevIcon('INFO')}<span>${esc(i)}</span></div>`).join('');
      if (q('outlook').dataset.html !== html) { q('outlook').innerHTML = html; q('outlook').dataset.html = html; }
    }
  }

  async function loadForecasts() {
    try {
      if (S.selected) {
        const id = S.selected;
        const f = await api('GET', `/api/rooms/${id}/forecast`);
        if (S.selected === id) { S.rFc = f; updateInspector(); }
      } else if (S.ov) {
        S.bFc = await api('GET', '/api/forecast');
        updateOverview();
      }
    } catch (_) { /* transient */ }
  }

  // ------------------------------------------------------------------ overview (no room selected)
  function renderOverview(el) {
    const b = S.model.building;
    el.innerHTML = `
      <div class="insp-head"><div><span class="code-chip">BUILDING</span><h2>${esc(b.name)}</h2><div class="insp-sub">${esc(b.campus)}</div></div></div>
      <p class="overview-desc">${esc(b.description)}</p>
      <div class="section"><div class="panel-title">Floors</div><table class="floor-table"><thead><tr><th>Floor</th><th>People</th><th>Power</th><th>Avg temp</th><th>Alerts</th></tr></thead><tbody data-i="floors"></tbody></table></div>
      <div class="section"><div class="panel-title"><span>Outlook</span><span class="pill-note">prediction</span></div><div class="room-alerts" data-i="outlook"><div class="room-alert"><span>Computing forecast…</span></div></div></div>
      <div class="section"><div class="panel-title"><span>Building trends</span><span class="pill-note">dashed = forecast</span></div><div class="charts" data-i="charts"></div></div>
      <div class="section"><div class="panel-title">Hotspots</div><div class="room-alerts" data-i="hot"></div></div>`;
    const charts = el.querySelector('[data-i="charts"]');
    S.ov = {
      el,
      power: makeChart(charts, 'Total power', 'kW', [{ key: 'powerKw', color: LINE.power, name: 'Power' }], { min: 0, digits: 1 }),
      occ: makeChart(charts, 'People in building', 'people', [{ key: 'occupancy', color: LINE.occ, name: 'People' }], { min: 0, digits: 0 }),
      temp: makeChart(charts, 'Temperature', '°C', [{ key: 'avgTemp', color: LINE.temp, name: 'Indoor avg' }, { key: 'outdoorTemp', color: LINE.out, name: 'Outdoor' }], { digits: 1 }),
    };
    el.querySelector('[data-i="floors"]').addEventListener('click', e => {
      const tr = e.target.closest('tr[data-floor]');
      if (tr) setView(+tr.dataset.floor);
    });
    el.querySelector('[data-i="hot"]').addEventListener('click', e => {
      const d = e.target.closest('[data-room]');
      if (d) selectRoom(+d.dataset.room);
    });
    updateOverview();
    loadForecasts();
  }

  function updateOverview() {
    if (!S.ov || S.selected) return;
    const tb = S.ov.el.querySelector('[data-i="floors"]');
    setHtml(tb, [...S.model.floors].sort((a, b) => b.level - a.level).map(f => {
      const st = floorStats(f);
      const temps = f.rooms.map(r => S.live.rooms[r.id].temperature);
      const avg = temps.length ? (temps.reduce((a, b) => a + b, 0) / temps.length).toFixed(1) + ' °C' : '—';
      return `<tr class="clickable" data-floor="${f.id}"><td>${esc(f.name)}</td><td>${st.occ}</td><td>${fmtKw(st.w)} kW</td><td>${avg}</td><td>${st.alerts ? `<span class="badge">${sevIcon(st.worst)}${st.alerts}</span>` : '—'}</td></tr>`;
    }).join(''));
    const hot = Object.values(S.live.rooms).sort((a, b) => b.temperature - a.temperature).slice(0, 3);
    setHtml(S.ov.el.querySelector('[data-i="hot"]'), hot.map(l => {
      const r = S.rooms[l.id];
      return `<div class="room-alert" data-room="${r.id}" style="cursor:pointer">${sevIcon(l.health)}<div><b>${esc(r.name)} · ${l.temperature.toFixed(1)} °C</b><span>${l.occupancy}/${r.capacity} people · ${l.co2} ppm · ${fmtKw(l.power)} kW</span></div></div>`;
    }).join(''));
    S.ov.power.update(S.bHist, S.bFc ? S.bFc.points : []);
    S.ov.occ.update(S.bHist);
    S.ov.temp.update(S.bHist);
    if (S.bFc) {
      const html = [`Projected energy today: ${S.bFc.projectedDayEnergyKwh.toFixed(0)} kWh.`, ...S.bFc.insights]
        .map(i => `<div class="room-alert">${sevIcon('INFO')}<span>${esc(i)}</span></div>`).join('');
      const o = S.ov.el.querySelector('[data-i="outlook"]');
      if (o.dataset.html !== html) { o.innerHTML = html; o.dataset.html = html; }
    }
  }

  // ------------------------------------------------------------------ line chart (SVG, hover crosshair)
  function makeChart(host, title, unit, series, opts = {}) {
    const wrap = document.createElement('div');
    wrap.className = 'chart';
    const legend = series.length > 1
      ? `<div class="chart-legend">${series.map(s => `<span><i style="background:${s.color}"></i>${esc(s.name)}</span>`).join('')}</div>` : '';
    wrap.innerHTML = `<div class="chart-head"><span class="c-title">${esc(title)} <span style="color:var(--text-muted);font-weight:400">(${esc(unit)})</span></span><span class="c-now"></span></div>${legend}<svg></svg><div class="chart-tip"></div>`;
    host.appendChild(wrap);
    const svg = wrap.querySelector('svg'), tip = wrap.querySelector('.chart-tip'), now = wrap.querySelector('.c-now');
    let data = [], fc = [], hover = null, geom = null;
    const val = (p, s) => p[s.key] * (s.scale || 1);
    const fmt = v => v.toFixed(opts.digits ?? 1);

    function draw() {
      const W = svg.clientWidth || 320, H = 96, L = 34, R = 6, T = 8, B = 16;
      svg.setAttribute('viewBox', `0 0 ${W} ${H}`);
      if (data.length < 2) { svg.innerHTML = `<text class="axis-text" x="${W / 2}" y="${H / 2}" text-anchor="middle">Collecting data…</text>`; now.textContent = ''; return; }
      const fcS = series.filter(s => fc.length && fc[0][s.key] !== undefined);
      const all = fcS.length ? data.concat(fc) : data;
      const vals = data.flatMap(p => series.map(s => val(p, s))).concat(fc.flatMap(p => fcS.map(s => val(p, s))));
      const ref = opts.ref ? opts.ref() : null;
      let lo = Math.min(...vals, ref ?? Infinity), hi = Math.max(...vals, ref ?? -Infinity);
      if (opts.min != null) lo = Math.min(opts.min, lo);
      if (hi - lo < 1e-6) hi = lo + 1;
      const pad = (hi - lo) * 0.08; hi += pad; if (opts.min == null) lo -= pad;
      const x = i => L + i / (all.length - 1) * (W - L - R);
      const y = v => T + (1 - (v - lo) / (hi - lo)) * (H - T - B);
      geom = { x, y, L, R, W, H, T, B };
      let s = '';
      for (const gv of [lo, (lo + hi) / 2, hi]) {
        s += `<line class="grid-line" x1="${L}" x2="${W - R}" y1="${y(gv).toFixed(1)}" y2="${y(gv).toFixed(1)}"/><text class="axis-text" x="${L - 5}" y="${(y(gv) + 3).toFixed(1)}" text-anchor="end">${(hi - lo) < 5 && opts.digits ? gv.toFixed(1) : Math.round(gv)}</text>`;
      }
      s += `<text class="axis-text" x="${L}" y="${H - 2}">${data[0].time}</text><text class="axis-text" x="${W - R}" y="${H - 2}" text-anchor="end">${all[all.length - 1].time}</text>`;
      if (fcS.length) {
        const nx = x(data.length - 1);
        s += `<rect x="${nx.toFixed(1)}" y="${T}" width="${(W - R - nx).toFixed(1)}" height="${H - T - B}" fill="var(--text-primary)" opacity=".035"/><line class="grid-line" x1="${nx}" x2="${nx}" y1="${T}" y2="${H - B}" stroke-dasharray="2 3"/><text class="axis-text" x="${nx + 4}" y="${T + 9}">forecast</text>`;
        for (const sr of fcS) {
          const pts = [data[data.length - 1], ...fc];
          const d = pts.map((p, i) => `${i ? 'L' : 'M'}${x(data.length - 1 + i).toFixed(1)},${y(val(p, sr)).toFixed(1)}`).join('');
          s += `<path class="line" stroke="${sr.color}" d="${d}" stroke-dasharray="5 4" opacity=".85"/>`;
        }
      }
      if (ref != null) s += `<line class="ref-line" x1="${L}" x2="${W - R}" y1="${y(ref).toFixed(1)}" y2="${y(ref).toFixed(1)}"/><text class="ref-text" x="${W - R - 2}" y="${(y(ref) - 4).toFixed(1)}" text-anchor="end">${esc(opts.refLabel)} ${fmt(ref)}</text>`;
      series.forEach((sr, si) => {
        const d = data.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)},${y(val(p, sr)).toFixed(1)}`).join('');
        if (si === 0 && series.length === 1) s += `<path class="area" fill="${sr.color}" d="${d}L${x(data.length - 1).toFixed(1)},${y(lo).toFixed(1)}L${L},${y(lo).toFixed(1)}Z"/>`;
        s += `<path class="line" stroke="${sr.color}" d="${d}"/>`;
      });
      if (hover != null && hover < all.length) {
        const p = all[hover], isFc = hover >= data.length;
        const ss = isFc ? fcS : series;
        s += `<line class="cross" x1="${x(hover)}" x2="${x(hover)}" y1="${T}" y2="${H - B}"/>`;
        ss.forEach(sr => s += `<circle class="hover-dot" cx="${x(hover)}" cy="${y(val(p, sr))}" r="4.5" fill="${sr.color}"/>`);
        tip.innerHTML = `<span class="muted">${p.time}${isFc ? ' forecast' : ''}</span> ${ss.map(sr => `· ${series.length > 1 ? esc(sr.name) + ' ' : ''}<b>${fmt(val(p, sr))}</b>`).join(' ')} ${esc(unit)}`;
        tip.style.display = 'block';
        const left = clamp(x(hover) + 10, 0, W - tip.offsetWidth);
        tip.style.left = (left + 10) + 'px';
      } else {
        tip.style.display = 'none';
      }
      svg.innerHTML = s;
      const last = data[data.length - 1];
      now.textContent = series.map(sr => fmt(val(last, sr))).join(' / ');
    }

    svg.addEventListener('mousemove', e => {
      if (!geom || data.length < 2) return;
      const rect = svg.getBoundingClientRect();
      const px = (e.clientX - rect.left) * (geom.W / rect.width);
      const n = fc.length && fc[0][series[0].key] !== undefined ? data.length + fc.length : data.length;
      hover = clamp(Math.round((px - geom.L) / (geom.W - geom.L - geom.R) * (n - 1)), 0, n - 1);
      draw();
    });
    svg.addEventListener('mouseleave', () => { hover = null; draw(); });
    return { update(d, f) { data = d; if (f !== undefined) fc = f || []; draw(); } };
  }

  // ------------------------------------------------------------------ analytics view
  const AN = { roomId: '', days: 7 };

  function renderAnalyticsShell(stage) {
    const opts = S.model.floors.map(f => `<optgroup label="${esc(f.name)}">${f.rooms.map(r =>
      `<option value="${r.id}">${esc(r.code)} · ${esc(r.name)}</option>`).join('')}</optgroup>`).join('');
    stage.innerHTML = `<div class="analytics">
      <div class="an-toolbar">
        <label>Scope <select id="anScope"><option value="">Whole building</option>${opts}</select></label>
        <div class="seg small" id="anDays">${[1, 3, 7].map(d => `<button data-d="${d}" class="${d === AN.days ? 'on' : ''}">${d === 1 ? 'Today' : 'Last ' + d + ' days'}</button>`).join('')}</div>
        <span class="an-samples" id="anSamples"></span>
      </div>
      <div class="room-alerts an-insights" id="anInsights"></div>
      <div class="an-grid">
        <div class="chart"><div class="chart-head"><span class="c-title">Average power by hour of day <span style="color:var(--text-muted);font-weight:400">(kW)</span></span></div><svg id="anPower" class="bars"></svg><div class="chart-tip"></div></div>
        <div class="chart"><div class="chart-head"><span class="c-title">Average occupancy by hour of day <span style="color:var(--text-muted);font-weight:400">(people)</span></span></div><svg id="anOcc" class="bars"></svg><div class="chart-tip"></div></div>
      </div>
      <div class="an-grid">
        <div><div class="panel-title">Daily summary</div><table class="floor-table" id="anDaily"></table></div>
        <div><div class="panel-title">Rooms by energy use</div><div class="an-scroll"><table class="floor-table" id="anRooms"></table></div></div>
      </div>
    </div>`;
    $('#anScope').value = AN.roomId;
    $('#anScope').onchange = e => { AN.roomId = e.target.value; loadAnalytics(); };
    $('#anDays').addEventListener('click', e => {
      const b = e.target.closest('button');
      if (!b) return;
      AN.days = +b.dataset.d;
      $$('#anDays button').forEach(x => x.classList.toggle('on', x === b));
      loadAnalytics();
    });
    $('#anRooms').addEventListener('click', e => {
      const tr = e.target.closest('tr[data-room]');
      if (tr) selectRoom(+tr.dataset.room);
    });
  }

  async function loadAnalytics() {
    if (S.view !== 'analytics') return;
    let a;
    try { a = await api('GET', `/api/analytics?days=${AN.days}${AN.roomId ? '&roomId=' + AN.roomId : ''}`); }
    catch (e) { toast(e.message, true); return; }
    if (S.view !== 'analytics') return;
    $('#anSamples').textContent = `${a.samples.toLocaleString()} readings · ${esc(a.scope)}`;
    $('#anInsights').innerHTML = (a.insights.length ? a.insights : ['Not enough history yet.'])
      .map(i => `<div class="room-alert">${sevIcon('INFO')}<span>${esc(i)}</span></div>`).join('');
    barChart($('#anPower'), a.hourly.map(h => h.avgPowerKw), LINE.power, 'kW', 1);
    barChart($('#anOcc'), a.hourly.map(h => h.avgOccupancy), LINE.occ, 'people', 0);
    $('#anDaily').innerHTML = `<thead><tr><th>Day</th><th>Energy</th><th>Peak</th><th>Avg temp</th><th>Max temp</th><th>Max CO₂</th><th>Peak people</th></tr></thead><tbody>` +
      a.daily.map(d => `<tr><td>${esc(d.date)}</td><td>${d.energyKwh.toFixed(0)} kWh</td><td>${d.peakPowerKw.toFixed(1)} kW</td><td>${d.avgTemp.toFixed(1)} °C</td><td>${d.maxTemp.toFixed(1)} °C</td><td>${d.maxCo2}</td><td>${d.peakOccupancy}</td></tr>`).join('') + '</tbody>';
    $('#anRooms').innerHTML = `<thead><tr><th>Room</th><th>Energy</th><th>Used 9–17</th><th>Too warm</th><th>Poor air</th></tr></thead><tbody>` +
      a.rooms.map(r => `<tr class="clickable" data-room="${r.roomId}"><td><span class="code-chip">${esc(r.code)}</span> ${esc(r.name)}</td><td>${r.energyKwh.toFixed(0)} kWh</td><td>${r.utilisation.toFixed(0)}%</td><td>${r.hotHours ? r.hotHours.toFixed(1) + ' h' : '—'}</td><td>${r.poorAirHours ? r.poorAirHours.toFixed(1) + ' h' : '—'}</td></tr>`).join('') + '</tbody>';
  }

  function barChart(svg, values, color, unit, digits) {
    const W = svg.clientWidth || 400, H = 150, L = 34, R = 6, T = 10, B = 18;
    svg.setAttribute('viewBox', `0 0 ${W} ${H}`);
    const max = Math.max(...values, 0.1) * 1.1;
    const bw = (W - L - R) / values.length;
    const y = v => T + (1 - v / max) * (H - T - B);
    let s = '';
    for (const gv of [0, max / 2, max]) s += `<line class="grid-line" x1="${L}" x2="${W - R}" y1="${y(gv)}" y2="${y(gv)}"/><text class="axis-text" x="${L - 5}" y="${y(gv) + 3}" text-anchor="end">${gv.toFixed(max < 5 ? 1 : 0)}</text>`;
    values.forEach((v, i) => {
      const x = L + i * bw + 1, h = Math.max(0, y(0) - y(v));
      s += `<g class="bar" data-i="${i}"><rect x="${L + i * bw}" y="${T}" width="${bw}" height="${H - T - B}" fill="transparent"/>` +
        (h > 0 ? `<path d="M${x},${y(0)}V${y(v) + Math.min(4, h)}q0,-4 4,-4h${bw - 10}q4,0 4,4V${y(0)}Z" fill="${color}"/>` : '') + '</g>';
      if (i % 3 === 0) s += `<text class="axis-text" x="${L + i * bw + bw / 2}" y="${H - 4}" text-anchor="middle">${String(i).padStart(2, '0')}</text>`;
    });
    svg.innerHTML = s;
    const tip = svg.parentElement.querySelector('.chart-tip');
    svg.onmousemove = e => {
      const g = e.target.closest('.bar');
      if (!g) { tip.style.display = 'none'; return; }
      const i = +g.dataset.i;
      svg.querySelectorAll('.bar path').forEach(p => p.setAttribute('opacity', p.parentElement === g ? 1 : .55));
      tip.innerHTML = `<span class="muted">${String(i).padStart(2, '0')}:00–${String(i + 1).padStart(2, '0')}:00</span> · <b>${values[i].toFixed(digits)}</b> ${unit}`;
      tip.style.display = 'block';
      tip.style.left = clamp(L + i * bw, 0, W - tip.offsetWidth) + 'px';
    };
    svg.onmouseleave = () => { tip.style.display = 'none'; svg.querySelectorAll('.bar path').forEach(p => p.setAttribute('opacity', 1)); };
  }

  // ------------------------------------------------------------------ assistant
  function bindAssistant() {
    const box = $('#assistant'), log = $('#asLog'), form = $('#asForm'), input = $('#asInput');
    $('#asOpen').onclick = () => { box.classList.toggle('open'); if (box.classList.contains('open')) input.focus(); };
    $('#asClose').onclick = () => box.classList.remove('open');
    const say = (who, html) => {
      log.insertAdjacentHTML('beforeend', `<div class="msg ${who}">${html}</div>`);
      log.scrollTop = log.scrollHeight;
    };
    const chips = list => `<div class="as-chips">${list.map(s => `<button class="chip" data-q="${esc(s)}">${esc(s)}</button>`).join('')}</div>`;
    async function ask(q) {
      if (!q.trim()) return;
      say('me', esc(q));
      input.value = '';
      say('bot pending', '<span class="typing"><i></i><i></i><i></i></span>');
      try {
        const res = await api('POST', '/api/assistant', { question: q, roomId: S.selected });
        log.querySelector('.pending')?.remove();
        const rooms = res.rooms.length ? `<div class="as-chips">${res.rooms.slice(0, 6).map(id => `<button class="chip room" data-room="${id}">Show ${esc(S.rooms[id].name)}</button>`).join('')}</div>` : '';
        say('bot', `<div class="as-text">${esc(res.answer)}</div>${rooms}`);
      } catch (e) {
        log.querySelector('.pending')?.remove();
        say('bot', `Sorry, something went wrong: ${esc(e.message)}`);
      }
    }
    say('bot', `<div class="as-text">Hi! I'm the Twin Assistant. Ask me about conditions, alerts, energy or forecasts. My answers come from the twin's own data. I'm rule-based, so no external AI is involved.</div>${chips(['Give me a building summary', 'Which rooms need attention?', 'Where can we save energy?', 'What will power demand look like?', 'Which classrooms are free right now?'])}`);
    log.addEventListener('click', e => {
      const c = e.target.closest('.chip');
      if (!c) return;
      if (c.dataset.room) selectRoom(+c.dataset.room); else ask(c.dataset.q);
    });
    form.onsubmit = e => { e.preventDefault(); ask(input.value); };
  }

  // ------------------------------------------------------------------ alerts + log
  function renderAlerts() {
    const list = $('#alertList');
    let alerts = S.snap.alerts;
    if (S.alertFilter === 'active') alerts = alerts.filter(a => a.active);
    const rank = { CRITICAL: 0, WARNING: 1, INFO: 2 };
    if (S.alertFilter === 'active') alerts = [...alerts].sort((a, b) => rank[a.severity] - rank[b.severity] || b.id - a.id);
    if (!alerts.length) { setHtml(list, `<li class="empty">${sevIcon('OK')} No ${S.alertFilter === 'active' ? 'active ' : ''}alerts. All systems normal.</li>`); return; }
    setHtml(list, alerts.map(a => {
      const r = a.roomId ? S.rooms[a.roomId] : null;
      return `<li class="alert-item ${a.active ? '' : 'resolved'} ${a.acknowledged ? 'acked' : ''}" data-room="${a.roomId || ''}">
        ${sevIcon(a.severity)}
        <div><div class="a-title">${esc(a.title)}</div><div class="a-msg">${esc(a.message)}</div>
        <div class="a-meta">${sevName(a.severity)} · ${r ? esc(r.floorName) + ' · ' : ''}raised ${a.raisedAt}${a.resolvedAt ? ' · resolved ' + a.resolvedAt : ''}</div></div>
        <div class="alert-actions">${!can.operate ? '' : a.active && !a.acknowledged ? `<button class="btn" data-ack="${a.id}">Acknowledge</button>` : ''}${can.operate && a.deviceId && a.active ? `<button class="btn primary" data-repair="${a.deviceId}">Repair</button>` : ''}</div>
      </li>`;
    }).join(''));
  }

  function renderLog() {
    setHtml($('#logList'), S.snap.log.map(l => `<li><span class="t">${l.time}</span><span class="lv ${l.level}"></span><span>${esc(l.text)}</span></li>`).join(''));
  }

  /** Replace an element's HTML only when it changed, so buttons aren't swapped out from under a click. */
  function setHtml(el, html) {
    if (el._html === html) return;
    el._html = html;
    el.innerHTML = html;
  }

  // ------------------------------------------------------------------ controls
  function bindControls() {
    const sim = body => act(api('PUT', '/api/sim', body).then(refresh));
    $('#speedSeg').addEventListener('click', e => { const b = e.target.closest('button'); if (b) sim({ speed: +b.dataset.speed, paused: false }); });
    $('#pauseBtn').onclick = () => sim({ paused: !S.snap.settings.paused });
    $('#smartToggle').onchange = e => sim({ smartMode: e.target.checked });
    $('#heatToggle').onchange = e => sim({ heatwave: e.target.checked });
    $('#evacToggle').onchange = e => sim({ evacuation: e.target.checked });
    $('#alertFilter').addEventListener('click', e => {
      const b = e.target.closest('button');
      if (!b) return;
      S.alertFilter = b.dataset.f;
      $$('#alertFilter button').forEach(x => x.classList.toggle('on', x === b));
      renderAlerts();
    });
    $('#alertList').addEventListener('click', e => {
      const ack = e.target.closest('[data-ack]'), rep = e.target.closest('[data-repair]');
      if (ack) { act(api('POST', `/api/alerts/${ack.dataset.ack}/ack`).then(refresh)); return; }
      if (rep) { act(api('POST', `/api/devices/${rep.dataset.repair}/repair`).then(() => { toast('Device repaired'); return refresh(); })); return; }
      const li = e.target.closest('.alert-item');
      if (li && li.dataset.room && S.rooms[li.dataset.room]) selectRoom(+li.dataset.room);
    });
    document.addEventListener('keydown', e => {
      if (e.key === 'Escape' && S.selected) clearSelection();
    });
    window.addEventListener('resize', () => { updateInspector(); updateOverview(); });
    // Initial paint with the boot snapshot.
    renderHeader(); renderKpis(); renderAlerts(); renderLog();
  }

  // Hooks for the admin pages (admin.js).
  window.TwinSpace = { api, act, esc, toast, sevIcon, state: S, reloadModel, selectRoom, setView, can };

  start();
})();
