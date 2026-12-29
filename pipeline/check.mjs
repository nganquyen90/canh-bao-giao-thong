// Chặn dữ liệu hỏng trước khi phát hành. Chạy: node pipeline/check.mjs
// Overpass có thể trả thiếu dữ liệu mà không báo lỗi, nên phải so với mức tối thiểu và các điểm đã biết.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { decodeTile, tileKey } from './format.mjs';
import { dist, parseSpeed, simplify } from './geo.mjs';
import { norm, ascii } from './geocode.mjs';

const D = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'dist');
const zip = fs.readFileSync(path.join(D, 'vn-data.zip'));
const m = JSON.parse(fs.readFileSync(path.join(D, 'manifest.json')));
const rep = JSON.parse(fs.readFileSync(path.join(D, 'report.json')));
let bad = 0;
const ok = (name, cond, info = '') => { console.log(cond ? 'ĐẠT ' : 'HỎNG', name, info); if (!cond) bad++; };

ok('mã băm khớp', crypto.createHash('sha256').update(zip).digest('hex') === m.sha256);
ok('số đoạn đường', m.roads > 150_000, m.roads);
ok('đoạn có tốc độ', m.taggedRoads > 35_000, m.taggedRoads);
ok('camera', m.cameras > 330, m.cameras);
ok('biển', m.signs > 7_000, m.signs);
ok('dữ liệu OSM không quá 7 ngày', Date.now() - Date.parse(m.osmTimestamp) < 7 * 864e5, m.osmTimestamp);

// Đọc lại toàn bộ gói vừa ghi.
const tiles = new Map();
let e = zip.length - 22, n = zip.readUInt16LE(e + 10), o = zip.readUInt32LE(e + 16);
while (n--) {
  const nl = zip.readUInt16LE(o + 28), name = zip.toString('utf8', o + 46, o + 46 + nl), size = zip.readUInt32LE(o + 20), at = zip.readUInt32LE(o + 42);
  const s = at + 30 + zip.readUInt16LE(at + 26), raw = zlib.inflateRawSync(zip.subarray(s, s + size));
  if (zlib.crc32(raw) !== zip.readUInt32LE(o + 16)) throw new Error('CRC sai: ' + name);
  tiles.set(name.slice(2, -4), decodeTile(raw));
  o += 46 + nl;
}
ok('giải mã mọi ô', tiles.size === m.tiles, tiles.size);
const all = [...tiles.values()];
ok('tốc độ hợp lệ', all.every(t => t.roads.every(r => r.f <= 120 && r.b <= 120)));

// Toạ độ đã biết để bắt lỗi định vị camera (đối chiếu độc lập với danh sách tên phố).
const KNOWN = [
  ['Ngã tư Sở', 21.0034, 105.8205, 250], ['Ô Chợ Dừa', 21.0190, 105.8290, 350], ['Ngã tư Cầu Giấy', 21.0290, 105.8030, 350],
  ['Tràng Tiền - Hàng Bài', 21.0252, 105.8535, 200], ['Phạm Hùng - Trần Duy Hưng', 21.0060, 105.7930, 500], ['Điện Biên Phủ - Hai Bà Trưng', 10.7885, 106.6925, 400],
];
const cams = all.flatMap(t => t.pois).filter(p => p.kind < 10);
for (const [name, lat, lon, tol] of KNOWN) {
  const p = cams.find(p => p.label === name), d = p ? Math.round(dist(p.lat, p.lon, lat, lon)) : -1;
  ok('vị trí ' + name, p && d <= tol, `lệch ${d} m`);
}
const loc = Object.values(rep.located).flat().length, tot = loc + Object.values(rep.unresolved).flat().length;
ok('định vị danh sách công bố', loc / tot > 0.6, `${loc}/${tot}`);

// Hàm nhỏ.
ok('chuẩn hoá tên', norm('Phố Hoà Mã') === norm('Hòa Mã') && norm('QL.5') === 'ql5' && norm('Quốc lộ 32') === 'ql32' && norm('Lĩnh Quý') === 'lĩnh quý', norm('Phố Hoà Mã'));
ok('bỏ dấu', ascii('đường điện biên') === 'duong dien bien');
ok('đọc tốc độ', parseSpeed('60') === 60 && parseSpeed('50 km/h') === 50 && parseSpeed('VN:urban') === 0 && parseSpeed('250') === 0);
ok('khoá ô', tileKey(21.0205, 105.8205) === '210_1058' && tileKey(10.3, 106.1) === '103_1061');
ok('rút gọn giữ đầu cuối', simplify([{ lat: 21, lon: 105 }, { lat: 21.001, lon: 105 }, { lat: 21.002, lon: 105 }], 2).length === 2);
if (bad) { console.error(bad, 'mục hỏng, không phát hành'); process.exit(1); }
