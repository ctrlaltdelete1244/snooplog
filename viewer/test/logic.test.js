// node viewer/test/logic.test.js
const L = require('../logic.js');
const assert = require('assert');
assert.strictEqual(L.normalizeCode(' k7qm-4xpr 9twd '), 'K7QM4XPR9TWD');
assert.ok(L.isValidCode('k7qm-4xpr-9twd')); assert.ok(!L.isValidCode('K7QM-4XPR-9TW0')); assert.ok(!L.isValidCode('short'));
assert.strictEqual(L.formatCode('K7QM4XPR9TWD'), 'K7QM-4XPR-9TWD');
assert.strictEqual(L.codeFromLocation('#code=K7QM-4XPR-9TWD', ''), 'K7QM4XPR9TWD');
assert.strictEqual(L.codeFromLocation('#K7QM4XPR9TWD', ''), 'K7QM4XPR9TWD');
assert.strictEqual(L.codeFromLocation('', '?code=k7qm-4xpr-9twd'), 'K7QM4XPR9TWD');
assert.strictEqual(L.codeFromLocation('#code=nope', ''), null);
const raw = [
  '--------- beginning of main',
  '12-30 18:50:01.101  1201  1201 I ActivityManager: Start proc 4321:com.greywolf.relay',
  '12-30 18:50:01.230  4321  4340 D RelayLink: hello: there',
  '12-30 18:50:02.411  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main',
  '12-30 18:50:02.412  4321  4321 V Foo:',
  '01-01 00:00:00.000     1     1 A libc: abort',
];
const lines = raw.map(L.parseLine);
assert.strictEqual(lines[0].level, null);
assert.strictEqual(lines[2].tag, 'RelayLink'); assert.strictEqual(lines[2].msg, 'hello: there');
assert.strictEqual(lines[4].level, 'V'); assert.strictEqual(lines[4].tag, 'Foo');
assert.strictEqual(lines[5].level, 'F');
assert.deepStrictEqual(L.filterLines(lines, {}), [0, 1, 2, 3, 4, 5]);
assert.deepStrictEqual(L.filterLines(lines, { minLevel: 'W' }), [3, 5]);
assert.deepStrictEqual(L.filterLines(lines, { tag: 'relay' }), [2]);
assert.deepStrictEqual(L.filterLines(lines, { search: 'FATAL' }), [3]);
assert.deepStrictEqual(L.filterLines(lines, { search: '/start proc \\d+/' }), [1]);
assert.ok(L.makeMatcher('/(/').error);
assert.deepStrictEqual(L.splitLines('a\nb\n'), ['a', 'b']);
let s = L.select(new Set(), null, 3); assert.deepStrictEqual([...s.sel], [3]);
s = L.select(s.sel, s.anchor, 6, { shift: true }); assert.deepStrictEqual([...s.sel].sort(), [3, 4, 5, 6]);
s = L.select(s.sel, s.anchor, 4, { toggle: true }); assert.deepStrictEqual([...s.sel].sort(), [3, 5, 6]);
s = L.select(s.sel, s.anchor, 9); assert.deepStrictEqual([...s.sel], [9]);
assert.strictEqual(L.fmtBytes(500), '500 B'); assert.strictEqual(L.fmtBytes(2048), '2 KB'); assert.strictEqual(L.fmtBytes(3 * 1048576), '3.0 MB');
assert.ok(/^snooplog-live-\d{8}-\d{4}\.txt$/.test(L.fileName({ kind: 'live', started_at: '2026-12-30T18:50:00Z' })));
console.log('viewer logic: all tests passed');
