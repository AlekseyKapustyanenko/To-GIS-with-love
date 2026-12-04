#!/usr/bin/env python3
"""Найти vtable класса по RTTI-имени (Itanium ABI) в stripped arm64 .so: имя → typeinfo → vtable → функции.
python3 vtable.py lib.so N4dgis11map_routing22ZenithRouteDataFactoryE"""
import sys, struct
from elftools.elf.elffile import ELFFile
from elftools.elf.relocation import RelocationSection
so, *names = sys.argv[1:]
f = open(so, 'rb'); elf = ELFFile(f); data = open(so, 'rb').read()
rel = {}
for sec in elf.iter_sections():
    if isinstance(sec, RelocationSection) and sec.is_RELA():
        for r in sec.iter_relocations():
            if r['r_info_type'] == 1027: rel[r['r_offset']] = r['r_addend']  # R_AARCH64_RELATIVE
# RELR (.relr.dyn): относительные релокации в сжатом виде, значение лежит прямо в файле
def va2off(va):
    for sg in elf.iter_segments():
        if sg['p_type'] == 'PT_LOAD' and sg['p_vaddr'] <= va < sg['p_vaddr'] + sg['p_filesz']: return va - sg['p_vaddr'] + sg['p_offset']
for sec in elf.iter_sections():
    if sec.name == '.relr.dyn':
        raw = sec.data(); where = 0
        for (e,) in struct.iter_unpack('<Q', raw):
            if e & 1 == 0:
                rel[e] = struct.unpack_from('<Q', data, va2off(e))[0]; where = e + 8
            else:
                b = e >> 1; i = 0
                while b:
                    if b & 1:
                        a = where + i * 8; rel[a] = struct.unpack_from('<Q', data, va2off(a))[0]
                    b >>= 1; i += 1
                where += 63 * 8
by_val = {}
for o, a in rel.items(): by_val.setdefault(a, []).append(o)
def off2va(off):
    for s in elf.iter_segments():
        if s['p_type'] == 'PT_LOAD' and s['p_offset'] <= off < s['p_offset'] + s['p_filesz']: return off - s['p_offset'] + s['p_vaddr']
text = elf.get_section_by_name('.text'); t0, t1 = text['sh_addr'], text['sh_addr'] + text['sh_size']
for n in names:
    pos = data.find(b'\0' + n.encode() + b'\0')
    if pos < 0: print('no name', n); continue
    sva = off2va(pos + 1)
    for ti_name_slot in by_val.get(sva, []):
        ti = ti_name_slot - 8
        for vslot in by_val.get(ti, []):
            v = vslot + 8; fns = []
            while v in rel and t0 <= rel[v] < t1: fns.append(rel[v]); v += 8
            print(f'{n}: typeinfo {ti:#x} vtable {vslot - 8:#x} fns@{vslot + 8:#x}: ' + ' '.join(f'{x:#x}' for x in fns[:40]))
