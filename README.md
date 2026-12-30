# Cảnh báo giao thông Việt Nam

App Android nhắc giới hạn tốc độ, camera phạt nguội và biển cấm theo GPS, hiện được trên màn hình xe qua Android Auto. Chạy không cần mạng sau khi đã có dữ liệu.

## Cài lên điện thoại

1. Vào mục **Releases** của kho này, bản **Ứng dụng Android**, tải `canh-bao-giao-thong.apk`.
2. Mở file, cho phép cài từ nguồn này. Cần Android 9 trở lên.
3. Mở app, cấp quyền **Vị trí chính xác** và **Thông báo**.
4. Nếu không nghe giọng nói: Cài đặt máy > Chuyển văn bản thành giọng nói > tải tiếng Việt.

Bản đồ trên điện thoại: chụm hai ngón hoặc bấm **+ / −** để phóng to, thu nhỏ; kéo một ngón để xem chỗ khác, đi xa bao nhiêu cũng được; bấm **Về xe** để quay lại. Bản đồ xoay theo hướng xe chạy, không xoay theo điện thoại; bấm **Theo xe / Bắc** để giữ hướng bắc luôn ở trên.

Cách dùng này có đủ cảnh báo trên điện thoại, giọng nói ra loa xe qua Bluetooth hoặc Android Auto.

## Hiện trên màn hình Android Auto

Google chỉ cho app loại này hiện trên xe thật khi được cài qua Google Play. Bật "Nguồn không xác định" trong Android Auto **không** có tác dụng với app dùng Car App Library ([tài liệu Google](https://developer.android.com/training/cars/testing)). Các bước:

1. Tạo tài khoản Google Play Console (Google thu phí đăng ký một lần).
2. Tạo khoá ký riêng, thêm vào Settings > Secrets > Actions của kho: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`. Chạy lại workflow.
3. Lấy file `.aab` trong artifact `apk`, đưa lên **Internal testing**, thêm email của mình làm người thử.
4. Cài app bằng đường dẫn thử nghiệm của Play, cắm xe, mở app trong danh sách ứng dụng của Android Auto.

Muốn thử không cần xe: dùng [Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu) trên máy tính.

Đưa ra công khai trên Play là chuyện khác: Google yêu cầu app loại dẫn đường phải có chỉ đường từng chặng, app này chưa có.

## Dữ liệu

| Loại | Nguồn | Ghi chú |
|---|---|---|
| Đường, tốc độ, cấm rẽ, cấm xe, tải trọng, chiều cao | OpenStreetMap | Build lại mỗi ngày |
| Đường nhỏ (đường liên xã, đường dân sinh) | OpenStreetMap, bản trích của [Geofabrik](https://download.geofabrik.de/asia/vietnam.html) | Chỉ để vẽ bản đồ, không dùng để cảnh báo. Dựng lại khoảng mỗi tháng |
| Camera Hà Nội | Danh sách Công an TP Hà Nội công bố 04/2026 | 195 nút đang chạy, 276 điểm dự kiến từ 07/2026 |
| Camera TP.HCM | PC08, theo Tuổi Trẻ 11/2025 | 28 nút |
| Camera Hải Phòng | Công an TP Hải Phòng, theo Lao Động 09/2025 | 30 nút |
| Tốc độ mặc định | Điều 6 Thông tư 38/2024/TT-BGTVT | Dùng khi đường chưa có số theo biển |

- App tự kiểm tra dữ liệu mới mỗi 12 giờ, mặc định chỉ tải khi có Wi-Fi: gói cảnh báo khoảng 13 MB, gói đường nhỏ khoảng 20 MB (mỗi tháng một lần).
- `dist/report.json` liệt kê điểm nào trong danh sách công bố chưa định vị được và lý do.
- Danh sách camera của công an **không** tự cập nhật: khi có danh sách mới, sửa file trong `pipeline/sources/`.
- GitHub tắt lịch chạy hằng ngày nếu kho không có thay đổi nào trong 60 ngày. Khi đó vào tab Actions bật lại.

### Thêm camera

Trong app bấm **Báo điểm** khi đang ở đó, rồi **Cài đặt > Chia sẻ điểm đã lưu**. Dán các điểm vào `pipeline/sources/community.geojson` (cùng định dạng) để mọi máy cùng nhận.

## Giới hạn cần biết

- Chưa có nguồn mở nào đủ camera cả nước. Ngoài Hà Nội, TP.HCM, Hải Phòng thì camera rất thưa.
- Không có tổ đội CSGT bắn tốc độ lưu động.
- Tốc độ ghi "ước lượng" là suy ra từ loại đường và mật độ dân cư, có thể sai. App chỉ đọc cảnh báo khi vượt cả mức cao nhất luật có thể cho phép.
- Biển báo ngoài đường luôn đúng hơn app.

## Cho người phát triển

```
node pipeline/fetch-osm.mjs   # tải OSM vào pipeline/.cache
node pipeline/build.mjs       # dựng dist/vn-data.zip
node pipeline/check.mjs       # chặn dữ liệu hỏng
node pipeline/roads.mjs       # tải bản trích 340 MB, dựng và kiểm tra dist/vn-roads.zip
gradle testDebugUnitTest assembleDebug
```

`app/.../core` là lõi cảnh báo thuần Kotlin, không dính Android. `pipeline/format.mjs` và `core/TileCodec.kt` phải luôn khớp nhau.

Dữ liệu bản đồ © OpenStreetMap contributors, giấy phép ODbL.
