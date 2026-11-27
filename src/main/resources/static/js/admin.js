/* TwinSpace — admin pages ("Manage" view). Only shown to admins; the server enforces the same rule.
 * Edits the building, floors, rooms (with a live floor-plan preview), devices and user accounts.
 * Every structural change bumps the twin's model version, which makes all open dashboards reload it. */
(() => {
  'use strict';

  const TS = () => window.TwinSpace;
  const $ = (s, el = document) => el.querySelector(s);
  const esc = s => TS().esc(s ?? '');
  const num = v => (v === '' || v == null ? null : +v);

  const A = {
    tab: 'rooms',
    floorId: null,
    roomId: null,      // device tab: which room's devices
    editing: null,     // id being edited in the current tab's form, or null for "new"
    meta: null,
    users: [],
    root: null,
  };

  const TABS = [
    ['building', 'Building & floors'],
    ['rooms', 'Rooms'],
    ['devices', 'Devices'],
    ['users', 'Users & roles'],
  ];

  async function render(stage) {
    stage.innerHTML = `<div class="manage">
      <div class="seg" id="mgTabs" role="tablist">${TABS.map(([k, l]) => `<button role="tab" data-tab="${k}">${l}</button>`).join('')}</div>
      <div id="mgBody"></div>
    </div>`;
    A.root = $('#mgBody', stage);
    $('#mgTabs', stage).addEventListener('click', e => {
      const b = e.target.closest('button[data-tab]');
      if (!b) return;
      A.tab = b.dataset.tab;
      A.editing = null;
      renderTab();
    });
    if (!A.meta) {
      try { A.meta = await TS().api('GET', '/api/admin/meta'); } catch (e) { TS().toast(e.message, true); return; }
    }
    renderTab();
  }

  /** Called when the model changed underneath us (another admin, or our own save): redraw lists, keep the form. */
  function refresh() {
    if (!A.root || !document.body.contains(A.root)) return;
    if (A.tab === 'building') renderFloorList();
    if (A.tab === 'rooms') { renderRoomList(); drawPreview(); }
    if (A.tab === 'devices') renderDeviceList();
  }

  function renderTab() {
    document.querySelectorAll('#mgTabs button').forEach(b => {
      b.classList.toggle('on', b.dataset.tab === A.tab);
      b.setAttribute('aria-selected', b.dataset.tab === A.tab);
    });
    ({ building: buildingTab, rooms: roomsTab, devices: devicesTab, users: usersTab })[A.tab]();
  }

  /** Save, then wait for the reloaded model so the lists show the change. */
  async function save(promise, message) {
    try {
      const res = await promise;
      await TS().reloadModel();
      TS().toast(message);
      return res || true;
    } catch (e) {
      TS().toast(e.message, true);
      return null;
    }
  }

  const model = () => TS().state.model;
  const floorsSorted = () => [...model().floors].sort((a, b) => b.level - a.level);
  const field = (label, html, hint = '') => `<label class="fld"><span>${label}${hint ? `<small>${hint}</small>` : ''}</span>${html}</label>`;
  const options = (list, sel) => list.map(o => `<option value="${esc(o.value)}" ${o.value === sel ? 'selected' : ''}>${esc(o.label)}</option>`).join('');

  // ------------------------------------------------------------------ building & floors
  function buildingTab() {
    const b = model().building;
    A.root.innerHTML = `<div class="mg-grid">
      <form class="mg-card" id="bForm">
        <div class="panel-title">Building</div>
        ${field('Name', `<input name="name" required maxlength="80" value="${esc(b.name)}">`)}
        ${field('Campus', `<input name="campus" maxlength="80" value="${esc(b.campus)}">`)}
        ${field('Description', `<textarea name="description" rows="4" maxlength="1000">${esc(b.description)}</textarea>`)}
        <div class="mg-actions"><button class="btn primary" type="submit">Save building</button></div>
      </form>
      <div class="mg-card">
        <div class="panel-title">Floors</div>
        <table class="floor-table mg-table" id="fList"></table>
        <form id="fForm" class="mg-inline"></form>
      </div>
    </div>`;
    $('#bForm').onsubmit = e => {
      e.preventDefault();
      const f = new FormData(e.target);
      save(TS().api('PUT', '/api/admin/building', Object.fromEntries(f)), 'Building details saved');
    };
    renderFloorList();
    renderFloorForm();
  }

  function renderFloorList() {
    const el = $('#fList');
    if (!el) return;
    el.innerHTML = `<thead><tr><th>Level</th><th>Name</th><th>Rooms</th><th></th></tr></thead><tbody>${floorsSorted().map(f => `
      <tr class="${A.editing === f.id ? 'editing' : ''}"><td>${f.level}</td><td>${esc(f.name)}</td><td>${f.rooms.length}</td>
      <td class="row-actions"><button class="link-btn" data-edit="${f.id}">Edit</button><button class="link-btn danger" data-del="${f.id}" ${f.rooms.length ? 'disabled title="Move or delete its rooms first"' : ''}>Delete</button></td></tr>`).join('')}</tbody>`;
    el.onclick = e => {
      const ed = e.target.closest('[data-edit]'), del = e.target.closest('[data-del]');
      if (ed) { A.editing = +ed.dataset.edit; renderFloorList(); renderFloorForm(); }
      if (del && !del.disabled) {
        const f = model().floors.find(x => x.id === +del.dataset.del);
        if (confirm(`Delete ${f.name}? This can't be undone.`)) {
          save(TS().api('DELETE', `/api/admin/floors/${f.id}`), `${f.name} deleted`).then(() => { A.editing = null; renderFloorList(); renderFloorForm(); });
        }
      }
    };
  }

  function renderFloorForm() {
    const f = model().floors.find(x => x.id === A.editing);
    const nextLevel = Math.max(-1, ...model().floors.map(x => x.level)) + 1;
    const form = $('#fForm');
    form.innerHTML = `<div class="panel-title">${f ? `Edit ${esc(f.name)}` : 'Add a floor'}</div>
      <div class="mg-row">
        ${field('Level', `<input name="level" type="number" min="-3" max="20" required value="${f ? f.level : nextLevel}">`)}
        ${field('Name', `<input name="name" required maxlength="60" value="${f ? esc(f.name) : ''}" placeholder="e.g. Third Floor">`)}
      </div>
      <div class="mg-actions">${f ? '<button class="btn" type="button" data-cancel>Cancel</button>' : ''}<button class="btn primary" type="submit">${f ? 'Save floor' : 'Add floor'}</button></div>`;
    form.onsubmit = async e => {
      e.preventDefault();
      const d = Object.fromEntries(new FormData(form));
      const body = { level: num(d.level), name: d.name };
      const ok = await save(f ? TS().api('PUT', `/api/admin/floors/${f.id}`, body) : TS().api('POST', '/api/admin/floors', body),
        f ? 'Floor saved' : `${d.name} added. Add rooms to it on the Rooms tab.`);
      if (ok) { A.editing = null; renderFloorList(); renderFloorForm(); }
    };
    const c = form.querySelector('[data-cancel]');
    if (c) c.onclick = () => { A.editing = null; renderFloorList(); renderFloorForm(); };
  }

  // ------------------------------------------------------------------ rooms
  function currentFloor() {
    const fs = model().floors;
    if (!fs.some(f => f.id === A.floorId)) A.floorId = fs.length ? floorsSorted()[floorsSorted().length - 1].id : null;
    return fs.find(f => f.id === A.floorId);
  }

  function roomsTab() {
    const floor = currentFloor();
    if (!floor) {
      A.root.innerHTML = `<div class="mg-card empty-note">Add a floor on the <b>Building &amp; floors</b> tab first.</div>`;
      return;
    }
    A.root.innerHTML = `<div class="mg-toolbar">
        <label>Floor <select id="rFloor">${floorsSorted().map(f => `<option value="${f.id}" ${f.id === floor.id ? 'selected' : ''}>${esc(f.name)}</option>`).join('')}</select></label>
        <button class="btn primary" id="rNew">+ New room</button>
      </div>
      <div class="mg-grid rooms">
        <div class="mg-card"><svg class="mg-plan" id="rPlan" viewBox="0 0 1000 600" role="img" aria-label="Floor plan preview"></svg>
          <div class="mg-hint">Click a room to edit it. The dashed outline is the room you're editing.</div></div>
        <form class="mg-card" id="rForm"></form>
      </div>
      <div class="mg-card"><table class="floor-table mg-table" id="rList"></table></div>`;
    $('#rFloor').onchange = e => { A.floorId = +e.target.value; A.editing = null; roomsTab(); };
    $('#rNew').onclick = () => { A.editing = null; renderRoomForm(); renderRoomList(); drawPreview(); };
    $('#rPlan').onclick = e => {
      const g = e.target.closest('[data-room]');
      if (g) { A.editing = +g.dataset.room; renderRoomForm(); renderRoomList(); drawPreview(); }
    };
    renderRoomForm();
    renderRoomList();
    drawPreview();
  }

  function renderRoomList() {
    const el = $('#rList');
    const floor = currentFloor();
    if (!el || !floor) return;
    el.innerHTML = `<thead><tr><th>Room</th><th>Type</th><th>Capacity</th><th>Setpoint</th><th>Devices</th><th></th></tr></thead><tbody>${
      [...floor.rooms].sort((a, b) => a.code.localeCompare(b.code)).map(r => `
      <tr class="${A.editing === r.id ? 'editing' : ''}"><td><span class="code-chip">${esc(r.code)}</span> ${esc(r.name)}</td><td>${esc(r.typeLabel)}</td><td>${r.capacity}</td><td>${r.setpoint.toFixed(1)} °C</td><td>${r.devices.length}</td>
      <td class="row-actions"><button class="link-btn" data-edit="${r.id}">Edit</button><button class="link-btn" data-devs="${r.id}">Devices</button><button class="link-btn danger" data-del="${r.id}">Delete</button></td></tr>`).join('')
      || '<tr><td colspan="6" class="empty-note">No rooms on this floor yet.</td></tr>'}</tbody>`;
    el.onclick = e => {
      const ed = e.target.closest('[data-edit]'), dv = e.target.closest('[data-devs]'), del = e.target.closest('[data-del]');
      if (ed) { A.editing = +ed.dataset.edit; renderRoomForm(); renderRoomList(); drawPreview(); }
      if (dv) { A.tab = 'devices'; A.roomId = +dv.dataset.devs; A.editing = null; renderTab(); }
      if (del) deleteRoom(+del.dataset.del);
    };
  }

  function deleteRoom(id) {
    const r = TS().state.rooms[id];
    if (!confirm(`Delete ${r.code} ${r.name} and its ${r.devices.length} devices? Its stored history is kept, but this can't be undone.`)) return;
    save(TS().api('DELETE', `/api/admin/rooms/${id}`), `${r.name} deleted`).then(ok => {
      if (ok) { A.editing = null; renderRoomForm(); renderRoomList(); drawPreview(); }
    });
  }

  function renderRoomForm() {
    const form = $('#rForm');
    const floor = currentFloor();
    const r = A.editing ? TS().state.rooms[A.editing] : null;
    if (A.editing && !r) A.editing = null;
    const slot = r ? null : freeSlot(floor, 220, 240);
    const v = r || { code: '', name: '', type: 'CLASSROOM', capacity: 40, setpoint: 24, x: slot?.x ?? 20, y: slot?.y ?? 20, w: 220, h: 240 };
    form.innerHTML = `<div class="panel-title">${r ? `Edit ${esc(r.code)} · ${esc(r.name)}` : `New room on ${esc(floor.name)}`}</div>
      <div class="mg-row">
        ${field('Code', `<input name="code" required maxlength="12" value="${esc(v.code)}" placeholder="e.g. 207">`)}
        ${field('Name', `<input name="name" required maxlength="60" value="${esc(v.name)}" placeholder="e.g. Design Studio">`)}
      </div>
      <div class="mg-row">
        ${field('Type', `<select name="type">${options(A.meta.roomTypes, v.type)}</select>`)}
        ${field('Capacity', `<input name="capacity" type="number" min="0" max="1000" required value="${v.capacity}">`, 'people')}
        ${field('AC setpoint', `<input name="setpoint" type="number" min="16" max="30" step="0.5" required value="${v.setpoint}">`, '°C')}
      </div>
      ${r ? field('Floor', `<select name="floorId">${floorsSorted().map(f => `<option value="${f.id}" ${f.id === r.floorId ? 'selected' : ''}>${esc(f.name)}</option>`).join('')}</select>`) : ''}
      <div class="panel-title" style="margin-top:12px"><span>Position on the floor plan</span><button class="link-btn" type="button" id="rFree">Find free space</button></div>
      <div class="mg-row four">
        ${field('X', `<input name="x" type="number" min="12" max="908" required value="${v.x}">`)}
        ${field('Y', `<input name="y" type="number" min="12" max="508" required value="${v.y}">`)}
        ${field('Width', `<input name="w" type="number" min="80" max="976" required value="${v.w}">`)}
        ${field('Height', `<input name="h" type="number" min="80" max="254" required value="${v.h}">`)}
      </div>
      <div class="mg-hint">The plan is 1000 × 600. The corridor runs across the middle (y 266 to 334), so rooms go above or below it.</div>
      ${r ? '' : `<label class="check"><input type="checkbox" name="standardDevices" checked> Add the standard devices for this room type (ACs, lights, sensor…)</label>`}
      <div class="form-error" id="rErr" role="alert"></div>
      <div class="mg-actions">
        ${r ? `<button class="btn danger" type="button" id="rDel">Delete room</button><span style="flex:1"></span><button class="btn" type="button" id="rCancel">Cancel</button>` : ''}
        <button class="btn primary" type="submit">${r ? 'Save room' : 'Add room'}</button>
      </div>`;
    form.oninput = () => drawPreview();
    $('#rFree').onclick = () => {
      const d = Object.fromEntries(new FormData(form));
      const s = freeSlot(floor, num(d.w) || 220, num(d.h) || 240, r?.id);
      if (!s) { $('#rErr').textContent = 'No free space of that size on this floor. Try a smaller room.'; return; }
      form.x.value = s.x; form.y.value = s.y;
      drawPreview();
    };
    if (r) {
      $('#rDel').onclick = () => deleteRoom(r.id);
      $('#rCancel').onclick = () => { A.editing = null; renderRoomForm(); renderRoomList(); drawPreview(); };
    }
    form.onsubmit = async e => {
      e.preventDefault();
      const d = Object.fromEntries(new FormData(form));
      const body = {
        floorId: r ? num(d.floorId) : floor.id, code: d.code, name: d.name, type: d.type,
        capacity: num(d.capacity), setpoint: num(d.setpoint), x: num(d.x), y: num(d.y), w: num(d.w), h: num(d.h),
        standardDevices: !!d.standardDevices,
      };
      $('#rErr').textContent = '';
      try {
        const res = r ? await TS().api('PUT', `/api/admin/rooms/${r.id}`, body) : await TS().api('POST', '/api/admin/rooms', body);
        await TS().reloadModel();
        TS().toast(r ? `${body.name} saved` : `${body.name} added to the twin`);
        A.editing = r ? null : res.id;
        if (r && body.floorId !== floor.id) A.floorId = body.floorId;
        roomsTab();
      } catch (ex) {
        $('#rErr').textContent = ex.message;
      }
    };
  }

  /** Room geometry overlaps (same rules as the server). */
  const overlaps = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;

  /** First spot (above, then below the corridor) where a w × h room fits without touching another room. */
  function freeSlot(floor, w, h, ignoreId) {
    const others = floor.rooms.filter(o => o.id !== ignoreId);
    const bands = [[20, Math.min(h, 246)], [340, Math.min(h, 248)]];
    for (const [y, hh] of bands) {
      for (let x = 20; x + w <= 980; x += 10) {
        const c = { x, y, w, h: hh };
        if (!others.some(o => overlaps(c, o))) return c;
      }
    }
    return null;
  }

  function drawPreview() {
    const svg = $('#rPlan'), form = $('#rForm'), floor = currentFloor();
    if (!svg || !form || !floor) return;
    const d = Object.fromEntries(new FormData(form));
    const draft = { x: num(d.x), y: num(d.y), w: num(d.w), h: num(d.h) };
    const valid = [draft.x, draft.y, draft.w, draft.h].every(n => n != null && !isNaN(n));
    const targetFloor = d.floorId ? model().floors.find(f => f.id === num(d.floorId)) || floor : floor;
    const others = targetFloor.rooms.filter(o => o.id !== A.editing);
    const clash = valid && (others.some(o => overlaps(draft, o)) || (draft.y < 334 && draft.y + draft.h > 266)
      || draft.x < 12 || draft.y < 12 || draft.x + draft.w > 988 || draft.y + draft.h > 588);
    let s = `<rect class="floor-bg" x="6" y="6" width="988" height="588" rx="14"/>
      <rect class="corridor" x="12" y="266" width="976" height="68"/>
      <text class="corridor-label" x="500" y="305" text-anchor="middle">Corridor</text>`;
    for (const o of others) {
      s += `<g data-room="${o.id}" class="mg-room"><rect x="${o.x}" y="${o.y}" width="${o.w}" height="${o.h}" rx="6"/>
        <text x="${o.x + 12}" y="${o.y + 28}">${esc(o.code)}</text><text class="sub" x="${o.x + 12}" y="${o.y + 50}">${esc(o.name)}</text></g>`;
    }
    if (valid) {
      s += `<g class="mg-draft ${clash ? 'clash' : ''}"><rect x="${draft.x}" y="${draft.y}" width="${Math.max(1, draft.w)}" height="${Math.max(1, draft.h)}" rx="6"/>
        <text x="${draft.x + 12}" y="${draft.y + 28}">${esc(d.code || 'New')}</text>
        <text class="sub" x="${draft.x + 12}" y="${draft.y + 50}">${clash ? 'Overlaps — move or resize' : esc(d.name || '')}</text></g>`;
    }
    svg.innerHTML = s;
  }

  // ------------------------------------------------------------------ devices
  function devicesTab() {
    const rooms = TS().state.rooms;
    if (!rooms[A.roomId]) A.roomId = +Object.keys(rooms)[0] || null;
    if (!A.roomId) { A.root.innerHTML = `<div class="mg-card empty-note">Add a room first.</div>`; return; }
    const groups = floorsSorted().map(f => `<optgroup label="${esc(f.name)}">${f.rooms.map(r =>
      `<option value="${r.id}" ${r.id === A.roomId ? 'selected' : ''}>${esc(r.code)} · ${esc(r.name)}</option>`).join('')}</optgroup>`).join('');
    A.root.innerHTML = `<div class="mg-toolbar">
        <label>Room <select id="dRoom">${groups}</select></label>
        <button class="btn" id="dOpen">Open room in twin</button>
        <button class="btn primary" id="dNew">+ New device</button>
      </div>
      <div class="mg-grid">
        <div class="mg-card"><table class="floor-table mg-table" id="dList"></table></div>
        <form class="mg-card" id="dForm"></form>
      </div>`;
    $('#dRoom').onchange = e => { A.roomId = +e.target.value; A.editing = null; devicesTab(); };
    $('#dNew').onclick = () => { A.editing = null; renderDeviceForm(); renderDeviceList(); };
    $('#dOpen').onclick = () => TS().selectRoom(A.roomId);
    renderDeviceList();
    renderDeviceForm();
  }

  function renderDeviceList() {
    const el = $('#dList');
    const r = TS().state.rooms[A.roomId];
    if (!el || !r) return;
    const live = TS().state.live.devices;
    el.innerHTML = `<thead><tr><th>Device</th><th>Type</th><th>Rated</th><th>Now</th><th></th></tr></thead><tbody>${r.devices.map(d => {
      const st = live[d.id]?.status || 'OFF';
      return `<tr class="${A.editing === d.id ? 'editing' : ''}"><td>${esc(d.name)}</td><td>${esc(d.typeLabel)}${d.alwaysOn ? ' <span class="badge">24×7</span>' : ''}</td>
        <td>${d.ratedWatts >= 1000 ? (d.ratedWatts / 1000).toFixed(1) + ' kW' : d.ratedWatts + ' W'}</td><td><span class="st st-${st}">${st === 'FAULT' ? 'Fault' : st === 'ON' ? 'On' : 'Off'}</span></td>
        <td class="row-actions"><button class="link-btn" data-edit="${d.id}">Edit</button><button class="link-btn danger" data-del="${d.id}">Remove</button></td></tr>`;
    }).join('') || '<tr><td colspan="5" class="empty-note">No devices in this room.</td></tr>'}</tbody>`;
    el.onclick = e => {
      const ed = e.target.closest('[data-edit]'), del = e.target.closest('[data-del]');
      if (ed) { A.editing = +ed.dataset.edit; renderDeviceForm(); renderDeviceList(); }
      if (del) {
        const d = TS().state.devices[+del.dataset.del];
        if (confirm(`Remove ${d.name} from ${r.name}? This can't be undone.`)) {
          save(TS().api('DELETE', `/api/admin/devices/${d.id}`), `${d.name} removed`).then(ok => {
            if (ok) { A.editing = null; renderDeviceList(); renderDeviceForm(); }
          });
        }
      }
    };
  }

  function renderDeviceForm() {
    const form = $('#dForm');
    const room = TS().state.rooms[A.roomId];
    const d = A.editing ? TS().state.devices[A.editing] : null;
    if (A.editing && !d) A.editing = null;
    const type = d ? d.type : 'LIGHTING';
    const def = t => A.meta.deviceTypes.find(x => x.value === t)?.defaultWatts ?? 100;
    form.innerHTML = `<div class="panel-title">${d ? `Edit ${esc(d.name)}` : `New device in ${esc(room.name)}`}</div>
      ${field('Name', `<input name="name" required maxlength="60" value="${d ? esc(d.name) : ''}" placeholder="e.g. AC unit 3">`)}
      <div class="mg-row">
        ${field('Type', `<select name="type">${A.meta.deviceTypes.map(o => `<option value="${o.value}" ${o.value === type ? 'selected' : ''}>${esc(o.label)}${o.description ? ' (24×7)' : ''}</option>`).join('')}</select>`)}
        ${field('Rated power', `<input name="ratedWatts" type="number" min="1" max="50000" required value="${d ? d.ratedWatts : def(type)}">`, 'watts')}
      </div>
      ${d ? field('Room', `<select name="roomId">${floorsSorted().map(f => `<optgroup label="${esc(f.name)}">${f.rooms.map(r =>
        `<option value="${r.id}" ${r.id === d.roomId ? 'selected' : ''}>${esc(r.code)} · ${esc(r.name)}</option>`).join('')}</optgroup>`).join('')}</select>`, 'move it to another room') : ''}
      <div class="mg-hint">New devices start switched off, except 24×7 equipment (server racks, UPS, sensors and server-room cooling).</div>
      <div class="form-error" id="dErr" role="alert"></div>
      <div class="mg-actions">${d ? '<button class="btn" type="button" id="dCancel">Cancel</button>' : ''}<button class="btn primary" type="submit">${d ? 'Save device' : 'Add device'}</button></div>`;
    // Suggest the type's usual rating until the admin types their own.
    let touched = !!d;
    form.ratedWatts.oninput = () => { touched = true; };
    form.type.onchange = () => { if (!touched) form.ratedWatts.value = def(form.type.value); };
    if (d) $('#dCancel').onclick = () => { A.editing = null; renderDeviceForm(); renderDeviceList(); };
    form.onsubmit = async e => {
      e.preventDefault();
      const v = Object.fromEntries(new FormData(form));
      const body = { roomId: d ? num(v.roomId) : A.roomId, name: v.name, type: v.type, ratedWatts: num(v.ratedWatts) };
      $('#dErr').textContent = '';
      try {
        if (d) await TS().api('PUT', `/api/admin/devices/${d.id}`, body);
        else await TS().api('POST', '/api/admin/devices', body);
        await TS().reloadModel();
        TS().toast(d ? `${body.name} saved` : `${body.name} added to ${room.name}`);
        A.editing = null;
        devicesTab();
      } catch (ex) {
        $('#dErr').textContent = ex.message;
      }
    };
  }

  // ------------------------------------------------------------------ users
  const PERMS = {
    VIEWER: ['Live 3D twin, floor plans and KPIs', 'Historical analytics and forecasts', 'Ask the Twin Assistant'],
    OPERATOR: ['Everything a viewer can do', 'Switch devices, change AC setpoints', 'Acknowledge alerts, dispatch repairs', 'Run what-if scenarios and set sim speed'],
    ADMIN: ['Everything an operator can do', 'Edit the building, floors, rooms and devices', 'Create and manage user accounts'],
  };

  async function usersTab() {
    A.root.innerHTML = `<div class="role-cards">${A.meta.roles.slice().reverse().map(r => `
        <div class="mg-card role-card"><span class="role-badge ${r.value}">${esc(r.label)}</span><p>${esc(r.description)}</p>
        <ul>${PERMS[r.value].map(p => `<li>${esc(p)}</li>`).join('')}</ul></div>`).join('')}</div>
      <div class="mg-toolbar"><span class="pill-note">Changing someone's role, password or status signs them out so it takes effect at once.</span><button class="btn primary" id="uNew">+ New user</button></div>
      <div class="mg-grid">
        <div class="mg-card"><table class="floor-table mg-table" id="uList"><tbody><tr><td>Loading…</td></tr></tbody></table></div>
        <form class="mg-card" id="uForm"></form>
      </div>`;
    $('#uNew').onclick = () => { A.editing = null; renderUserForm(); renderUserList(); };
    renderUserForm();
    await loadUsers();
  }

  async function loadUsers() {
    try { A.users = await TS().api('GET', '/api/admin/users'); } catch (e) { TS().toast(e.message, true); return; }
    renderUserList();
  }

  function renderUserList() {
    const el = $('#uList');
    if (!el) return;
    el.innerHTML = `<thead><tr><th>User</th><th>Role</th><th>Status</th><th></th></tr></thead><tbody>${A.users.map(u => `
      <tr class="${A.editing === u.id ? 'editing' : ''} ${u.enabled ? '' : 'disabled-row'}">
        <td><b>${esc(u.displayName)}</b>${u.you ? ' <span class="badge">You</span>' : ''}<div class="muted-small">${esc(u.username)}</div></td>
        <td><span class="role-badge ${u.role}">${esc(u.roleLabel)}</span></td>
        <td>${u.enabled ? 'Active' : 'Disabled'}</td>
        <td class="row-actions"><button class="link-btn" data-edit="${u.id}">Edit</button>${u.you ? '' : `<button class="link-btn danger" data-del="${u.id}">Delete</button>`}</td></tr>`).join('')}</tbody>`;
    el.onclick = e => {
      const ed = e.target.closest('[data-edit]'), del = e.target.closest('[data-del]');
      if (ed) { A.editing = +ed.dataset.edit; renderUserForm(); renderUserList(); }
      if (del) {
        const u = A.users.find(x => x.id === +del.dataset.del);
        if (confirm(`Delete the account "${u.username}"? They will be signed out. This can't be undone.`)) {
          TS().api('DELETE', `/api/admin/users/${u.id}`)
            .then(() => { TS().toast(`${u.username} deleted`); A.editing = null; renderUserForm(); return loadUsers(); })
            .catch(ex => TS().toast(ex.message, true));
        }
      }
    };
  }

  function renderUserForm() {
    const form = $('#uForm');
    const u = A.editing ? A.users.find(x => x.id === A.editing) : null;
    const role = u ? u.role : 'VIEWER';
    form.innerHTML = `<div class="panel-title">${u ? `Edit ${esc(u.username)}` : 'New user'}</div>
      ${field('Username', `<input name="username" required pattern="[A-Za-z0-9._\\-]{3,32}" maxlength="32" value="${u ? esc(u.username) : ''}" ${u ? 'disabled' : ''} autocomplete="off">`, u ? '' : '3 to 32 letters, digits, . _ -')}
      ${field('Display name', `<input name="displayName" maxlength="60" value="${u ? esc(u.displayName) : ''}" placeholder="e.g. Priya Sharma">`)}
      ${field('Role', `<select name="role" ${u?.you ? 'disabled' : ''}>${A.meta.roles.slice().reverse().map(o => `<option value="${o.value}" ${o.value === role ? 'selected' : ''}>${esc(o.label)}: ${esc(o.description)}</option>`).join('')}</select>`, u?.you ? "you can't change your own role" : '')}
      ${field(u ? 'New password' : 'Password', `<input name="password" type="password" minlength="8" maxlength="72" ${u ? '' : 'required'} autocomplete="new-password" placeholder="${u ? 'Leave blank to keep the current one' : 'At least 8 characters'}">`)}
      <label class="check"><input type="checkbox" name="enabled" ${!u || u.enabled ? 'checked' : ''} ${u?.you ? 'disabled' : ''}> Account active (can sign in)</label>
      <div class="form-error" id="uErr" role="alert"></div>
      <div class="mg-actions">${u ? '<button class="btn" type="button" id="uCancel">Cancel</button>' : ''}<button class="btn primary" type="submit">${u ? 'Save user' : 'Create user'}</button></div>`;
    if (u) $('#uCancel').onclick = () => { A.editing = null; renderUserForm(); renderUserList(); };
    form.onsubmit = async e => {
      e.preventDefault();
      const body = {
        username: form.username.value, displayName: form.displayName.value,
        role: u?.you ? u.role : form.role.value, password: form.password.value || null,
        enabled: u?.you ? true : form.enabled.checked,
      };
      $('#uErr').textContent = '';
      try {
        if (u) await TS().api('PUT', `/api/admin/users/${u.id}`, body);
        else await TS().api('POST', '/api/admin/users', body);
        TS().toast(u ? `${u.username} saved` : `${body.username} can now sign in`);
        A.editing = null;
        renderUserForm();
        await loadUsers();
      } catch (ex) {
        $('#uErr').textContent = ex.message;
      }
    };
  }

  window.TwinAdmin = { render, refresh };
})();
