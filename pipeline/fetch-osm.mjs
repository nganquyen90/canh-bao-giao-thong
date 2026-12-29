// Tải dữ liệu OpenStreetMap của Việt Nam qua Overpass, lưu vào pipeline/.cache.
// Chạy: node pipeline/fetch-osm.mjs [--force]
// Không cần thư viện ngoài. Mỗi truy vấn thử lần lượt các máy chủ và có giới hạn thời gian.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const DIR = path.join(path.dirname(fileURLToPath(import.meta.url)), '.cache');
const FORCE = process.argv.includes('--force');
const HOSTS = [
  'https://overpass-api.de/api/interpreter',
  'https://overpass.private.coffee/api/interpreter',
  'https://maps.mail.ru/osm/tools/overpass/api/interpreter',
];
const UA = 'vn-road-alert-data/1.0';
const AREA = 'area["ISO3166-1"="VN"][admin_level=2]->.a;';
const MAIN = '^(motorway|trunk|primary|secondary|tertiary)(_link)?$';

// Danh sách camera theo tên nút giao cần thêm tên mọi đường trong thành phố đó để định vị.
const SOURCES = path.join(DIR, '..', 'sources');
const cities = fs.readdirSync(SOURCES).filter(f => f.endsWith('.json')).map(f => JSON.parse(fs.readFileSync(path.join(SOURCES, f)))).filter(c => c.city && c.bbox);

// Chia theo vĩ độ để mỗi truy vấn đủ nhỏ.
const BANDS = [[8, 10.6], [10.6, 11.6], [11.6, 14], [14, 17], [17, 19.5], [19.5, 20.7], [20.7, 21.3], [21.3, 23.5]];
const box = ([s, n]) => `(${s},102,${n},110)`;

const JOBS = [
  ...BANDS.map((b, i) => [`roads-${i}`, `way(area.a)[highway~"${MAIN}"]${box(b)};out tags geom qt;`]),
  // Đường nhỏ chỉ lấy khi có gắn tốc độ hoặc lệnh cấm.
  ['minor', `(way(area.a)[highway~"^(unclassified|residential|living_street)$"][maxspeed];
     way(area.a)[highway~"^(unclassified|residential|living_street)$"][~"^(motorcar|motor_vehicle|hgv)$"~"^no$"];
     way(area.a)[highway~"^(unclassified|residential|living_street)$"][~"^(maxweight|maxheight)$"~"^[0-9]"];);out tags geom qt;`],
  // Tâm các đường dân sinh: dùng ước lượng khu đông dân cư.
  ...[[8, 10.9], [10.9, 14], [14, 20.5], [20.5, 23.5]].map((b, i) =>
    [`dense-${i}`, `way(area.a)[highway~"^(residential|living_street)$"]${box(b)};out ids center qt;`]),
  ['points', `(node(area.a)[highway=speed_camera];node(area.a)[traffic_sign];
     node(area.a)[man_made=surveillance][surveillance=traffic];);out body qt;`],
  ['relations', `(relation(area.a)[type=enforcement];relation(area.a)[type=restriction];);out body geom qt;`],
  ...cities.map(c => ['names-' + c.city, `way(${c.bbox.join(',')})[highway~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service)(_link)?$"][~"^(name|ref|alt_name|old_name|official_name)$"~"."];out tags geom qt;`]),
];

const sleep = ms => new Promise(r => setTimeout(r, ms));

async function run([name, body]) {
  const out = path.join(DIR, name + '.json');
  if (!FORCE && fs.existsSync(out)) { console.log(name.padEnd(12), 'đã có trong cache'); return; }
  const q = `[out:json][timeout:240][maxsize:1000000000];${AREA}${body}`;
  let last = '';
  for (let attempt = 0; attempt < 6; attempt++) {
    const host = HOSTS[attempt % HOSTS.length];
    const t = Date.now();
    try {
      const r = await fetch(host, {
        method: 'POST',
        headers: { 'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded' },
        body: 'data=' + encodeURIComponent(q),
        signal: AbortSignal.timeout(260_000),
      });
      if (!r.ok) throw new Error('HTTP ' + r.status);
      const j = JSON.parse(await r.text());
      // Overpass trả HTTP 200 kèm "remark" khi hết giờ hoặc thiếu bộ nhớ: dữ liệu lúc đó bị cụt.
      if (j.remark && /error|timed out|memory/i.test(j.remark)) throw new Error(j.remark);
      if (!j.elements.length) throw new Error('kết quả rỗng');
      fs.writeFileSync(out + '.tmp', JSON.stringify(j));
      fs.renameSync(out + '.tmp', out);
      console.log(name.padEnd(12), String(j.elements.length).padStart(7), 'phần tử', ((Date.now() - t) / 1000).toFixed(0) + 's', new URL(host).host, j.osm3s?.timestamp_osm_base);
      return;
    } catch (e) {
      last = e.message;
      console.log(name.padEnd(12), 'lỗi', new URL(host).host, e.message.slice(0, 90));
      await sleep(/429/.test(e.message) ? 15_000 : 3000 * (attempt + 1));
    }
  }
  throw new Error(`${name}: ${last}`);
}

fs.mkdirSync(DIR, { recursive: true });
const queue = [...JOBS];
const failed = [];
// Overpass cho mỗi máy khách khoảng 2 luồng, không chạy nhiều hơn.
await Promise.all([0, 1].map(async () => {
  while (queue.length) {
    const job = queue.shift();
    try { await run(job); } catch (e) { failed.push(e.message); }
  }
}));
if (failed.length) { console.error('THẤT BẠI:', failed.join(' | ')); process.exit(1); }
