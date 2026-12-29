// Dựng gói dữ liệu ngoại tuyến cho app từ dữ liệu OSM đã tải.
// Chạy: node pipeline/build.mjs  ->  dist/vn-data.zip, dist/manifest.json, dist/report.json
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { dist, bearing, Grid, parseSpeed, simplify } from './geo.mjs';
import { buildIndex, geocodeAll } from './geocode.mjs';
import { makeZip } from './zip.mjs';
import { KIND, CLASS, SRC, encodeTile, tileKey, TILE } from './format.mjs';

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const CACHE = path.join(ROOT, '.cache'), OUT = path.join(ROOT, '..', 'dist');
const load = n => JSON.parse(fs.readFileSync(path.join(CACHE, n + '.json')));
const files = p => fs.readdirSync(CACHE).filter(f => f.startsWith(p) && f.endsWith('.json')).map(f => f.slice(0, -5)).sort();
const E6 = v => Math.round(v * 1e6);
const pk = p => E6(p.lat) * 1e9 + E6(p.lon);
const report = {};

// ---------- 1. Khu đông dân cư (ước lượng) ----------
// OSM Việt Nam gần như không có biển R.420/R.421, nên dùng mật độ đường dân sinh quanh tuyến.
const DCELL = 0.002, dense = new Map();
const dkey = (i, j) => i * 100_000 + j;
let osmBase = '9999';
for (const f of files('dense-')) {
  const j = load(f);
  for (const e of j.elements) if (e.center) {
    const k = dkey(Math.floor(e.center.lat / DCELL), Math.floor(e.center.lon / DCELL));
    dense.set(k, (dense.get(k) || 0) + 1);
  }
}
export function density(lat, lon) { // số đường dân sinh trong vùng 5x5 ô, khoảng 1,1 km mỗi cạnh
  const i = Math.floor(lat / DCELL), j = Math.floor(lon / DCELL);
  let s = 0;
  for (let a = -2; a <= 2; a++) for (let b = -2; b <= 2; b++) s += dense.get(dkey(i + a, j + b)) || 0;
  return s;
}
const URBAN_MIN = 14;

// ---------- 2. Đường ----------
const ways = new Map();
for (const f of [...files('roads-'), 'minor']) {
  const j = load(f);
  if (j.osm3s?.timestamp_osm_base < osmBase) osmBase = j.osm3s.timestamp_osm_base;
  for (const w of j.elements) if (w.type === 'way' && w.geometry?.length > 1) ways.set(w.id, w);
}
const isMain = t => /^(motorway|trunk|primary|secondary|tertiary)/.test(t.highway);
const banned = t => t.motorcar === 'no' || (t.motor_vehicle === 'no' && !/^(yes|designated|permissive)$/.test(t.motorcar || ''));

const roads = [];
let split = 0;
for (const w of ways.values()) {
  const t = w.tags;
  if (banned(t) || t.access === 'no' || t.area === 'yes') continue;
  let g = w.geometry.filter(Boolean);
  let f = parseSpeed(t['maxspeed:motorcar:forward'] || t['maxspeed:forward'] || t['maxspeed:motorcar'] || t.maxspeed);
  let b = parseSpeed(t['maxspeed:motorcar:backward'] || t['maxspeed:backward'] || t['maxspeed:motorcar'] || t.maxspeed);
  let oneway = /^(yes|true|1)$/.test(t.oneway || '') || t.junction === 'roundabout' || (/^motorway/.test(t.highway) && t.oneway !== 'no');
  if (t.oneway === '-1') { oneway = true; g = [...g].reverse(); [f, b] = [b, f]; }
  const link = t.highway.endsWith('_link'), cls = CLASS[t.highway.replace('_link', '')];
  const lanes = parseInt(t.lanes) || 0;
  // Đường một chiều chưa ghi số làn: chỉ coi là từ 2 làn trở lên với quốc lộ/đường trục, không tính nhánh rẽ.
  const multi = oneway && (lanes ? lanes >= 2 : (!link && cls <= CLASS.secondary));
  const base = {
    id: w.id, cls, link, oneway, multi, f, b, lanes: Math.min(lanes, 20),
    truck: parseSpeed(t['maxspeed:hgv']), min: parseSpeed(t.minspeed), tunnel: t.tunnel === 'yes',
    name: (t['name:vi'] || t.name || t.ref || '').slice(0, 80), ref: (t.ref || '').slice(0, 30),
  };
  // Tách đường tại chỗ đổi tính chất đô thị, bỏ đoạn vụn dưới 400 m.
  const u = g.map(p => density(p.lat, p.lon) >= URBAN_MIN);
  const runs = [];
  for (let i = 0; i < g.length; i++) {
    if (!runs.length || runs.at(-1).u !== u[i]) runs.push({ u: u[i], s: i, e: i, len: 0 });
    else { runs.at(-1).e = i; }
    if (i) runs.at(-1).len += dist(g[i - 1].lat, g[i - 1].lon, g[i].lat, g[i].lon);
  }
  while (runs.length > 1) {
    let k = 0; for (let i = 1; i < runs.length; i++) if (runs[i].len < runs[k].len) k = i;
    if (runs[k].len >= 400) break;
    const nb = k === 0 ? 1 : k === runs.length - 1 ? k - 1 : (runs[k - 1].len > runs[k + 1].len ? k - 1 : k + 1);
    const a = Math.min(k, nb), m = { u: runs[nb].u, s: runs[a].s, e: runs[a + 1].e, len: runs[k].len + runs[nb].len };
    runs.splice(a, 2, m);
  }
  if (runs.length > 1) split++;
  // Gộp các đoạn liền nhau cùng tính chất sau khi trộn.
  const pieces = [];
  for (const r of runs) { const l = pieces.at(-1); if (l && l.u === r.u) l.e = r.e; else pieces.push({ ...r }); }
  pieces.forEach((r, i) => {
    const pts = g.slice(r.s, Math.min(g.length, r.e + (i < pieces.length - 1 ? 2 : 1)));
    if (pts.length > 1) roads.push({ ...base, id: w.id * 64 + Math.min(i, 63), urban: r.u, pts });
  });
}
report.roads = { ways: ways.size, pieces: roads.length, split, tagged: roads.filter(r => r.f || r.b).length };

// ---------- 3. Kiểm tra ước lượng đô thị bằng các đường đã gắn tốc độ ----------
{
  const rows = [6, 10, 14, 20, 30, 45].map(th => {
    let ok50 = 0, n50 = 0, ok80 = 0, n80 = 0;
    for (const w of ways.values()) {
      const t = w.tags, s = parseSpeed(t.maxspeed);
      if (t.oneway === 'yes' || /^motorway/.test(t.highway) || (s !== 50 && s !== 80)) continue;
      const m = w.geometry[w.geometry.length >> 1], urb = density(m.lat, m.lon) >= th;
      if (s === 50) { n50++; if (urb) ok50++; } else { n80++; if (!urb) ok80++; }
    }
    return { th, urban50: +(ok50 / n50).toFixed(3), n50, rural80: +(ok80 / n80).toFixed(3), n80 };
  });
  report.urbanCheck = { chosen: URBAN_MIN, rows };
}

// ---------- 4. Điểm cảnh báo ----------
const pois = [];
const add = (kind, lat, lon, o = {}) => pois.push({ kind, lat, lon, value: 0, dir: -1, src: SRC.osm, flags: 0, label: '', ...o });

const pts = load('points').elements;
for (const n of pts.filter(n => n.tags.highway === 'speed_camera'))
  add(KIND.speedCamera, n.lat, n.lon, { value: parseSpeed(n.tags.maxspeed), label: n.tags.name || '' });
for (const n of pts.filter(n => n.tags.surveillance === 'traffic' && n.tags.highway !== 'speed_camera'))
  add(KIND.trafficCamera, n.lat, n.lon, { label: n.tags.name || '' });

// Biển báo riêng lẻ.
const SIGN = [
  [/P[.\s]?101/, KIND.noEntry], [/P[.\s]?102/, KIND.noEntry], [/P[.\s]?103/, KIND.noCar], [/P[.\s]?106/, KIND.noTruck],
  [/P[.\s]?115/, KIND.maxWeight], [/P[.\s]?117/, KIND.maxHeight], [/P[.\s]?123[.\s]?a/i, KIND.noLeft], [/P[.\s]?123[.\s]?b/i, KIND.noRight],
  [/P[.\s]?124/, KIND.noUturn], [/P[.\s]?125/, KIND.noOvertaking], [/P[.\s]?13[01]/, KIND.noStopping], [/P[.\s]?127/, KIND.maxspeedSign],
  [/R[.\s]?420/, KIND.urbanStart], [/R[.\s]?421/, KIND.urbanEnd],
];
const signStat = {};
for (const n of pts.filter(n => n.tags.traffic_sign)) {
  for (const raw of n.tags.traffic_sign.split(/[;,]/)) {
    const s = raw.trim();
    let k = SIGN.find(([re]) => re.test(s))?.[1];
    if (!k) k = { maxspeed: KIND.maxspeedSign, overtaking: KIND.noOvertaking, no_entry: KIND.noEntry, maxweight: KIND.maxWeight, maxheight: KIND.maxHeight }[s];
    signStat[s] = (signStat[s] || 0) + 1;
    if (!k) continue;
    const ang = /\[(\d+(?:\.\d+)?)\]/.exec(s);
    const v = k === KIND.maxspeedSign ? (ang ? parseSpeed(ang[1]) : parseSpeed(n.tags.maxspeed))
      : k === KIND.maxWeight ? Math.round(10 * parseFloat(ang?.[1] || n.tags.maxweight || 0)) : k === KIND.maxHeight ? Math.round(10 * parseFloat(ang?.[1] || n.tags.maxheight || 0)) : 0;
    if ([KIND.maxspeedSign, KIND.maxWeight, KIND.maxHeight].includes(k) && !v) continue; // biển không có số thì không cảnh báo được
    add(k, n.lat, n.lon, { value: v || 0 });
  }
}
report.signs = Object.entries(signStat).sort((a, b) => b[1] - a[1]).slice(0, 60);

// Quan hệ: camera có hướng và cấm rẽ.
const rel = load('relations').elements;
const TURN = {
  no_left_turn: KIND.noLeft, no_right_turn: KIND.noRight, no_u_turn: KIND.noUturn, no_straight_on: KIND.noStraight, no_entry: KIND.noEntry,
  only_straight_on: KIND.onlyStraight, only_left_turn: KIND.onlyLeft, only_right_turn: KIND.onlyRight,
};
const at = m => m.type === 'node' ? { lat: m.lat, lon: m.lon } : null;
const stat = { turn: 0, turnHgv: 0, turnSkipped: 0, enforcement: 0 };
const timeOf = c => { const m = /@\s*\(?([^)]*)\)?/.exec(c || ''); return m ? m[1].trim().slice(0, 60) : ''; };
for (const r of rel) {
  const t = r.tags, ms = r.members || [];
  if (t.type === 'enforcement') {
    const dev = ms.filter(m => m.role === 'device').map(at).filter(Boolean), from = ms.filter(m => m.role === 'from').map(at).filter(Boolean);
    for (const d of dev) {
      const f = from[0], ok = f && dist(f.lat, f.lon, d.lat, d.lon) > 15;
      add(t.enforcement === 'maxspeed' ? KIND.speedCamera : t.enforcement === 'traffic_signals' ? KIND.redLightCamera : KIND.trafficCamera,
        d.lat, d.lon, { value: parseSpeed(t.maxspeed), dir: ok ? Math.round(bearing(f.lat, f.lon, d.lat, d.lon)) % 360 : -1 });
      stat.enforcement++;
    }
    continue;
  }
  if (/\b(motorcar|motor_vehicle)\b/.test(t.except || '')) { stat.turnSkipped++; continue; }
  const cond = t['restriction:conditional'];
  const val = t.restriction || t['restriction:motorcar'] || (cond && cond.split('@')[0].trim());
  const hgv = !val && t['restriction:hgv'];
  const kind = TURN[val || hgv];
  const via = ms.find(m => m.role === 'via'), from = ms.find(m => m.role === 'from' && m.type === 'way' && m.geometry?.length > 1);
  if (!kind || !via || !from) { stat.turnSkipped++; continue; }
  const vg = via.type === 'node' ? [at(via)] : via.geometry?.filter(Boolean);
  if (!vg?.length) { stat.turnSkipped++; continue; }
  // Đầu nào của đường "from" chạm "via" thì xe đang đi về phía đó.
  const g = from.geometry.filter(Boolean), a = g[0], z = g.at(-1);
  const near = p => Math.min(...vg.map(v => dist(v.lat, v.lon, p.lat, p.lon)));
  const fwd = near(z) <= near(a), end = fwd ? z : a;
  if (near(end) > 5) { stat.turnSkipped++; continue; }
  const seq = fwd ? [...g].reverse() : g;   // từ nút ngược về phía xe tới
  let back = seq[1], acc = 0;
  for (let i = 1; i < seq.length; i++) { acc += dist(seq[i - 1].lat, seq[i - 1].lon, seq[i].lat, seq[i].lon); back = seq[i]; if (acc > 25) break; }
  add(kind, end.lat, end.lon, { dir: Math.round(bearing(back.lat, back.lon, end.lat, end.lon)) % 360, flags: hgv ? 1 : 0, label: cond && !t.restriction ? timeOf(cond) : '' });
  hgv ? stat.turnHgv++ : stat.turn++;
}
report.relations = stat;

// Lệnh cấm gắn trên đường: đặt điểm báo ở lối vào đoạn cấm, tức là đầu đoạn không nối tiếp đoạn cấm cùng loại.
const mainNodes = new Set();
for (const r of roads) if (r.cls <= CLASS.tertiary) for (const p of r.pts) mainNodes.add(pk(p));
const num = v => { const m = /^\s*(\d+(?:[.,]\d+)?)/.exec(v || ''); return m ? parseFloat(m[1].replace(',', '.')) : 0; };
const RULES = [
  { kind: KIND.noCar, on: t => banned(t) },
  { kind: KIND.noTruck, flags: 1, on: t => t.hgv === 'no' && !banned(t) },
  { kind: KIND.noTruck, flags: 1, on: t => /^no\b/.test(t['hgv:conditional'] || '') && t.hgv !== 'no', label: t => timeOf(t['hgv:conditional']) },
  { kind: KIND.maxWeight, on: t => num(t.maxweight) > 0, value: t => Math.round(num(t.maxweight) * 10) },
  { kind: KIND.maxHeight, on: t => num(t.maxheight) > 0, value: t => Math.round(num(t.maxheight) * 10) },
  { kind: KIND.noOvertaking, on: t => t.overtaking === 'no' },
];
report.accessPoints = {};
for (const rule of RULES) {
  const hit = [...ways.values()].filter(w => rule.on(w.tags));
  const sig = w => `${rule.value?.(w.tags) ?? ''}|${rule.label?.(w.tags) ?? ''}`;
  const ends = new Map();
  for (const w of hit) for (const p of [w.geometry[0], w.geometry.at(-1)]) { const k = pk(p) + '|' + sig(w); ends.set(k, (ends.get(k) || 0) + 1); }
  let n = 0;
  for (const w of hit) {
    const g = w.geometry, t = w.tags;
    const put = (p, q) => {
      if (ends.get(pk(p) + '|' + sig(w)) > 1 || !mainNodes.has(pk(p))) return;
      n++;
      add(rule.kind, p.lat, p.lon, { dir: Math.round(bearing(p.lat, p.lon, q.lat, q.lon)) % 360, flags: rule.flags || 0, value: rule.value?.(t) || 0, label: rule.label?.(t) || t.name?.slice(0, 60) || '' });
    };
    const ow = /^(yes|1|true)$/.test(t.oneway || '');
    if (t.oneway !== '-1') put(g[0], g[1]);
    if (!ow) put(g.at(-1), g.at(-2));
  }
  report.accessPoints[Object.keys(KIND).find(k => KIND[k] === rule.kind) + (rule.label ? ':giờ' : '')] = n;
}

// ---------- 5. Camera theo danh sách công bố + cộng đồng ----------
report.cities = {};
const located = {}, unresolved = {};
for (const f of fs.readdirSync(path.join(ROOT, 'sources')).filter(f => f.endsWith('.json')).sort()) {
  const c = JSON.parse(fs.readFileSync(path.join(ROOT, 'sources', f)));
  if (!c.city) continue;
  const list = [...c.active.map(name => ({ name, status: 'active' })), ...(c.planned || []).map(name => ({ name, status: 'planned' }))];
  const geo = geocodeAll(list, buildIndex(load('names-' + c.city).elements, c.ascii));
  // flags bit 1 (giá trị 2): điểm dự kiến, chưa xác nhận đã chạy.
  for (const p of geo.ok) add(KIND[c.kind], p.lat, p.lon, { src: SRC[c.src], flags: p.status === 'planned' ? 2 : 0, label: p.name });
  const n = s => geo.ok.filter(p => p.status === s).length;
  report.cities[c.city] = { active: `${n('active')}/${c.active.length}`, planned: `${n('planned')}/${(c.planned || []).length}` };
  located[c.city] = geo.ok; unresolved[c.city] = geo.unresolved;
}

const com = path.join(ROOT, 'sources', 'community.geojson');
report.community = 0;
if (fs.existsSync(com)) for (const f of JSON.parse(fs.readFileSync(com)).features) {
  const p = f.properties, [lon, lat] = f.geometry.coordinates;
  if (!KIND[p.kind] || !(lat > 8 && lat < 24 && lon > 102 && lon < 118)) { console.warn('Bỏ điểm cộng đồng sai:', JSON.stringify(f).slice(0, 120)); continue; }
  add(KIND[p.kind], lat, lon, { value: p.value | 0, dir: Number.isFinite(p.dir) ? p.dir : -1, src: p.source === 'press' ? SRC.press : SRC.community, label: (p.label || '').slice(0, 80) });
  report.community++;
}

// Bỏ trùng: cùng loại, gần nhau, cùng hướng. Giữ điểm có nhiều thông tin hơn.
const CAMS = new Set([KIND.speedCamera, KIND.redLightCamera, KIND.trafficCamera, KIND.aiCamera]);
const g2 = new Grid(0.001), kept = [];
const score = p => (p.value ? 4 : 0) + (p.dir >= 0 ? 2 : 0) + (p.flags & 2 ? 0 : 1);
for (const p of pois.sort((a, b) => score(b) - score(a))) {
  const r = CAMS.has(p.kind) ? 40 : 15;
  let dup = false;
  for (const q of g2.near(p.lat, p.lon)) {
    if (q.kind !== p.kind || dist(p.lat, p.lon, q.lat, q.lon) > r || (p.value && q.value && p.value !== q.value) || (p.flags & 1) !== (q.flags & 1)) continue;
    const d = p.dir < 0 || q.dir < 0 ? (CAMS.has(p.kind) ? 0 : p.dir === q.dir ? 0 : 180) : Math.abs(((p.dir - q.dir + 540) % 360) - 180);
    if (d < 30) { dup = true; break; }
  }
  if (!dup) { kept.push(p); g2.add(p.lat, p.lon, p); }
}
report.pois = { raw: pois.length, kept: kept.length, byKind: {} };
for (const p of kept) { const k = Object.keys(KIND).find(k => KIND[k] === p.kind); report.pois.byKind[k] = (report.pois.byKind[k] || 0) + 1; }

// ---------- 6. Chia ô và đóng gói ----------
// Rút gọn sau cùng, vì bước 4 cần đủ đỉnh để biết đường nào nối đường nào.
for (const r of roads) r.pts = simplify(r.pts, 2.5);
const tiles = new Map();
const tile = k => { let t = tiles.get(k); if (!t) tiles.set(k, t = { roads: [], pois: [] }); return t; };
for (const r of roads) {
  const ks = new Set();
  for (let i = 0; i < r.pts.length; i++) {
    ks.add(tileKey(r.pts[i].lat, r.pts[i].lon));
    if (i) { // đoạn dài có thể đi xuyên ô mà không có đỉnh nào trong ô
      const a = r.pts[i - 1], b = r.pts[i], n = Math.ceil(Math.max(Math.abs(a.lat - b.lat), Math.abs(a.lon - b.lon)) / (TILE / 4));
      for (let s = 1; s < n; s++) ks.add(tileKey(a.lat + (b.lat - a.lat) * s / n, a.lon + (b.lon - a.lon) * s / n));
    }
  }
  for (const k of ks) tile(k).roads.push(r);
}
for (const p of kept) tile(tileKey(p.lat, p.lon)).pois.push(p);

const entries = [...tiles].sort((a, b) => a[0] < b[0] ? -1 : 1).map(([k, t]) => [`t/${k}.bin`, encodeTile(t)]);
const zip = makeZip(entries);
fs.mkdirSync(OUT, { recursive: true });
const sha = crypto.createHash('sha256').update(zip).digest('hex');
const manifest = {
  format: 1, version: osmBase.replace(/\D/g, '').slice(0, 12), osmTimestamp: osmBase, builtAt: new Date().toISOString(),
  size: zip.length, sha256: sha, tiles: entries.length, roads: roads.length, taggedRoads: report.roads.tagged,
  cameras: kept.filter(p => CAMS.has(p.kind)).length, signs: kept.filter(p => !CAMS.has(p.kind)).length,
  attribution: '© OpenStreetMap contributors (ODbL). Vị trí camera: danh sách do công an Hà Nội, TP.HCM, Hải Phòng công bố qua báo chí.',
};
fs.writeFileSync(path.join(OUT, 'vn-data.zip'), zip);
fs.writeFileSync(path.join(OUT, 'manifest.json'), JSON.stringify(manifest, null, 2));
fs.writeFileSync(path.join(OUT, 'report.json'), JSON.stringify({ manifest, ...report, located, unresolved }, null, 1));
console.log(JSON.stringify({ manifest, roads: report.roads, urban: report.urbanCheck.rows, relations: report.relations, access: report.accessPoints, cities: report.cities, pois: report.pois }, null, 1));
