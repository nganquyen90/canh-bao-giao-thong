// Đổi "Phố A - Phố B" trong danh sách công bố thành toạ độ, bằng cách tìm chỗ hai tuyến gặp nhau trên OSM.
// Điểm nào không định vị chắc chắn thì BỎ và ghi vào unresolved, không đoán.
import { dist, toSegment, Grid } from './geo.mjs';

const MAX_GAP = 45;       // hai tuyến phải tới gần nhau trong khoảng này (m) mới coi là giao nhau
const CLUSTER = 350;      // các điểm giao trong bán kính này coi là cùng một nút

const ALIAS = {
  'yecxanh': 'yersin', 'xã đàn mới': 'xã đàn', 'bát cổ': 'bát cổ', 'dốc vạn kiếp': 'vạn kiếp', 'đê nguyễn khoái': 'nguyễn khoái',
  'lương đình của': 'lương định của',
  'vđ3': 'vành đai 3', 'vđ2': 'vành đai 2', 'nguyễn bặc kéo dài': 'nguyễn bặc',
};
// Bí danh hai chiều với tên có thể có trên OSM.
const VARIANTS = {
  'láng': ['láng', 'đường láng'], 'la thành': ['la thành', 'đê la thành'], 'huế': ['huế', 'phố huế'],
  'vành đai 3': ['vành đai 3', 'vành đai iii', 'cao tốc vành đai 3', 'cao tốc vành đai 3 tp. hà nội'],
  'hòa mã': ['hòa mã', 'hoà mã'], 'trung hòa': ['trung hòa', 'trung hoà'],
  'bưởi': ['bưởi', 'đường bưởi'], 'đại lộ thăng long': ['đại lộ thăng long', 'thăng long'],
};

// Nút có tên riêng, không ghi theo cặp phố: đổi sang cặp phố tương ứng.
const NAMED = {
  'Ngã tư Sở': 'Nguyễn Trãi - Trường Chinh', 'Ngã tư Cầu Giấy': 'Cầu Giấy - Láng', 'Ô Chợ Dừa': 'Xã Đàn - Tôn Đức Thắng',
  'Ngã tư Bình Thái': 'Võ Nguyên Giáp - Đặng Văn Bi', 'Lò Đúc - Yecxanh': 'Lò Đúc - Yersin',
};

/** Chuẩn hoá tên: chữ thường, thống nhất kiểu bỏ dấu (hoà/hòa, thuỷ/thủy), bỏ chữ "đường/phố". */
export function norm(s) {
  let t = s.normalize('NFC').toLowerCase().replace(/[–—]/g, '-').replace(/\(.*?\)/g, ' ').replace(/\s+/g, ' ').trim();
  t = t.replace(/^quốc lộ\s*/, 'ql').replace(/^(?:tỉnh lộ|đường tỉnh)\s*/, 'tl').replace(/^(ql|tl|đt|dt)[\s.]*(\d)/, '$1$2');
  t = t.replace(/^đường (?=\D)/, '').replace(/^phố (?=\S)/, '');
  const swap = { 'oà': 'òa', 'oá': 'óa', 'oả': 'ỏa', 'oã': 'õa', 'oạ': 'ọa', 'uỳ': 'ùy', 'uý': 'úy', 'uỷ': 'ủy', 'uỹ': 'ũy', 'uỵ': 'ụy' };
  t = t.replace(/(oà|oá|oả|oã|oạ|uỳ|uý|uỷ|uỹ|uỵ)(?![a-zà-ỹ])/g, (m, _g, i) => (/uỳ|uý|uỷ|uỹ|uỵ/.test(m) && t[i - 1] === 'q') ? m : swap[m]);
  return ALIAS[t] ?? t;
}

/** Bỏ dấu, chỉ dùng cho nguồn không có dấu tiếng Việt. */
export const ascii = s => s.normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/đ/g, 'd');

export function buildIndex(ways, noAccent = false) {
  const ix = new Map();
  const put = (k, w) => { if (!k) return; const a = ix.get(k); if (a) { if (!a.includes(w)) a.push(w); } else ix.set(k, [w]); };
  for (const w of ways) {
    if (!w.geometry) continue;
    for (const f of ['name', 'alt_name', 'old_name', 'official_name', 'ref'])
      for (const v of (w.tags[f] || '').split(';')) if (v.trim()) put(noAccent ? ascii(norm(v)) : norm(v), w);
  }
  return ix;
}

function find(ix, raw) {
  const k = norm(raw);
  const n = /^đường (\d+[a-z]?)$/.exec(k)?.[1];
  const names = n ? ['đường ' + n, 'tl' + n, 'đt' + n, 'ql' + n, n] : VARIANTS[k] ?? [k];
  const out = [];
  for (const n of names) for (const w of ix.get(norm(n)) ?? ix.get(n) ?? []) if (!out.includes(w)) out.push(w);
  return out;
}

/** Mọi chỗ hai tập tuyến tới gần nhau dưới MAX_GAP, gộp thành cụm. */
function meet(A, B) {
  const g = new Grid(0.002), pts = [];
  for (const w of A) for (let i = 1; i < w.geometry.length; i++) {
    const a = w.geometry[i - 1], b = w.geometry[i];
    const n = Math.max(1, Math.ceil(dist(a.lat, a.lon, b.lat, b.lon) / 100));
    for (let s = 0; s <= n; s++) g.add(a.lat + (b.lat - a.lat) * s / n, a.lon + (b.lon - a.lon) * s / n, [a, b]);
  }
  // Lấy mẫu dày tuyến thứ hai: cầu vượt cắt ngang thường không có đỉnh chung hay đỉnh gần.
  const samples = function* (g) {
    for (let i = 0; i < g.length; i++) {
      yield g[i];
      if (i + 1 < g.length) {
        const n = Math.ceil(dist(g[i].lat, g[i].lon, g[i + 1].lat, g[i + 1].lon) / 15);
        for (let s = 1; s < n; s++) yield { lat: g[i].lat + (g[i + 1].lat - g[i].lat) * s / n, lon: g[i].lon + (g[i + 1].lon - g[i].lon) * s / n };
      }
    }
  };
  for (const w of B) for (const p of samples(w.geometry)) {
    let best = null;
    for (const [a, b] of g.near(p.lat, p.lon)) {
      const r = toSegment(p.lat, p.lon, a.lat, a.lon, b.lat, b.lon);
      if (r.d <= MAX_GAP && (!best || r.d < best.d)) best = r;
    }
    if (best) pts.push({ d: best.d, lat: (best.lat + p.lat) / 2, lon: (best.lon + p.lon) / 2 });
  }
  pts.sort((a, b) => a.d - b.d);
  const cl = [];
  for (const p of pts) {
    const c = cl.find(c => dist(c.lat, c.lon, p.lat, p.lon) < CLUSTER);
    if (!c) cl.push({ lat: p.lat, lon: p.lon, d: p.d, pts: [p] }); else c.pts.push(p);
  }
  for (const c of cl) { // tâm nút = trung bình các điểm gần nhau nhất
    const good = c.pts.filter(p => p.d <= c.d + 12);
    c.lat = good.reduce((s, p) => s + p.lat, 0) / good.length;
    c.lon = good.reduce((s, p) => s + p.lon, 0) / good.length;
    delete c.pts;
  }
  return cl;
}

export function geocodeAll(list, ix) {
  const ok = [], unresolved = [], pending = [];
  for (const [pos, { name, status }] of list.entries()) {
    const parts = (NAMED[name] ?? name).replace(/[–—]/g, '-').split(/\s*-\s+|\s+-\s*/).map(s => s.trim()).filter(Boolean);
    const sets = parts.map(p => ({ p, ways: find(ix, p) })).filter(x => x.ways.length);
    if (sets.length < 2) { unresolved.push({ name, status, why: `chỉ nhận ra ${sets.length}/${parts.length} tuyến` }); continue; }
    // Tên 3-4 tuyến có thể ghép theo cặp bất kỳ: lấy cặp gặp nhau sát nhất.
    let cands = [];
    for (let i = 0; i < sets.length; i++) for (let j = i + 1; j < sets.length; j++)
      cands.push(...meet(sets[i].ways, sets[j].ways));
    if (!cands.length) { unresolved.push({ name, status, why: 'hai tuyến không gặp nhau trên OSM' }); continue; }
    const merged = [];
    for (const c of cands.sort((a, b) => a.d - b.d)) {
      const m = merged.find(m => dist(m.lat, m.lon, c.lat, c.lon) < CLUSTER);
      if (m) m.n++; else merged.push({ ...c, n: 1 });
    }
    // Ưu tiên cụm được nhiều cặp xác nhận.
    merged.sort((a, b) => b.n - a.n || a.d - b.d);
    const top = merged.filter(m => m.n === merged[0].n && m.d <= merged[0].d + 10);
    if (top.length > 1) { pending.push({ name, status, pos, top }); continue; }
    const c = merged[0];
    ok.push({ pos, name, status, lat: +c.lat.toFixed(6), lon: +c.lon.toFixed(6), gap: Math.round(c.d) });
  }
  // Tên phố trùng (Quang Trung ở Hoàn Kiếm và Hà Đông...): danh sách công bố xếp theo khu vực,
  // nên chọn chỗ giao gần các mục liền kề nếu nó vượt trội rõ ràng.
  const anchors = [...ok];
  for (const p of pending) {
    const nb = anchors.filter(o => o.status === p.status).sort((a, b) => Math.abs(a.pos - p.pos) - Math.abs(b.pos - p.pos)).slice(0, 5);
    const med = c => { const d = nb.map(o => dist(o.lat, o.lon, c.lat, c.lon)).sort((a, b) => a - b); return d[d.length >> 1] ?? Infinity; };
    const s = p.top.map(c => ({ c, m: med(c) })).sort((a, b) => a.m - b.m);
    if (s[0].m < 4000 && s[1].m > 2.5 * s[0].m) ok.push({ pos: p.pos, name: p.name, status: p.status, lat: +s[0].c.lat.toFixed(6), lon: +s[0].c.lon.toFixed(6), gap: Math.round(s[0].c.d), byContext: true });
    else unresolved.push({ name: p.name, status: p.status, why: `có ${p.top.length} chỗ giao, không biết chỗ nào` });
  }
  return { ok: ok.sort((a, b) => a.pos - b.pos), unresolved };
}
