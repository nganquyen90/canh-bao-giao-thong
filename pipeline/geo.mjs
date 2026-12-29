// Hình học phẳng cục bộ: đủ chính xác ở khoảng cách vài km trong lãnh thổ Việt Nam.
export const M_LAT = 111_320;
export const mLon = lat => M_LAT * Math.cos(lat * Math.PI / 180);

export function dist(aLat, aLon, bLat, bLon) {
  const x = (bLon - aLon) * mLon((aLat + bLat) / 2), y = (bLat - aLat) * M_LAT;
  return Math.hypot(x, y);
}
export function bearing(aLat, aLon, bLat, bLon) {
  const x = (bLon - aLon) * mLon((aLat + bLat) / 2), y = (bLat - aLat) * M_LAT;
  return (Math.atan2(x, y) * 180 / Math.PI + 360) % 360;
}
export const angDiff = (a, b) => Math.abs(((a - b + 540) % 360) - 180);

/** Khoảng cách từ điểm tới đoạn thẳng AB và điểm gần nhất. */
export function toSegment(pLat, pLon, aLat, aLon, bLat, bLon) {
  const k = mLon(pLat);
  const ax = (aLon - pLon) * k, ay = (aLat - pLat) * M_LAT;
  const bx = (bLon - pLon) * k, by = (bLat - pLat) * M_LAT;
  const dx = bx - ax, dy = by - ay, L = dx * dx + dy * dy;
  const t = L ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / L)) : 0;
  const x = ax + t * dx, y = ay + t * dy;
  return { d: Math.hypot(x, y), t, lat: aLat + t * (bLat - aLat), lon: aLon + t * (bLon - aLon) };
}

/** Rút gọn Douglas-Peucker: sai lệch tối đa tol mét. */
export function simplify(p, tol) {
  const keep = new Uint8Array(p.length); keep[0] = keep[p.length - 1] = 1;
  const st = [[0, p.length - 1]];
  while (st.length) {
    const [a, b] = st.pop(); let m = tol, k = -1;
    for (let i = a + 1; i < b; i++) { const d = toSegment(p[i].lat, p[i].lon, p[a].lat, p[a].lon, p[b].lat, p[b].lon).d; if (d > m) { m = d; k = i; } }
    if (k > 0) { keep[k] = 1; st.push([a, k], [k, b]); }
  }
  return p.filter((_, i) => keep[i]);
}

/** Chỉ mục lưới theo ô độ để tra hàng xóm nhanh. */
export class Grid {
  constructor(cell) { this.c = cell; this.m = new Map(); }
  key(lat, lon) { return Math.floor(lat / this.c) * 100_000 + Math.floor(lon / this.c); }
  add(lat, lon, v) { const k = this.key(lat, lon); const a = this.m.get(k); if (a) a.push(v); else this.m.set(k, [v]); }
  *near(lat, lon, r = 1) {
    const i = Math.floor(lat / this.c), j = Math.floor(lon / this.c);
    for (let a = i - r; a <= i + r; a++) for (let b = j - r; b <= j + r; b++) {
      const v = this.m.get(a * 100_000 + b); if (v) yield* v;
    }
  }
}

/** Đọc maxspeed của OSM. Trả 0 nếu không phải số km/h rõ ràng. */
export function parseSpeed(v) {
  if (!v) return 0;
  const m = /^\s*(\d{1,3})(?:\s*(?:km\/h|kmh|kph))?\s*$/i.exec(String(v).split(';')[0]);
  const n = m ? +m[1] : 0;
  return n >= 5 && n <= 120 ? n : 0;
}
