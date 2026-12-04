#!/usr/bin/env bash
# Записывает экран часов при зуме безелем (4 щелчка «от», 4 «к») и режет на кадры.
# Использование: tools/test/watch-zoom-video.sh <out-dir> [pkg/activity]
# Нужны: adb хоста (host.docker.internal:5037), эмуляторы emulator-5554 (телефон) и emulator-5556 (часы),
# ffmpeg, python3 с Pillow/numpy.
set -euo pipefail
OUT=${1:?out dir}; ACT=${2:-ru.bettercompanion.render/.wear.RenderActivity}
mkdir -p "$OUT"
A="adb -H host.docker.internal -P 5037"; P="$A -s emulator-5554"; W="$A -s emulator-5556"
# Позиция телефона (Москва, Кремль)
for pr in gps network fused; do
  $P shell cmd location providers add-test-provider $pr >/dev/null 2>&1 || true
  $P shell cmd location providers set-test-provider-enabled $pr true
  $P shell cmd location providers set-test-provider-location $pr --location 55.7520,37.6175
done
$W shell input keyevent WAKEUP
$W shell am start -n "$ACT" >/dev/null
# Ждём, пока на часах появится карта (не однотонная картинка), иначе «я здесь» и повтор
detail() { $W exec-out screencap -p > "$OUT/probe.png"; python3 - "$OUT/probe.png" <<'PY'
import sys, numpy as np
from PIL import Image
a = np.asarray(Image.open(sys.argv[1]).convert('L'), dtype=float)
h, w = a.shape; c = a[h//4:3*h//4, w//4:3*w//4]
print(int(c.std()))
PY
}
for i in $(seq 1 12); do
  s=$(detail); [ "$s" -ge 25 ] && break
  $W shell input swipe 227 227 227 227 1200; sleep 6
done
echo "map detail (std) = $s"
# Начальный масштаб — пару щелчков от себя, чтобы было куда приближать
for i in 1 2; do $W shell input rotaryencoder scroll --axis SCROLL,1; sleep 0.5; done; sleep 4
$P logcat -c
$W shell "screenrecord --time-limit 13 --bit-rate 6000000 /sdcard/r.mp4" & REC=$!
sleep 1.5
for i in 1 2 3 4; do $W shell input rotaryencoder scroll --axis SCROLL,1; sleep 0.25; done; sleep 4.5
for i in 1 2 3 4; do $W shell input rotaryencoder scroll --axis SCROLL,-1; sleep 0.25; done; sleep 3
wait $REC || true
$W pull /sdcard/r.mp4 "$OUT/zoom.mp4" >/dev/null
$P logcat -d -s BC_Frames:D > "$OUT/frames.log" || true
ffmpeg -v error -y -ss 1 -i "$OUT/zoom.mp4" -vf "fps=10,crop=300:300:77:77,scale=150:-1,tile=10x12" -frames:v 1 "$OUT/sheet.png"
echo "$OUT/sheet.png"
