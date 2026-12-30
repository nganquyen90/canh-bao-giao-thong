#!/usr/bin/env bash
# Cài app lên máy ảo, giả lập xe chạy phố Hai Bà Trưng (Hà Nội), chụp màn hình và bắt lỗi văng app.
set -euo pipefail
mkdir -p shots
APK=$(find out -name '*.apk' | head -1)
adb install -r -g "$APK"
adb logcat -c
adb shell am start -W -n vn.canhbao/.MainActivity
sleep 6
adb exec-out screencap -p > shots/1-mo-app.png
# Kiểm ngay lúc này, để lâu thì nhật ký trôi mất.
adb logcat -d -s DataStore > shots/du-lieu.txt
cat shots/du-lieu.txt
grep -q 'vn-roads.zip bản' shots/du-lieu.txt || { echo 'Không mở được gói đường nhỏ'; exit 1; }
# Đóng thông báo lần đầu: nút dương nằm góc phải dưới hộp thoại, dùng bàn phím cho chắc.
adb shell input keyevent KEYCODE_TAB
adb shell input keyevent KEYCODE_ENTER
sleep 4
# Đếm khung hình trong lúc chạy: bản đồ phải vẽ liên tục, không phải mỗi giây một lần.
adb shell dumpsys gfxinfo vn.canhbao reset >/dev/null
# Đi từ ngã tư Quán Sứ về phía Hàng Bài, khoảng 35 km/h (19 hải lý/giờ).
for i in $(seq 0 40); do
  lat=$(awk -v i="$i" 'BEGIN{printf "%.6f", 21.02655 - i*0.0000350}')
  lon=$(awk -v i="$i" 'BEGIN{printf "%.6f", 105.84560 + i*0.0000890}')
  adb emu geo fix "$lon" "$lat" 10 10 19 >/dev/null
  sleep 1
  if [ "$i" = 24 ]; then adb exec-out screencap -p > shots/2-dang-chay.png; fi
done
adb exec-out screencap -p > shots/3-dang-chay.png
adb shell dumpsys gfxinfo vn.canhbao > shots/khung-hinh.txt
grep -E 'Total frames|Janky frames:|percentile' shots/khung-hinh.txt || true
frames=$(awk '/Total frames rendered/{print $4; exit}' shots/khung-hinh.txt)
if [ "${frames:-0}" -lt 120 ]; then echo "Bản đồ không vẽ liên tục: ${frames:-0} khung"; exit 1; fi
# Thông báo chạy nền ghi tên đường đang khớp: phải đúng phố xe đi, không phải phố cắt ngang.
adb shell dumpsys notification --noredact > shots/thong-bao.txt
if ! grep 'Phố Hai Bà Trưng, ' shots/thong-bao.txt; then echo 'Khớp sai đường:'; grep 'android.text' shots/thong-bao.txt || true; exit 1; fi
# Thu nhỏ bằng nút trừ ở mép phải, rồi chạm nút "Về xe" vừa hiện ra.
for _ in 1 2 3; do adb shell input tap 985 1686; sleep 1; done
adb exec-out screencap -p > shots/6-thu-nho.png
adb shell input tap 953 1248
sleep 1
# Kéo bản đồ đi thật xa: nhiều màn hình liền, phải còn đường và hiện nút "Về xe".
for _ in 1 2 3 4 5 6; do adb shell input swipe 540 700 540 1500 250; done
sleep 3
adb exec-out screencap -p > shots/7-keo-xa.png
adb shell input tap 953 1248
sleep 1
# Mở cài đặt, rồi xoay ngang.
adb shell input tap 885 2250
sleep 2
adb exec-out screencap -p > shots/4-cai-dat.png
adb shell input keyevent KEYCODE_BACK
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
# Máy ảo chỉ xoay màn hình, thân máy đứng yên nên hướng lệch đi. Chạy tiếp vài giây để GPS chỉnh lại như trên đường thật.
for i in $(seq 41 48); do
  lat=$(awk -v i="$i" 'BEGIN{printf "%.6f", 21.02655 - i*0.0000350}')
  lon=$(awk -v i="$i" 'BEGIN{printf "%.6f", 105.84560 + i*0.0000890}')
  adb emu geo fix "$lon" "$lat" 10 10 19 >/dev/null
  sleep 1
done
adb exec-out screencap -p > shots/5-xoay-ngang.png
adb shell dumpsys activity services vn.canhbao | grep -E 'ServiceRecord|isForeground' || true
adb logcat -d > shots/logcat.txt
if grep -A20 'FATAL EXCEPTION' shots/logcat.txt; then echo 'App bị văng'; exit 1; fi
adb shell pidof vn.canhbao >/dev/null || { echo 'App không còn chạy'; exit 1; }
grep -E 'DataStore|DriveService' shots/logcat.txt || true
echo 'Chạy thử đạt'
