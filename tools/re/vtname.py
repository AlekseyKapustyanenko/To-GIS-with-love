#!/usr/bin/env python3
"""Имя класса по адресу vtable (address point, как лежит в объекте): python3 vtname.py lib.so 0x1485b2a8 …"""
import sys, struct
from elftools.elf.elffile import ELFFile
so, *addrs = sys.argv[1:]
elf = ELFFile(open(so, 'rb')); data = open(so, 'rb').read()
def va2off(va):
    for sg in elf.iter_segments():
        if sg['p_type'] == 'PT_LOAD' and sg['p_vaddr'] <= va < sg['p_vaddr'] + sg['p_filesz']: return va - sg['p_vaddr'] + sg['p_offset']
rel = {}
for sec in elf.iter_sections():
    if sec.name == '.relr.dyn':
        where = 0
        for (e,) in struct.iter_unpack('<Q', sec.data()):
            if e & 1 == 0: rel[e] = None; where = e + 8
            else:
                b = e >> 1; i = 0
                while b:
                    if b & 1: rel[where + i * 8] = None
                    b >>= 1; i += 1
                where += 63 * 8
    elif sec.header['sh_type'] == 'SHT_RELA':
        for r in sec.iter_relocations():
            if r['r_info_type'] == 1027: rel[r['r_offset']] = r['r_addend']
def q(va):
    a = rel.get(va)
    return a if a is not None else struct.unpack_from('<Q', data, va2off(va))[0]
for a in addrs:
    a = int(a, 16); ti = q(a - 8)
    try:
        nm = q(ti + 8); o = va2off(nm); name = data[o:data.index(b'\0', o)].decode()
    except Exception as e: name = f'? ({e})'
    print(hex(a), name[:160])
