#!/usr/bin/env bash
# Быстрая итерация над нативным хуком: подменить libbcroute.so в уже собранном APK и переподписать (без apktool).
#   tools/swap-lib.sh <in.apk> <libbcroute.so> <out.apk>
set -euo pipefail
IN=$1; LIB=$2; OUT=$3
T=$(mktemp --suffix=.apk)
python3 - "$IN" "$LIB" "$T" <<'PY'
import sys, zipfile
src, lib, dst = sys.argv[1:]
name = 'lib/arm64-v8a/libbcroute.so'
with zipfile.ZipFile(src) as zi, zipfile.ZipFile(dst, 'w') as zo:
    for it in zi.infolist():
        if it.filename.startswith('META-INF/') and it.filename.split('/')[-1].split('.')[-1] in ('SF', 'RSA', 'EC', 'DSA', 'MF'): continue
        data = open(lib, 'rb').read() if it.filename == name else zi.read(it)
        ni = zipfile.ZipInfo(it.filename, it.date_time); ni.compress_type = it.compress_type; ni.external_attr = it.external_attr
        zo.writestr(ni, data)
PY
python3 "$(dirname "$0")/../../patcher/patch.py" sign "$T" "$OUT"
rm -f "$T"
