// Định dạng ô dữ liệu nhị phân (big-endian), khớp với core/.../TileCodec.kt. Đổi ở đây thì phải đổi cả hai nơi.
export const MAGIC = 0x56524131; // "VRA1"
export const TILE = 0.1;         // độ, khoảng 11 km
export const CLASS = { motorway: 0, trunk: 1, primary: 2, secondary: 3, tertiary: 4, unclassified: 5, residential: 6, living_street: 7 };
export const KIND = {
  speedCamera: 1, redLightCamera: 2, trafficCamera: 3, aiCamera: 4,
  noLeft: 10, noRight: 11, noUturn: 12, noStraight: 13, noEntry: 14, noCar: 15, noTruck: 16, maxWeight: 17, maxHeight: 18,
  noOvertaking: 19, noStopping: 20, onlyStraight: 21, onlyLeft: 22, onlyRight: 23,
  maxspeedSign: 30, urbanStart: 31, urbanEnd: 32,
};
// 1 OSM, 2 công an công bố, 3 cộng đồng, 4 báo chí. (5 = điểm người dùng tự lưu, chỉ có trong app.)
export const SRC = { osm: 1, police: 2, community: 3, press: 4 };

export const tileKey = (lat, lon) => `${Math.floor(lat * 10 + 1e-9)}_${Math.floor(lon * 10 + 1e-9)}`;
const E6 = v => Math.round(v * 1e6);

class W {
  constructor() { this.b = Buffer.alloc(1 << 16); this.o = 0; }
  need(n) { if (this.o + n > this.b.length) { const c = Buffer.alloc(Math.max(this.b.length * 2, this.o + n)); this.b.copy(c, 0, 0, this.o); this.b = c; } }
  u8(v) { this.need(1); this.b.writeUInt8(v, this.o); this.o += 1; }
  i16(v) { this.need(2); this.b.writeInt16BE(v, this.o); this.o += 2; }
  u16(v) { this.need(2); this.b.writeUInt16BE(v, this.o); this.o += 2; }
  i32(v) { this.need(4); this.b.writeInt32BE(v, this.o); this.o += 4; }
  i64(v) { this.need(8); this.b.writeBigInt64BE(BigInt(v), this.o); this.o += 8; }
  str(s) { const u = Buffer.from(s, 'utf8'); this.u16(u.length); this.need(u.length); u.copy(this.b, this.o); this.o += u.length; }
  done() { return Buffer.from(this.b.subarray(0, this.o)); }
}

export function encodeTile({ roads, pois }) {
  const w = new W();
  w.i32(MAGIC);
  w.i32(roads.length);
  for (const r of roads) {
    w.i64(r.id); w.u8(r.cls);
    w.u8((r.oneway ? 1 : 0) | (r.multi ? 2 : 0) | (r.urban ? 4 : 0) | (r.link ? 8 : 0) | (r.tunnel ? 16 : 0));
    w.u8(r.f); w.u8(r.b); w.u8(r.truck); w.u8(r.min); w.u8(r.lanes);
    w.str(r.name); w.str(r.ref);
    w.u16(r.pts.length);
    let pa = 0, po = 0;
    for (const p of r.pts) { const a = E6(p.lat), o = E6(p.lon); w.i32(a - pa); w.i32(o - po); pa = a; po = o; }
  }
  w.i32(pois.length);
  for (const p of pois) {
    w.u8(p.kind); w.u8(p.src); w.u8(p.flags); w.i16(p.value); w.i16(p.dir);
    w.i32(E6(p.lat)); w.i32(E6(p.lon)); w.str(p.label);
  }
  return w.done();
}

/** Giải mã, dùng cho kiểm thử. */
export function decodeTile(b) {
  let o = 0;
  const u8 = () => b.readUInt8(o++), i16 = () => { const v = b.readInt16BE(o); o += 2; return v; }, u16 = () => { const v = b.readUInt16BE(o); o += 2; return v; };
  const i32 = () => { const v = b.readInt32BE(o); o += 4; return v; }, i64 = () => { const v = Number(b.readBigInt64BE(o)); o += 8; return v; };
  const str = () => { const n = u16(), s = b.toString('utf8', o, o + n); o += n; return s; };
  if (i32() !== MAGIC) throw new Error('sai định dạng');
  const roads = [];
  for (let n = i32(); n > 0; n--) {
    const r = { id: i64(), cls: u8() }, fl = u8();
    Object.assign(r, { oneway: !!(fl & 1), multi: !!(fl & 2), urban: !!(fl & 4), link: !!(fl & 8), tunnel: !!(fl & 16), f: u8(), b: u8(), truck: u8(), min: u8(), lanes: u8(), name: str(), ref: str(), pts: [] });
    let a = 0, c = 0;
    for (let k = u16(); k > 0; k--) { a += i32(); c += i32(); r.pts.push({ lat: a / 1e6, lon: c / 1e6 }); }
    roads.push(r);
  }
  const pois = [];
  for (let n = i32(); n > 0; n--) pois.push({ kind: u8(), src: u8(), flags: u8(), value: i16(), dir: i16(), lat: i32() / 1e6, lon: i32() / 1e6, label: str() });
  if (o !== b.length) throw new Error('thừa byte');
  return { roads, pois };
}

// ---------- Ô đường nhỏ (vn-roads.zip), khớp với TileCodec.decodeSmall ----------
// Chỉ có hình: mỗi ô chia SMALL_CELLS x SMALL_CELLS vùng, toạ độ tính từ góc tây nam của ô, ghi chênh lệch bằng varint.
export const SMALL_MAGIC = 0x56525331; // "VRS1"
export const SMALL_UNIT = 1e-5;        // độ, khoảng 1,1 m
export const SMALL_CELLS = 5;

/** cells: mảng các vùng, mỗi vùng là danh sách đường [lat, lon, lat, lon, ...] hoặc null. */
export function encodeSmall(cells) {
  const o = [];
  const u = n => { while (n > 127) { o.push(n & 127 | 128); n >>>= 7; } o.push(n); };
  const z = n => u(n < 0 ? -n * 2 - 1 : n * 2);
  const full = cells.filter(c => c?.length);
  u(full.length);
  for (const roads of full) {
    u(roads.length);
    let a = 0, b = 0;
    for (const r of roads) {
      u(r.length / 2);
      for (let i = 0; i < r.length; i += 2) { z(r[i] - a); z(r[i + 1] - b); a = r[i]; b = r[i + 1]; }
    }
  }
  const h = Buffer.alloc(4); h.writeInt32BE(SMALL_MAGIC);
  return Buffer.concat([h, Buffer.from(o)]);
}

export function decodeSmall(b) {
  if (b.readInt32BE(0) !== SMALL_MAGIC) throw new Error('sai định dạng');
  let p = 4;
  const u = () => { let r = 0, s = 0, c; do { c = b[p++]; r |= (c & 127) << s; s += 7; } while (c & 128); return r; };
  const z = () => { const n = u(); return n & 1 ? -((n + 1) >> 1) : n >> 1; };
  const cells = [];
  for (let k = u(); k > 0; k--) {
    const roads = []; let x = 0, y = 0;
    for (let n = u(); n > 0; n--) { const r = []; for (let m = u(); m > 0; m--) { x += z(); y += z(); r.push(x, y); } roads.push(r); }
    cells.push(roads);
  }
  if (p !== b.length) throw new Error('thừa byte');
  return cells;
}
