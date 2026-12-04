#!/usr/bin/env python3
"""Разбор дампов libbcroute (files/bcroute/*.bin): ищем в графе объектов маршрута массивы координат.
Формат записи: u64 адрес, u64 (глубина<<32 | длина), байты узла."""
import sys, struct, glob

def load(path):
    d = open(path, 'rb').read(); i = 0; nodes = {}
    while i + 16 <= len(d):
        addr, x = struct.unpack_from('<QQ', d, i); n = x & 0xffffffff; depth = x >> 32
        nodes[addr] = (depth, d[i + 16:i + 16 + n]); i += 16 + n
    return nodes

def geo_pairs(b, fmt):
    """Сколько подряд идущих пар похожи на координаты (lat 40..70 / lon 19..180), для double и float, int(1e7)."""
    res = []
    if fmt == 'd':
        vals = [struct.unpack_from('<d', b, o)[0] for o in range(0, len(b) - 7, 8)]; step = 8
    elif fmt == 'f':
        vals = [struct.unpack_from('<f', b, o)[0] for o in range(0, len(b) - 3, 4)]; step = 4
    else:
        vals = [struct.unpack_from('<i', b, o)[0] / 1e7 for o in range(0, len(b) - 3, 4)]; step = 4
    ok = lambda a, c: (40 < a < 70 and 19 < c < 180) or (19 < a < 180 and 40 < c < 70)
    i = 0
    while i + 1 < len(vals):
        j = i
        while j + 1 < len(vals) and ok(vals[j], vals[j + 1]): j += 2
        if (j - i) // 2 >= 3: res.append((i * step, (j - i) // 2, vals[i:min(j, i + 8)]))
        i = j + 1 if j > i else i + 1
    return res

for path in sorted(glob.glob(sys.argv[1] + '/*.bin') if len(sys.argv) > 1 else []):
    nodes = load(path)
    print(f'== {path}: {len(nodes)} nodes')
    for addr, (depth, b) in sorted(nodes.items(), key=lambda kv: kv[1][0]):
        for fmt in 'dfi':
            for off, n, sample in geo_pairs(b, fmt):
                # кто ссылается на этот узел
                refs = [f'{a:x}+{o:x}' for a, (_, bb) in nodes.items() for o in range(0, len(bb) - 7, 8)
                        if struct.unpack_from('<Q', bb, o)[0] & 0x00ffffffffffffff == addr][:3]
                print(f'  d={depth} {addr:x}+{off:x} {fmt} pairs>={n} {["%.6f" % v for v in sample]} refs={refs}')
