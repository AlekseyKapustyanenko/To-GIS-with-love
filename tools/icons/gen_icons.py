#!/usr/bin/env python3
"""
Свои иконки для часов вместо ресурсов 2GIS.

  * Material Symbols (Google, Apache-2.0, https://github.com/google/material-design-icons) — повороты, транспорт,
    флаги и т. п. SVG скачиваются с jsdelivr (пакет @material-symbols/svg-400) и кэшируются в tools/icons/material/.
  * Круговые развязки (ringroad_*) рисуются здесь же параметрически: въезд снизу, дуга по кольцу в сторону
    движения и стрелка на нужный съезд.

Результат: companion/wear/src/main/res/drawable/ic_*.xml (белые векторы). Сопоставление ключей 2GIS → иконка —
в ManeuverIcons.kt. Запуск: python3 tools/icons/gen_icons.py
"""
import math, os, re, sys, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
OUT = os.path.join(ROOT, "companion/wear/src/main/res/drawable")
CACHE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "material")
CDN = "https://cdn.jsdelivr.net/npm/@material-symbols/svg-400@0.27.0/rounded/{}-fill.svg"

MATERIAL = """turn_left turn_right turn_slight_left turn_slight_right turn_sharp_left turn_sharp_right u_turn_left
u_turn_right straight fork_left fork_right ramp_left ramp_right roundabout_right roundabout_left directions_bus tram
train subway directions_railway directions_walk directions_bike local_taxi stairs flag sports_score trip_origin
directions_boat airport_shuttle monorail funicular gondola_lift navigation location_on toll warning elevator
local_shipping swap_horiz logout more_horiz moving""".split()


def material(name):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name + ".svg")
    if not os.path.exists(path):
        with urllib.request.urlopen(CDN.format(name), timeout=20) as r, open(path, "wb") as f:
            f.write(r.read())
    svg = open(path).read()
    d = re.findall(r'<path[^>]*\sd="([^"]+)"', svg)
    if not d:
        sys.exit("no path in " + name)
    paths = "\n".join(f'        <path android:fillColor="#FFFFFF" android:pathData="{p}" />' for p in d)
    # viewBox у Material Symbols: 0 -960 960 960 → сдвигаем группу вниз на 960
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Material Symbols «{name}» (Google, Apache-2.0). Сгенерировано tools/icons/gen_icons.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="36dp" android:height="36dp" android:viewportWidth="960" android:viewportHeight="960">
    <group android:translateY="960">
{paths}
    </group>
</vector>
"""


def ring(side, n, left_hand):
    """side: 'right'|'left' — куда закручивает дуга; n — сколько градусов по кольцу (360 — разворот)."""
    cx, cy, r = 24.0, 21.0, 8.5
    n = min(n, 330)  # разворот: съезд рядом со въездом, но не поверх него
    ccw = side == "right"  # вправо по кольцу = против часовой на экране (въезд снизу)
    b = math.radians(180 - n if ccw else 180 + n)  # азимут съезда (по часовой от «вверх»)
    ux, uy = math.sin(b), -math.cos(b)
    sx, sy = cx, cy + r
    px, py = cx + r * ux, cy + r * uy
    ex, ey = cx + (r + 7) * ux, cy + (r + 7) * uy
    tx, ty = cx + (r + 13) * ux, cy + (r + 13) * uy
    bx, by = cx + (r + 6) * ux, cy + (r + 6) * uy
    qx, qy = -uy, ux
    large = 1 if n > 180 else 0
    sweep = 0 if ccw else 1
    f = lambda v: f"{v:.2f}"
    active = (f"M24,46 L24,{f(sy)} A{r},{r} 0 {large},{sweep} {f(px)},{f(py)} L{f(ex)},{f(ey)}")
    head = (f"M{f(tx)},{f(ty)} L{f(bx + 5.5 * qx)},{f(by + 5.5 * qy)} L{f(bx - 5.5 * qx)},{f(by - 5.5 * qy)} Z")
    circle = f"M{cx - r},{cy} a{r},{r} 0 1,0 {2 * r},0 a{r},{r} 0 1,0 {-2 * r},0"
    note = "левостороннее движение" if left_hand else "правостороннее движение"
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Круговое движение ({note}): {side} {n}°. Нарисовано tools/icons/gen_icons.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="36dp" android:height="36dp" android:viewportWidth="48" android:viewportHeight="48">
    <path android:strokeColor="#66FFFFFF" android:strokeWidth="3" android:pathData="{circle}" />
    <path android:strokeColor="#FFFFFF" android:strokeWidth="4.5" android:strokeLineCap="round"
        android:strokeLineJoin="round" android:pathData="{active}" />
    <path android:fillColor="#FFFFFF" android:strokeColor="#FFFFFF" android:strokeWidth="1.5"
        android:strokeLineJoin="round" android:pathData="{head}" />
</vector>
"""


def main():
    os.makedirs(OUT, exist_ok=True)
    for name in MATERIAL:
        open(os.path.join(OUT, f"ic_m_{name}.xml"), "w").write(material(name))
    count = 0
    for left_hand in (False, True):
        for side in ("right", "left"):
            for n in (45, 90, 135, 180, 225, 270, 315, 360):
                pre = "ic_ring_leftside_" if left_hand else "ic_ring_"
                open(os.path.join(OUT, f"{pre}{side}_{n}.xml"), "w").write(ring(side, n, left_hand))
                count += 1
    print(f"material: {len(MATERIAL)}, ring: {count} → {OUT}")


if __name__ == "__main__":
    main()
