/* Snooplog viewer: sessions uploaded by the watch, read with the sync code. */
(function () {
  'use strict';
  const L = window.SnoopLogic;
  const CFG = window.SNOOPLOG_CONFIG;
  const $ = id => document.getElementById(id);
  const STORE_KEY = 'snooplog.code';
  const PREFS_KEY = 'snooplog.prefs';
  const ROW_H = 20;          // px, unwrapped rows (virtual list)
  const WRAP_MAX = 20000;    // rows rendered when wrapping
  const PAGE = 10;           // chunks per request (~2 MB)

  const state = {
    code: null, sessions: [], current: null, lines: [], chunks: new Map(), view: [],
    sel: new Set(), anchor: null, loadingId: null, prefs: loadPrefs(),
  };

  // ------------------------------------------------------------------ cloud
  async function rpc(fn, body) {
    const r = await fetch(`${CFG.url}/rest/v1/rpc/${fn}`, {
      method: 'POST',
      headers: { apikey: CFG.key, Authorization: `Bearer ${CFG.key}`, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
    const text = await r.text();
    let data = null; try { data = text ? JSON.parse(text) : null; } catch (_) { /* not json */ }
    if (!r.ok) throw new Error(((data && data.message) || `HTTP ${r.status}`).replace(/^snooplog: /, ''));
    return data;
  }

  // ------------------------------------------------------------------ prefs / code
  function loadPrefs() {
    try { return Object.assign({ minLevel: 'V', wrap: false }, JSON.parse(localStorage.getItem(PREFS_KEY) || '{}')); }
    catch (_) { return { minLevel: 'V', wrap: false }; }
  }
  function savePrefs() { try { localStorage.setItem(PREFS_KEY, JSON.stringify(state.prefs)); } catch (_) {} }

  function setCode(code) {
    state.code = code;
    try { if (code) localStorage.setItem(STORE_KEY, code); else localStorage.removeItem(STORE_KEY); } catch (_) {}
  }

  function boot() {
    const fromUrl = L.codeFromLocation(location.hash, location.search);
    if (fromUrl) {
      setCode(fromUrl);
      // keep the code out of the address bar / history once it's stored
      history.replaceState(null, '', location.pathname);
    } else {
      let saved = null; try { saved = localStorage.getItem(STORE_KEY); } catch (_) {}
      if (saved && L.isValidCode(saved)) state.code = L.normalizeCode(saved);
    }
    if (state.code) showApp(); else showEnter();
  }

  function showEnter(msg) {
    $('app').hidden = true; $('topActions').hidden = true; $('enter').hidden = false;
    $('codeErr').textContent = msg || '';
    setTimeout(() => $('codeInput').focus(), 50);
  }

  async function showApp() {
    $('enter').hidden = true; $('app').hidden = false; $('topActions').hidden = false;
    $('codeChip').textContent = L.formatCode(state.code);
    await refreshSessions(true);
  }

  $('codeForm').addEventListener('submit', async e => {
    e.preventDefault();
    const v = $('codeInput').value;
    if (!L.isValidCode(v)) { $('codeErr').textContent = 'That isn\u2019t a sync code. It\u2019s 12 letters and digits, like K7QM-4XPR-9TWD.'; return; }
    setCode(L.normalizeCode(v)); $('codeInput').value = '';
    showApp();
  });
  $('codeInput').addEventListener('input', e => {
    const n = L.normalizeCode(e.target.value).slice(0, 12);
    const f = L.formatCode(n);
    if (e.target.value !== f && !e.inputType?.startsWith('delete')) e.target.value = f;
  });

  // ------------------------------------------------------------------ sessions
  async function refreshSessions(first) {
    try {
      const list = await rpc('snooplog_list', { p_code: state.code });
      state.sessions = Array.isArray(list) ? list : [];
      renderSessions();
      if (first && state.sessions.length && !state.current && window.matchMedia('(min-width: 800px)').matches) openSession(state.sessions[0].id);
      if (state.current) {
        const fresh = state.sessions.find(s => s.id === state.current.id);
        if (!fresh) closeSession();
        else if (fresh.updated_at !== state.current.updated_at || fresh.bytes !== state.current.bytes) loadMore(fresh, true);
      }
    } catch (e) {
      if (first && /bad sync code/i.test(e.message)) { setCode(null); showEnter('That code didn\u2019t work.'); return; }
      toast('Couldn\u2019t reach the cloud: ' + e.message);
    }
  }

  function renderSessions() {
    const box = $('sessionList'); box.textContent = '';
    $('sessionsCount').textContent = state.sessions.length ? String(state.sessions.length) : '';
    if (!state.sessions.length) {
      const p = document.createElement('div'); p.className = 'none';
      p.innerHTML = 'No sessions yet.<br>On the watch: <b>Grab</b> or <b>Start live</b> with auto-upload on, or open a session and tap <b>Send to cloud</b>.';
      box.appendChild(p); return;
    }
    let lastDay = '';
    for (const s of state.sessions) {
      const d = new Date(s.started_at);
      const day = d.toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric' });
      if (day !== lastDay) { const h = document.createElement('div'); h.className = 'day'; h.textContent = day; box.appendChild(h); lastDay = day; }
      const b = document.createElement('button');
      b.className = 'session' + (state.current && state.current.id === s.id ? ' active' : '');
      b.dataset.id = s.id;
      const time = d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
      const status = !s.complete
        ? `<span class="chip warn">${s.chunks_stored}/${Math.max(s.chunk_count, s.chunks_stored)} uploading</span>`
        : '';
      b.innerHTML = `<div class="s-top"><span class="s-title"></span><span class="s-time">${time}</span></div>
        <div class="s-meta"><span class="chip ${s.kind === 'live' ? 'live' : ''}">${s.kind === 'live' ? 'Live' : 'Grab'}</span>
        <span>${L.fmtCount(s.line_count)} lines</span><span>${L.fmtBytes(s.bytes)}</span>${status}</div>
        <div class="s-sub"></div>`;
      b.querySelector('.s-title').textContent = s.title.split(' \u00b7 ')[0] || 'Session';
      b.querySelector('.s-sub').textContent = [s.filters, s.device].filter(Boolean).join(' \u00b7 ');
      b.addEventListener('click', () => openSession(s.id));
      box.appendChild(b);
    }
  }

  function closeSession() {
    state.current = null; state.lines = []; state.chunks = new Map(); state.view = []; state.sel = new Set();
    $('viewerInner').hidden = true; $('viewerEmpty').hidden = false; document.body.classList.remove('reading');
    renderSessions();
  }

  async function openSession(id) {
    const s = state.sessions.find(x => x.id === id); if (!s) return;
    state.current = s; state.lines = []; state.chunks = new Map(); state.sel = new Set(); state.anchor = null;
    $('viewerEmpty').hidden = true; $('viewerInner').hidden = false; document.body.classList.add('reading');
    $('vTitle').textContent = s.title;
    renderMeta();
    renderSessions();
    applyFilter(true);
    await loadMore(s, false);
  }

  function renderMeta() {
    const s = state.current; if (!s) return;
    const d = new Date(s.started_at);
    const parts = [d.toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' }),
      `${L.fmtCount(s.line_count)} lines`, L.fmtBytes(s.bytes)];
    if (s.device) parts.push(s.device);
    if (s.filters) parts.push(s.filters);
    parts.push(`deleted in ${L.daysLeft(s.expires_at)} days`);
    $('vMeta').textContent = parts.join(' \u00b7 ');
  }

  /** Fetch chunks we don't have (and re-fetch the last one, which grows while a live session uploads). */
  async function loadMore(s, refresh) {
    const id = s.id;
    if (state.loadingId === id) return;
    state.loadingId = id;
    try {
      if (refresh) { state.current = Object.assign({}, s); renderMeta(); }
      let from = state.chunks.size ? Math.max(...state.chunks.keys()) : 0;
      if (!refresh) from = 0;
      const total = Math.max(s.chunks_stored, s.chunk_count);
      while (true) {
        setStatus(total > PAGE ? `Loading\u2026 ${Math.min(from, total)} of ${total} parts` : 'Loading\u2026');
        const page = await rpc('snooplog_get', { p_code: state.code, p_id: id, p_from: from, p_limit: PAGE });
        if (!state.current || state.current.id !== id) return;
        const chunks = page.chunks || [];
        for (const c of chunks) state.chunks.set(c.seq, c.body);
        if (chunks.length < PAGE) break;
        from = chunks[chunks.length - 1].seq + 1;
      }
      const text = [...state.chunks.keys()].sort((a, b) => a - b).map(k => state.chunks.get(k)).join('');
      state.lines = L.splitLines(text).map(L.parseLine);
      applyFilter(!refresh);
      if (!refresh) scrollToEnd();
      setStatus('');
    } catch (e) {
      setStatus('Couldn\u2019t load: ' + e.message);
    } finally {
      if (state.loadingId === id) state.loadingId = null;
    }
  }

  // ------------------------------------------------------------------ filters + list
  function buildLevels() {
    const box = $('levels'); box.textContent = '';
    for (const lv of L.LEVELS) {
      const b = document.createElement('button');
      b.textContent = lv; b.className = 'lv lv-' + lv + (state.prefs.minLevel === lv ? ' on' : '');
      b.title = { V: 'Verbose and up (everything)', D: 'Debug and up', I: 'Info and up', W: 'Warnings and up', E: 'Errors and up', F: 'Fatal only' }[lv];
      b.addEventListener('click', () => { state.prefs.minLevel = lv; savePrefs(); buildLevels(); applyFilter(true); });
      box.appendChild(b);
    }
  }

  let filterTimer = 0;
  function scheduleFilter() { clearTimeout(filterTimer); filterTimer = setTimeout(() => applyFilter(true), 120); }

  function applyFilter(resetSel) {
    const m = L.makeMatcher($('search').value);
    $('search').classList.toggle('bad', !!m.error);
    state.view = L.filterLines(state.lines, { minLevel: state.prefs.minLevel, tag: $('tagFilter').value, search: $('search').value });
    if (resetSel) { state.sel = new Set(); state.anchor = null; }
    const filtered = state.view.length !== state.lines.length;
    $('copyAll').textContent = filtered ? `Copy ${L.fmtCount(state.view.length)} shown` : 'Copy all';
    $('download').textContent = filtered ? 'Download shown' : 'Download .txt';
    updateSelButtons();
    if (!state.loadingId) setStatus(m.error || (state.lines.length && !state.view.length ? 'No lines match the filters.' : ''));
    if (resetSel && !state.prefs.wrap) scrollToEnd(); else renderRows(true);
  }

  function updateSelButtons() {
    const n = state.sel.size;
    $('copySel').disabled = n === 0;
    $('copySel').textContent = n ? `Copy ${L.fmtCount(n)} selected` : 'Copy selected';
    $('clearSel').hidden = n === 0;
  }

  const log = $('log'), sizer = $('logSizer'), rowsBox = $('logRows');
  function rowEl(vi) {
    const l = state.lines[state.view[vi]];
    const d = document.createElement('div');
    d.className = 'row lv-' + (l.level || 'M') + (state.sel.has(vi) ? ' sel' : '');
    d.dataset.vi = vi;
    if (l.level) {
      const t = document.createElement('span'); t.className = 't'; t.textContent = l.time.slice(6) + ' ';
      const g = document.createElement('span'); g.className = 'g'; g.textContent = l.tag;
      d.append(t, l.level + ' ', g, ': ' + l.msg);
    } else d.textContent = l.raw;
    return d;
  }

  function renderRows(force) {
    const wrap = state.prefs.wrap;
    log.classList.toggle('wrap', wrap);
    const n = state.view.length;
    if (wrap) {
      if (!force) return;
      sizer.style.height = ''; rowsBox.style.transform = '';
      rowsBox.textContent = '';
      const start = Math.max(0, n - WRAP_MAX);
      const frag = document.createDocumentFragment();
      if (start > 0) { const note = document.createElement('div'); note.className = 'row note'; note.textContent = `Wrap shows the last ${L.fmtCount(WRAP_MAX)} of ${L.fmtCount(n)} lines. Narrow the filters (or turn Wrap off) to see the rest.`; frag.appendChild(note); }
      for (let i = start; i < n; i++) frag.appendChild(rowEl(i));
      rowsBox.appendChild(frag);
      return;
    }
    sizer.style.height = (n * ROW_H) + 'px';
    const top = log.scrollTop, h = log.clientHeight || 600;
    const first = Math.max(0, Math.floor(top / ROW_H) - 30);
    const last = Math.min(n, Math.ceil((top + h) / ROW_H) + 30);
    if (!force && rowsBox.dataset.first == first && rowsBox.dataset.last == last) return;
    rowsBox.dataset.first = first; rowsBox.dataset.last = last;
    rowsBox.style.transform = `translateY(${first * ROW_H}px)`;
    rowsBox.textContent = '';
    const frag = document.createDocumentFragment();
    for (let i = first; i < last; i++) frag.appendChild(rowEl(i));
    rowsBox.appendChild(frag);
  }
  log.addEventListener('scroll', () => { if (!state.prefs.wrap) requestAnimationFrame(() => renderRows(false)); }, { passive: true });
  window.addEventListener('resize', () => renderRows(true));

  function scrollToEnd() { log.scrollTop = log.scrollHeight; renderRows(true); }

  const coarse = window.matchMedia('(pointer: coarse)').matches;
  // shift-click selects a range of rows, not text
  rowsBox.addEventListener('mousedown', e => { if (e.shiftKey) e.preventDefault(); });
  rowsBox.addEventListener('click', e => {
    const r = e.target.closest('.row'); if (!r || r.dataset.vi == null) return;
    if (!e.shiftKey && window.getSelection && String(window.getSelection()).length) return;   // the user is selecting text natively
    const vi = +r.dataset.vi;
    const res = L.select(state.sel, state.anchor, vi, { shift: e.shiftKey, toggle: e.ctrlKey || e.metaKey || coarse });
    state.sel = res.sel; state.anchor = res.anchor;
    updateSelButtons(); renderRows(true);
  });

  // ------------------------------------------------------------------ copy / download / delete
  function textOf(indexes) { return indexes.map(i => state.lines[i].raw).join('\n') + (indexes.length ? '\n' : ''); }
  function shownText() { return textOf(state.view); }
  function selectedText() { return textOf([...state.sel].sort((a, b) => a - b).map(vi => state.view[vi])); }

  async function copy(text, what) {
    try {
      if (navigator.clipboard && window.isSecureContext) await navigator.clipboard.writeText(text);
      else {
        const ta = document.createElement('textarea'); ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
        document.body.appendChild(ta); ta.select(); document.execCommand('copy'); ta.remove();
      }
      toast(`Copied ${what}`);
    } catch (e) { toast('Copy failed: ' + e.message); }
  }

  $('copyAll').addEventListener('click', () => copy(shownText(), `${L.fmtCount(state.view.length)} lines`));
  $('copySel').addEventListener('click', () => copy(selectedText(), `${L.fmtCount(state.sel.size)} lines`));
  $('clearSel').addEventListener('click', () => { state.sel = new Set(); state.anchor = null; updateSelButtons(); renderRows(true); });
  $('download').addEventListener('click', () => {
    if (!state.current) return;
    const blob = new Blob([shownText()], { type: 'text/plain;charset=utf-8' });
    const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = L.fileName(state.current);
    document.body.appendChild(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  });
  $('deleteSession').addEventListener('click', async () => {
    const s = state.current; if (!s) return;
    if (!confirm(`Delete \u201C${s.title}\u201D from the cloud? (The copy on the watch stays.)`)) return;
    try { await rpc('snooplog_delete', { p_code: state.code, p_id: s.id }); toast('Deleted'); closeSession(); refreshSessions(); }
    catch (e) { toast('Delete failed: ' + e.message); }
  });

  document.addEventListener('keydown', e => {
    const typing = /INPUT|TEXTAREA/.test(document.activeElement && document.activeElement.tagName);
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'c' && state.sel.size && !typing && !String(window.getSelection())) {
      e.preventDefault(); copy(selectedText(), `${L.fmtCount(state.sel.size)} lines`);
    } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'a' && document.activeElement === log) {
      e.preventDefault(); state.sel = new Set(state.view.map((_, i) => i)); state.anchor = 0; updateSelButtons(); renderRows(true);
    } else if (e.key === 'Escape') {
      if (state.sel.size) { state.sel = new Set(); updateSelButtons(); renderRows(true); } else $('menu').hidden = true;
    } else if (!typing && e.key === '/') { e.preventDefault(); $('search').focus(); }
    else if (!typing && e.key.toLowerCase() === 'r' && !e.ctrlKey && !e.metaKey) refreshSessions();
  });

  // ------------------------------------------------------------------ top bar
  $('refreshBtn').addEventListener('click', () => refreshSessions());
  $('backBtn').addEventListener('click', closeSession);
  $('menuBtn').addEventListener('click', e => { e.stopPropagation(); const m = $('menu'); m.hidden = !m.hidden; $('menuBtn').setAttribute('aria-expanded', String(!m.hidden)); });
  document.addEventListener('click', e => { if (!e.target.closest('#menu')) $('menu').hidden = true; });
  $('changeCode').addEventListener('click', () => { closeSession(); state.code = null; showEnter(); });
  $('forgetCode').addEventListener('click', () => { closeSession(); setCode(null); showEnter('Forgotten on this device.'); });
  $('deleteAll').addEventListener('click', async () => {
    if (!confirm('Delete ALL cloud logs for this code? The copies on the watch stay.')) return;
    try { const n = await rpc('snooplog_delete_all', { p_code: state.code }); toast(`Deleted ${n} sessions`); closeSession(); refreshSessions(); }
    catch (e) { toast('Delete failed: ' + e.message); }
  });
  $('tagFilter').addEventListener('input', scheduleFilter);
  $('search').addEventListener('input', scheduleFilter);
  $('wrapChk').checked = !!state.prefs.wrap;
  $('wrapChk').addEventListener('change', e => { state.prefs.wrap = e.target.checked; savePrefs(); renderRows(true); if (!e.target.checked) scrollToEnd(); });

  function setStatus(t) { $('vStatus').textContent = t; $('vStatus').hidden = !t; }
  let toastTimer = 0;
  function toast(t) { const el = $('toast'); el.textContent = t; el.classList.add('show'); clearTimeout(toastTimer); toastTimer = setTimeout(() => el.classList.remove('show'), 2600); }

  // keep fresh while open: sessions every 20 s (a live session's new lines show up as the watch uploads them)
  setInterval(() => { if (state.code && !document.hidden && !$('app').hidden) refreshSessions(); }, 20000);
  document.addEventListener('visibilitychange', () => { if (!document.hidden && state.code && !$('app').hidden) refreshSessions(); });
  window.addEventListener('hashchange', () => { const c = L.codeFromLocation(location.hash, ''); if (c) { setCode(c); history.replaceState(null, '', location.pathname); closeSession(); showApp(); } });

  if ('serviceWorker' in navigator && location.protocol === 'https:') navigator.serviceWorker.register('sw.js').catch(() => {});
  buildLevels();
  boot();
})();
