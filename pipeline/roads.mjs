// Gói đường nhỏ cả nước, CHỈ ĐỂ VẼ bản đồ: không tên, không tốc độ, không dùng để cảnh báo.
// Chạy: node pipeline/roads.mjs            tải bản trích OSM, dựng rồi kiểm tra dist/vn-roads.zip và dist/roads.json
//       node pipeline/roads.mjs due <file> in due=true/false: gói đang phát hành đã tới lúc dựng lại chưa
// Nguồn là bản trích Việt Nam của Geofabrik (một file dựng sẵn), vì hỏi Overpass 1,7 triệu đường thì quá nặng cho máy chủ chung.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { makeZip } from './zip.mjs';
import { encodeSmall, decodeSmall, SMALL_UNIT, SMALL_CELLS } from './format.mjs';

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const CACHE = path.join(ROOT, '.cache'), OUT = path.join(ROOT, '..', 'dist');
const PBF = path.join(CACHE, 'vietnam-latest.osm.pbf');
const URL_PBF = 'https://download.geofabrik.de/asia/vietnam-latest.osm.pbf';
const FORMAT = 1, MAX_AGE_DAYS = 27;
const CLASSES = ['residential', 'living_street', 'unclassified'];
const TOL = 2.5; // mét, bằng đường lớn; chỗ nối lệch chừng này thì nét vẽ che được

// ---------- Tới kỳ chưa ----------
if (process.argv[2] === 'due') {
  let due = true;
  try {
    const m = JSON.parse(fs.readFileSync(process.argv[3]));
    due = m.format !== FORMAT || !(Date.now() - Date.parse(m.builtAt) < MAX_AGE_DAYS * 864e5);
  } catch { /* chưa phát hành lần nào */ }
  console.log(`due=${due}`);
  process.exit(0);
}

// ---------- Tải ----------
async function download() {
  if (fs.existsSync(PBF)) { console.log('Đã có', path.basename(PBF)); return; }
  fs.mkdirSync(CACHE, { recursive: true });
  const get = async (u, ms) => {
    const r = await fetch(u, { headers: { 'User-Agent': 'vn-road-alert-data/1.0' }, signal: AbortSignal.timeout(ms) });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return r;
  };
  for (let attempt = 1; ; attempt++) {
    try {
      const want = (await (await get(URL_PBF + '.md5', 30_000)).text()).trim().split(/\s+/)[0];
      const r = await get(URL_PBF, 900_000), md5 = crypto.createHash('md5'), fd = fs.openSync(PBF + '.tmp', 'w');
      let n = 0;
      try { for await (const b of r.body) { md5.update(b); fs.writeSync(fd, b); n += b.length; } } finally { fs.closeSync(fd); }
      if (md5.digest('hex') !== want) throw new Error('mã kiểm tra không khớp');
      fs.renameSync(PBF + '.tmp', PBF);
      console.log('Đã tải', (n / 1e6).toFixed(0), 'MB');
      return;
    } catch (e) {
      console.log('Tải lỗi lần', attempt, e.message);
      fs.rmSync(PBF + '.tmp', { force: true });
      if (attempt >= 4) throw e;
      await new Promise(r => setTimeout(r, 20_000 * attempt));
    }
  }
}

// ---------- Đọc PBF (protobuf) ----------
// Con trỏ dùng chung cho nhanh: B là khối đang đọc, P là vị trí.
let B, P;
function uv() { let r = 0, m = 1, b; do { b = B[P++]; r += (b & 127) * m; m *= 128; } while (b & 128); return r; }
function sv() { const n = uv(); return n % 2 ? -(n + 1) / 2 : n / 2; }
function skip(w) { if (w === 0) uv(); else if (w === 2) { const n = uv(); P += n; } else if (w === 1) P += 8; else if (w === 5) P += 4; else throw new Error('PBF: kiểu lạ ' + w); }
/** Duyệt các trường từ P tới end; f trả true nếu đã tự đọc xong trường đó. */
function fields(end, f) { while (P < end) { const t = uv(); if (!f(t >>> 3, t & 7)) skip(t & 7); } }

/** Lần lượt trả { type, data } của từng khối, mỗi lúc chỉ một khối nằm trong bộ nhớ. */
function* blobs(only) {
  const fd = fs.openSync(PBF, 'r'), size = fs.fstatSync(fd).size, h4 = Buffer.alloc(4);
  try {
    for (let at = 0, no = 0; at < size; no++) {
      fs.readSync(fd, h4, 0, 4, at);
      const hl = h4.readUInt32BE(0), h = Buffer.alloc(hl); fs.readSync(fd, h, 0, hl, at + 4);
      let type = '', len = 0;
      B = h; P = 0; fields(hl, (k, w) => { if (k === 1 && w === 2) { const n = uv(); type = h.toString('latin1', P, P + n); P += n; return true; } if (k === 3 && w === 0) { len = uv(); return true; } });
      if (!only || only.has(no)) {
        const raw = Buffer.alloc(len); fs.readSync(fd, raw, 0, len, at + 4 + hl);
        let data = null;
        B = raw; P = 0; fields(len, (k, w) => { if ((k === 1 || k === 3) && w === 2) { const n = uv(), s = raw.subarray(P, P + n); P += n; data = k === 1 ? s : zlib.inflateSync(s); return true; } });
        if (!data) throw new Error('PBF: kiểu nén chưa hỗ trợ');
        yield { no, type, data };
      }
      at += 4 + hl + len;
    }
  } finally { fs.closeSync(fd); }
}

/** Tách khối: vị trí bảng chữ và các nhóm, cùng hệ số toạ độ. */
function block(data) {
  const o = { strings: null, groups: [], gran: 100, lat0: 0, lon0: 0 };
  B = data; P = 0;
  fields(data.length, (k, w) => {
    if (w === 2 && (k === 1 || k === 2)) { const n = uv(); if (k === 1) o.strings = [P, P + n]; else o.groups.push([P, P + n]); P += n; return true; }
    if (k === 17) { o.gran = uv(); return true; }
    if (k === 19) { o.lat0 = uv(); return true; }
    if (k === 20) { o.lon0 = uv(); return true; }
  });
  return o;
}

class Grow { // mảng số tự nới
  constructor(T, n) { this.T = T; this.a = new T(n); this.n = 0; }
  push(v) { if (this.n === this.a.length) { const b = new this.T(Math.ceil(this.n * 1.5)); b.set(this.a); this.a = b; } this.a[this.n++] = v; }
  done() { return this.a.subarray(0, this.n); }
}

/** Đọc các đường cần lấy: refs nối liền nhau, ends[i] là chỗ hết của đường i. */
function readWays() {
  const refs = new Grow(Float64Array, 12_000_000), ends = new Grow(Uint32Array, 1_800_000), nodeBlobs = new Set(), count = {};
  let stamp = 0;
  for (const { no, type, data } of blobs()) {
    if (type === 'OSMHeader') { B = data; P = 0; fields(data.length, (k, w) => { if (k === 32 && w === 0) { stamp = uv(); return true; } }); continue; }
    if (type !== 'OSMData') continue;
    const b = block(data);
    let ids = null; // số thứ tự các chữ cần tìm trong bảng chữ của khối
    for (const [s, e] of b.groups) {
      P = s;
      fields(e, (k, w) => {
        if (k === 1 || k === 2) { nodeBlobs.add(no); return false; }
        if (k !== 3 || w !== 2) return false;
        if (!ids) {
          const back = P; ids = { cls: new Map(), highway: -1, access: -1, area: -1, no: -1, yes: -1 };
          let i = 0; P = b.strings[0];
          fields(b.strings[1], () => {
            const n = uv();
            if (n >= 2 && n <= 13) { const t = data.toString('latin1', P, P + n); if (CLASSES.includes(t)) ids.cls.set(i, t); else if (t === 'highway' || t === 'access' || t === 'area' || t === 'no' || t === 'yes') ids[t] = i; }
            P += n; i++; return true;
          });
          P = back;
        }
        const n = uv(), end = P + n;
        let keys = 0, vals = 0, kEnd = 0, rs = 0, re = 0;
        fields(end, (q, u) => { if (u !== 2) return false; const l = uv(); if (q === 2) { keys = P; kEnd = P + l; } else if (q === 3) vals = P; else if (q === 8) { rs = P; re = P + l; } P += l; return true; });
        let cls = null, bad = false;
        for (let kp = keys, vp = vals; kp < kEnd;) {
          P = kp; const key = uv(); kp = P; P = vp; const v = uv(); vp = P;
          if (key === ids.highway) cls = ids.cls.get(v) ?? null;
          else if (key === ids.access && v === ids.no || key === ids.area && v === ids.yes) bad = true;
        }
        if (cls && !bad && re > rs) {
          let id = 0, m = 0; P = rs;
          while (P < re) { id += sv(); refs.push(id); m++; }
          if (m < 2) refs.n -= m; else { ends.push(refs.n); count[cls] = (count[cls] || 0) + 1; }
        }
        P = end; return true;
      });
    }
  }
  return { refs: refs.done(), ends: ends.done(), nodeBlobs, count, stamp };
}

/** Toạ độ (1e-7 độ) của các điểm trong `need`, vốn đã xếp tăng dần như trong file. */
function readNodes(need, nodeBlobs) {
  const lat = new Int32Array(need.length), lon = new Int32Array(need.length);
  let p = 0, last = -1, found = 0;
  const take = (id, a, o) => {
    if (id < last) throw new Error('PBF: điểm không xếp theo thứ tự');
    last = id;
    while (p < need.length && need[p] < id) p++;
    if (need[p] === id) { lat[p] = a; lon[p] = o; found++; }
  };
  for (const { data } of blobs(nodeBlobs)) {
    const b = block(data), g = b.gran / 100, la0 = b.lat0 / 100, lo0 = b.lon0 / 100;
    for (const [s, e] of b.groups) {
      P = s;
      fields(e, (k, w) => {
        if (w !== 2 || (k !== 1 && k !== 2)) return false;
        const n = uv(), end = P + n;
        if (k === 1) { let id = 0, a = 0, o = 0; fields(end, q => { if (q === 1) id = sv(); else if (q === 8) a = sv(); else if (q === 9) o = sv(); else return false; return true; }); take(id, Math.round(la0 + a * g), Math.round(lo0 + o * g)); P = end; return true; }
        let ip = 0, ie = 0, ap = 0, op = 0;
        fields(end, (q, u) => { if (u !== 2) return false; const l = uv(); if (q === 1) { ip = P; ie = P + l; } else if (q === 8) ap = P; else if (q === 9) op = P; P += l; return true; });
        let id = 0, a = 0, o = 0;
        while (ip < ie) { P = ip; id += sv(); ip = P; P = ap; a += sv(); ap = P; P = op; o += sv(); op = P; take(id, Math.round(la0 + a * g), Math.round(lo0 + o * g)); }
        P = end; return true;
      });
    }
  }
  return { lat, lon, found };
}

// ---------- Cắt theo ô ----------
const N = Math.round(0.1 / SMALL_UNIT); // số đơn vị mỗi cạnh ô
/** Cắt đường tại mép ô, để mỗi mảnh nằm trọn trong một ô. pts là [lat, lon, ...] theo SMALL_UNIT. */
export function cut(pts, emit) {
  let cur = null, ti = 0, tj = 0;
  const flush = () => { if (cur && cur.length > 2) emit(ti, tj, cur); cur = null; };
  for (let i = 2; i < pts.length; i += 2) {
    const a = pts[i - 2], b = pts[i - 1], c = pts[i], d = pts[i + 1];
    if (a === c && b === d) continue;
    const ts = [0, 1];
    for (const [u, v] of [[a, c], [b, d]]) for (let m = Math.floor(Math.min(u, v) / N) * N + N; m < Math.max(u, v); m += N) ts.push((m - u) / (v - u));
    ts.sort((x, y) => x - y);
    for (let s = 1; s < ts.length; s++) {
      const t0 = ts[s - 1], t1 = ts[s]; if (t1 - t0 < 1e-12) continue;
      const mid = (t0 + t1) / 2, i2 = Math.floor((a + (c - a) * mid) / N), j2 = Math.floor((b + (d - b) * mid) / N);
      const x0 = Math.round(a + (c - a) * t0), y0 = Math.round(b + (d - b) * t0), x1 = Math.round(a + (c - a) * t1), y1 = Math.round(b + (d - b) * t1);
      if (!cur || i2 !== ti || j2 !== tj) { flush(); ti = i2; tj = j2; cur = [x0, y0]; }
      if (x1 !== cur[cur.length - 2] || y1 !== cur[cur.length - 1]) cur.push(x1, y1);
    }
  }
  flush();
}

/** Xếp các đường nối đuôi nhau, đảo chiều khi cần: chênh lệch nhỏ đi nên gói nhẹ hơn. Chiều đường không ảnh hưởng hình vẽ. */
function chain(roads) {
  const left = roads.slice(), out = []; let y = 0, x = 0;
  while (left.length) {
    let at = 0, best = Infinity, back = false;
    for (let i = 0; i < left.length && best > 0; i++) {
      const r = left[i], n = r.length, a = Math.abs(r[0] - y) + Math.abs(r[1] - x), b = Math.abs(r[n - 2] - y) + Math.abs(r[n - 1] - x);
      if (a < best) { best = a; at = i; back = false; }
      if (b < best) { best = b; at = i; back = true; }
    }
    let r = left[at]; left[at] = left[left.length - 1]; left.pop();
    if (back) { const q = []; for (let i = r.length - 2; i >= 0; i -= 2) q.push(r[i], r[i + 1]); r = q; }
    out.push(r); y = r[r.length - 2]; x = r[r.length - 1];
  }
  return out;
}

function build() {
  const t0 = Date.now(), sec = () => ((Date.now() - t0) / 1000).toFixed(0) + 's';
  const w = readWays();
  console.log(sec(), 'đường', w.ends.length, w.count, 'đỉnh', w.refs.length);
  const need = Float64Array.from(w.refs).sort(); // gồm cả lặp
  let u = 0;
  for (let i = 0; i < need.length; i++) if (!i || need[i] !== need[u - 1]) need[u++] = need[i];
  const ids = need.subarray(0, u);
  const c = readNodes(ids, w.nodeBlobs);
  console.log(sec(), 'điểm', ids.length, 'tìm thấy', c.found);
  const at = id => { let a = 0, b = ids.length - 1; while (a < b) { const m = (a + b) >> 1; if (ids[m] < id) a = m + 1; else b = m; } return a; };

  const tiles = new Map(); let pieces = 0, points = 0;
  const emit = (i, j, q) => {
    const k = `${i}_${j}`; let t = tiles.get(k); if (!t) tiles.set(k, t = Array.from({ length: SMALL_CELLS * SMALL_CELLS }, () => null));
    const rel = new Array(q.length); for (let s = 0; s < q.length; s += 2) { rel[s] = q[s] - i * N; rel[s + 1] = q[s + 1] - j * N; }
    const cell = v => Math.min(SMALL_CELLS - 1, Math.floor(v * SMALL_CELLS / N)), z = cell(rel[0]) * SMALL_CELLS + cell(rel[1]);
    (t[z] ??= []).push(Uint16Array.from(rel)); pieces++; points += q.length / 2;
  };
  let s = 0; const st = [];
  for (const e of w.ends) {
    const n = e - s, ix = new Int32Array(n), keep = new Uint8Array(n); let m = 0;
    for (let i = s; i < e; i++) { const k = at(w.refs[i]); if (c.lat[k]) ix[m++] = k; } // bản trích có thể thiếu điểm ở biên giới
    s = e;
    if (m < 2) continue;
    // Rút gọn Douglas-Peucker, tính bằng số nguyên cho nhanh vì có hơn 20 triệu đỉnh.
    keep[0] = keep[m - 1] = 1; if (m > 2) st.push(0, m - 1);
    const kx = Math.cos(c.lat[ix[0]] * 1e-7 * Math.PI / 180), tol = TOL / 0.0111320;
    while (st.length) {
      const b = st.pop(), a = st.pop(), ax = c.lon[ix[a]], ay = c.lat[ix[a]], dx = (c.lon[ix[b]] - ax) * kx, dy = c.lat[ix[b]] - ay, L = dx * dx + dy * dy;
      let far = tol, f = -1;
      for (let i = a + 1; i < b; i++) { const x = (c.lon[ix[i]] - ax) * kx, y = c.lat[ix[i]] - ay, t = L ? Math.max(0, Math.min(1, (x * dx + y * dy) / L)) : 0, d = Math.hypot(x - t * dx, y - t * dy); if (d > far) { far = d; f = i; } }
      if (f > 0) { keep[f] = 1; if (f - a > 1) st.push(a, f); if (b - f > 1) st.push(f, b); }
    }
    const pts = []; for (let i = 0; i < m; i++) if (keep[i]) pts.push(Math.round(c.lat[ix[i]] * 1e-7 / SMALL_UNIT), Math.round(c.lon[ix[i]] * 1e-7 / SMALL_UNIT));
    cut(pts, emit);
  }
  console.log(sec(), 'mảnh', pieces, 'đỉnh còn', points, 'ô', tiles.size);
  const zip = makeZip([...tiles].sort((a, b) => a[0] < b[0] ? -1 : 1).map(([k, t]) => [`t/${k}.bin`, encodeSmall(t.map(c => c && chain(c)))]));
  const stamp = new Date((w.stamp || 0) * 1000).toISOString();
  const manifest = {
    format: FORMAT, version: stamp.replace(/\D/g, '').slice(0, 12), osmTimestamp: stamp, builtAt: new Date().toISOString(),
    size: zip.length, sha256: crypto.createHash('sha256').update(zip).digest('hex'), tiles: tiles.size, ways: w.ends.length, pieces,
    attribution: '© OpenStreetMap contributors (ODbL), bản trích của Geofabrik.',
  };
  fs.mkdirSync(OUT, { recursive: true });
  fs.writeFileSync(path.join(OUT, 'vn-roads.zip'), zip);
  fs.writeFileSync(path.join(OUT, 'roads.json'), JSON.stringify(manifest, null, 2));
  console.log(sec(), JSON.stringify(manifest), 'bộ nhớ', Math.round(process.memoryUsage().rss / 1e6), 'MB');
}

// ---------- Kiểm tra ----------
function check() {
  let bad = 0; const ok = (n, v, i = '') => { console.log(v ? 'ĐẠT ' : 'HỎNG', n, i); if (!v) bad++; };
  const zip = fs.readFileSync(path.join(OUT, 'vn-roads.zip')), m = JSON.parse(fs.readFileSync(path.join(OUT, 'roads.json')));
  ok('mã băm khớp', crypto.createHash('sha256').update(zip).digest('hex') === m.sha256);
  ok('số đường', m.ways > 1_400_000, m.ways);
  ok('dung lượng', m.size > 8e6 && m.size < 30e6, (m.size / 1e6).toFixed(1) + ' MB');
  ok('dữ liệu OSM không quá 14 ngày', Date.now() - Date.parse(m.osmTimestamp) < 14 * 864e5, m.osmTimestamp);
  const tiles = new Map(); let pieces = 0, inside = true;
  let o = zip.readUInt32LE(zip.length - 6), n = zip.readUInt16LE(zip.length - 12);
  while (n--) {
    const nl = zip.readUInt16LE(o + 28), name = zip.toString('utf8', o + 46, o + 46 + nl), size = zip.readUInt32LE(o + 20), a = zip.readUInt32LE(o + 42), s = a + 30 + zip.readUInt16LE(a + 26);
    const raw = zlib.inflateRawSync(zip.subarray(s, s + size));
    if (zlib.crc32(raw) !== zip.readUInt32LE(o + 16)) throw new Error('CRC sai: ' + name);
    const roads = decodeSmall(raw).flat(); pieces += roads.length;
    for (const r of roads) { if (r.length < 4) inside = false; for (const v of r) if (v < 0 || v > N) inside = false; }
    tiles.set(name.slice(2, -4), raw); o += 46 + nl;
  }
  ok('giải mã mọi ô', tiles.size === m.tiles && pieces === m.pieces, `${tiles.size} ô, ${pieces} mảnh`);
  ok('toạ độ nằm trong ô', inside);
  // Những chỗ chắc chắn có đường nhỏ; hai điểm đầu là chỗ trống từng thấy khi kéo bản đồ.
  for (const [name, lat, lon, least] of [['Phú Xuyên', 20.7555, 105.8477, 5], ['Hà Nam', 20.65, 105.90, 20], ['Hà Nội', 21.03, 105.85, 60], ['Đà Nẵng', 16.06, 108.21, 60], ['Buôn Ma Thuột', 12.68, 108.04, 60], ['TP.HCM', 10.78, 106.68, 60], ['Cần Thơ', 10.03, 105.77, 40]]) {
    const i = Math.floor(lat * 10), j = Math.floor(lon * 10), raw = tiles.get(`${i}_${j}`), y = lat / SMALL_UNIT - i * N, x = lon / SMALL_UNIT - j * N;
    const c = raw ? decodeSmall(raw).flat().filter(r => { for (let s = 0; s < r.length; s += 2) if (Math.hypot(r[s] - y, r[s + 1] - x) * 1.11 < 1000) return true; return false; }).length : 0;
    ok('đường nhỏ quanh ' + name, c >= least, `${c} trong 1 km`);
  }
  const got = []; cut([N - 100, 50, N + 100, 50, N + 100, 90], (i, j, q) => got.push([i, j, ...q]));
  ok('cắt đúng mép ô', JSON.stringify(got) === JSON.stringify([[0, 0, N - 100, 50, N, 50], [1, 0, N, 50, N + 100, 50, N + 100, 90]]), JSON.stringify(got));
  if (bad) { console.error(bad, 'mục hỏng, không phát hành'); process.exit(1); }
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) { await download(); build(); check(); }
