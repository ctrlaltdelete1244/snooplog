// Pure helpers shared by the viewer and its tests (node test/logic.test.js). No DOM here.
(function (root) {
  'use strict';
  const ALPHABET = '23456789ABCDEFGHJKMNPQRSTUVWXYZ';
  const LEVELS = ['V', 'D', 'I', 'W', 'E', 'F'];
  const RANK = { V: 0, D: 1, I: 2, W: 3, E: 4, F: 5, A: 5 };
  const THREADTIME = /^(\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*:(?:\s(.*))?$/;

  function normalizeCode(s) { return String(s || '').toUpperCase().replace(/[^A-Z0-9]/g, ''); }
  function isValidCode(s) { const n = normalizeCode(s); return n.length === 12 && [...n].every(c => ALPHABET.includes(c)); }
  function formatCode(s) { return (normalizeCode(s).match(/.{1,4}/g) || []).join('-'); }
  /** #code=ABCD-EFGH-JKMN (also accepts #ABCD... and ?code=). */
  function codeFromLocation(hash, search) {
    const h = String(hash || '').replace(/^#/, '');
    const m = /(?:^|&)code=([^&]+)/.exec(h) || /(?:^|&)code=([^&]+)/.exec(String(search || '').replace(/^\?/, ''));
    const c = m ? decodeURIComponent(m[1]) : h;
    return isValidCode(c) ? normalizeCode(c) : null;
  }

  function parseLine(raw) {
    const m = THREADTIME.exec(raw);
    if (!m) return { raw, level: null, time: '', pid: -1, tag: '', msg: raw };
    const lv = m[4] === 'A' ? 'F' : m[4];
    return { raw, level: lv, time: m[1], pid: +m[2], tid: +m[3], tag: m[5].trim(), msg: m[6] || '' };
  }

  function splitLines(text) {
    const out = text.split('\n');
    if (out.length && out[out.length - 1] === '') out.pop();
    return out;
  }

  /** search: plain text (any case) or /regex/flags. Returns a test function, or an error string. */
  function makeMatcher(search) {
    const s = String(search || '').trim();
    if (!s) return { test: () => true };
    const rx = /^\/(.+)\/([a-z]*)$/.exec(s);
    if (rx) {
      try { const r = new RegExp(rx[1], rx[2].includes('i') ? rx[2] : rx[2] + 'i'); return { test: l => r.test(l) }; }
      catch (e) { return { error: 'Bad regex: ' + e.message, test: () => true }; }
    }
    const low = s.toLowerCase();
    return { test: l => l.toLowerCase().includes(low) };
  }

  /** Indexes of lines that pass. minLevel 'V' keeps meta lines too. */
  function filterLines(lines, { minLevel = 'V', tag = '', search = '' } = {}) {
    const min = RANK[minLevel] || 0;
    const t = String(tag || '').trim().toLowerCase();
    const m = makeMatcher(search);
    const out = [];
    for (let i = 0; i < lines.length; i++) {
      const l = lines[i];
      if (l.level == null) { if (min === 0 && !t && m.test(l.raw)) out.push(i); continue; }
      if (RANK[l.level] < min) continue;
      if (t && !l.tag.toLowerCase().includes(t)) continue;
      if (!m.test(l.raw)) continue;
      out.push(i);
    }
    return out;
  }

  function fmtBytes(b) {
    if (b < 1024) return b + ' B';
    if (b < 1048576) return Math.round(b / 1024) + ' KB';
    return (b / 1048576).toFixed(1) + ' MB';
  }
  function fmtCount(n) { return Number(n || 0).toLocaleString('en-US'); }
  function daysLeft(expiresAt, now) { return Math.max(0, Math.ceil((new Date(expiresAt) - (now || Date.now())) / 86400000)); }

  function fileName(session) {
    const t = new Date(session.started_at || Date.now());
    const p = n => String(n).padStart(2, '0');
    const stamp = `${t.getFullYear()}${p(t.getMonth() + 1)}${p(t.getDate())}-${p(t.getHours())}${p(t.getMinutes())}`;
    const kind = (session.kind || 'log').replace(/[^a-z]/gi, '');
    return `snooplog-${kind}-${stamp}.txt`;
  }

  /** Selection of row indexes (into the filtered view) with click / shift-click / ctrl-click semantics. */
  function select(sel, anchor, idx, { shift = false, toggle = false } = {}) {
    const next = new Set(toggle || shift ? sel : []);
    if (shift && anchor != null) {
      const [a, b] = anchor < idx ? [anchor, idx] : [idx, anchor];
      for (let i = a; i <= b; i++) next.add(i);
      return { sel: next, anchor };
    }
    if (toggle && next.has(idx)) next.delete(idx); else next.add(idx);
    return { sel: next, anchor: idx };
  }

  const api = { ALPHABET, LEVELS, RANK, normalizeCode, isValidCode, formatCode, codeFromLocation, parseLine, splitLines,
    makeMatcher, filterLines, fmtBytes, fmtCount, daysLeft, fileName, select };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.SnoopLogic = api;
})(this);
