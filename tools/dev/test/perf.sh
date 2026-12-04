#!/usr/bin/env bash
# Замер производительности режима карты на часах: CPU/память часов и телефона, трафик часов, задержка жестов.
# Использование: tools/test/perf.sh <label> <component> [am-extras…]
#   tools/test/perf.sh tiles-v1  ru.bettercompanion.wear/.MainActivity
#   tools/test/perf.sh hybrid-phone ru.bettercompanion.render/ru.bettercompanion.hybrid.HybridActivity --es mode phone
# Фазы: прогрев 20 с → покой 30 с → взаимодействие 30 с (сдвиги + безель). Результат — строка JSON в stdout.
set -uo pipefail
LABEL=$1; COMP=$2; shift 2
A="adb -H host.docker.internal -P 5037"; P="$A -s emulator-5554"; W="$A -s emulator-5556"
WPKG=${COMP%%/*}
PHONE_PKGS="ru.bettercompanion.render ru.dublgis.dgismobile ru.dublgis.dgismobile:androidauto_engine"

ticks() { # $1=adb, $2=pkg → сумма utime+stime всех процессов пакета (в тиках, 100/с)
  local pids; pids=$($1 shell pidof $2 2>/dev/null)
  local t=0
  for pid in $pids; do
    v=$($1 shell cat /proc/$pid/stat 2>/dev/null | awk '{print $14+$15}'); t=$((t + ${v:-0}))
  done; echo $t
}
pss() { # МБ PSS по пакетам
  local t=0
  for p in $2; do v=$($1 shell dumpsys meminfo $p 2>/dev/null | awk '/TOTAL PSS:/{print $3; exit} /^ *TOTAL /{print $2; exit}'); t=$((t + ${v:-0})); done
  echo $((t / 1024))
}
netbytes() { $W shell cat /proc/net/dev | awk '/wlan0|eth0/{rx+=$2; tx+=$10} END{print rx+tx}'; }

$W shell input keyevent WAKEUP
$W shell setprop log.tag.BC_Lat DEBUG
$W shell am force-stop ru.dublgis.dgismobile; $W shell am force-stop ru.bettercompanion.render
# Остановить трансляцию с прошлого прогона (иначе движок на телефоне портит замер следующего режима)
$P shell am start-foreground-service -n ru.bettercompanion.render/.phone.RenderService -a ru.bettercompanion.render.STOP >/dev/null 2>&1
sleep 5
$W logcat -c
T0=$(date +%s%N)
$W shell am start -n "$COMP" "$@" >/dev/null
sleep 20
measure() { # $1=фаза, $2=секунд, $3=функция-нагрузка
  local wt0 pt0 nb0 wt1 pt1 nb1
  wt0=$(ticks "$W" "$WPKG"); pt0=$(ticks "$P" "$PHONE_PKGS"); nb0=$(netbytes)
  $3 $2
  wt1=$(ticks "$W" "$WPKG"); pt1=$(ticks "$P" "$PHONE_PKGS"); nb1=$(netbytes)
  echo "\"$1\":{\"watch_cpu_pct\":$(( (wt1-wt0) * 100 / ($2*100) )),\"phone_cpu_pct\":$(( (pt1-pt0) * 100 / ($2*100) )),\"watch_net_kbps\":$(( (nb1-nb0) / 1024 / $2 ))}"
}
idle() { sleep $1; }
interact() {
  local end=$(( $(date +%s) + $1 )) i=0
  while [ "$(date +%s)" -lt "$end" ]; do
    case $((i % 4)) in
      0) $W shell input swipe 180 227 280 227 300 ;;
      1) $W shell input rotaryencoder scroll --axis SCROLL,1 ;;
      2) $W shell input swipe 280 227 180 227 300 ;;
      3) $W shell input rotaryencoder scroll --axis SCROLL,-1 ;;
    esac
    i=$((i+1)); sleep 0.7
  done
}
I=$(measure idle 30 idle)
X=$(measure interactive 30 interact)
WM=$(pss "$W" "$WPKG"); PM=$(pss "$P" "$PHONE_PKGS")
# Задержка: жест на часах → первый кадр телефона, где он учтён (только режим «телефон»)
LAT=$($W logcat -d -s BC_Lat:D | python3 -c '
import sys, re, statistics
g = {}; f = []
for l in sys.stdin:
    m = re.search(r"gesture id=(\d+) t=(\d+)", l)
    if m: g[int(m[1])] = int(m[2]); continue
    m = re.search(r"frame gid=(\d+) t=(\d+)", l)
    if m: f.append((int(m[2]), int(m[1])))
lat = []
for gid, t in g.items():
    nxt = [ft for ft, fg in f if fg >= gid and ft >= t]
    if nxt: lat.append(min(nxt) - t)
first = min((ft for ft, _ in f), default=None)
print("{\"gestures\":%d,\"lat_med_ms\":%s,\"lat_p90_ms\":%s,\"frames\":%d}" % (len(lat),
    int(statistics.median(lat)) if lat else "null",
    int(sorted(lat)[int(len(lat)*0.9)-1]) if len(lat) >= 3 else "null", len(f)))
')
echo "{\"label\":\"$LABEL\",$I,$X,\"watch_pss_mb\":$WM,\"phone_pss_mb\":$PM,\"latency\":$LAT}"
