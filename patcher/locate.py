#!/usr/bin/env python3
"""Те же правила поиска, что в patcher/native/locate.c, но по файлу libv4android.so — проверить сборку 2GIS
до установки (patch.py info --deep) и сверить с проверенными версиями.

    python3 patcher/locate.py libv4android.so

Нужно: pip install pyelftools numpy. Результат — смещения от базы библиотеки.
"""
import struct, sys

import numpy as np
from elftools.elf.elffile import ELFFile

ROUTE_STRINGS = {
    "add": "RouteMapObjectSource::add_object: ",
    "repl_all": "RouteMapObjectSource::replace_all_objects: ",
    "clear": "RouteMapObjectSource::clear",
    "remove": "RouteMapObjectSource::remove_object: ",
    "repl_one": "RouteMapObjectSource::replace_object: old_object: ",
}
FACTORY = "N4dgis11map_routing22ZenithRouteDataFactoryE"
CLIPPER = "N4dgis3map8clippers21CameraPositionClipperE"
PAC = (0xd503233f, 0xd503245f, 0xd50324df, 0xd503241f)


class Lib:
    def __init__(self, path):
        self.data = open(path, "rb").read()
        self.elf = ELFFile(open(path, "rb"))
        self.segs = [(s["p_vaddr"], s["p_offset"], s["p_filesz"], s["p_memsz"], s["p_flags"])
                     for s in self.elf.iter_segments() if s["p_type"] == "PT_LOAD"]
        self.rel = self._relocs()

    def off2va(self, o):
        for va, off, fsz, _, _ in self.segs:
            if off <= o < off + fsz:
                return o - off + va

    def va2off(self, va):
        for v, off, fsz, _, _ in self.segs:
            if v <= va < v + fsz:
                return va - v + off

    def in_text(self, va):
        return any(v <= va < v + msz for v, _, _, msz, fl in self.segs if fl & 1)

    def _relocs(self):
        """Значения слотов после загрузки: R_AARCH64_RELATIVE (RELA) и .relr.dyn."""
        rel = {}
        for sec in self.elf.iter_sections():
            if sec.header["sh_type"] == "SHT_RELA":
                for r in sec.iter_relocations():
                    if r["r_info_type"] == 1027:
                        rel[r["r_offset"]] = r["r_addend"]
            elif sec.name == ".relr.dyn":
                where = 0
                for (e,) in struct.iter_unpack("<Q", sec.data()):
                    if e & 1 == 0:
                        rel[e] = struct.unpack_from("<Q", self.data, self.va2off(e))[0]; where = e + 8
                    else:
                        b, i = e >> 1, 0
                        while b:
                            if b & 1:
                                a = where + i * 8
                                rel[a] = struct.unpack_from("<Q", self.data, self.va2off(a))[0]
                            b >>= 1; i += 1
                        where += 63 * 8
        return rel

    def find_str(self, s, exact):
        pat = b"\0" + s.encode() + (b"\0" if exact else b"")
        pos = self.data.find(pat)
        return self.off2va(pos + 1) if pos >= 0 else None

    def text_words(self):
        va, off, fsz, _, _ = next(s for s in self.segs if s[4] & 1)
        return va, np.frombuffer(self.data, dtype="<u4", count=fsz // 4, offset=off)

    def func_start(self, w, tva, pc):
        i = (pc - tva) // 4
        lo = max(0, i - 0x10000)
        while i >= lo:
            if (int(w[i]) & 0xFFC07FFF) == 0xA9807BFD:
                while i > 0 and int(w[i - 1]) in PAC:
                    i -= 1
                return tva + i * 4
            i -= 1
        return None

    def xref_funcs(self, strings):
        tva, w = self.text_words()
        idx = np.nonzero((w & 0x9F000000) == 0x90000000)[0]
        ww = w[idx].astype(np.int64)
        imm = (((ww >> 5) & 0x7FFFF) << 2) | ((ww >> 29) & 3)
        imm = np.where(imm & (1 << 20), imm - (1 << 21), imm)
        page = ((tva + idx.astype(np.int64) * 4) & ~0xFFF) + (imm << 12)
        out = {}
        for k, s in strings.items():
            va = self.find_str(s, False)
            fns = set()
            if va is not None:
                for j in np.nonzero(page == (va & ~0xFFF))[0]:
                    i = int(idx[j]); rd = int(ww[j]) & 31
                    for n in range(1, 8):
                        if i + n >= len(w):
                            break
                        a = int(w[i + n])
                        if (a & 0xFF800000) == 0x91000000 and (a >> 5) & 31 == rd and (a >> 10) & 0xFFF == va & 0xFFF:
                            fns.add(self.func_start(w, tva, tva + i * 4)); break
            out[k] = fns.pop() if len(fns) == 1 and None not in fns else None
        return out

    def vtable(self, mangled):
        name = self.find_str(mangled, True)
        if name is None:
            return None
        by_val = {}
        for o, v in self.rel.items():
            by_val.setdefault(v, []).append(o)
        found = set()
        for slot in by_val.get(name, []):
            ti = slot - 8
            for q in by_val.get(ti, []):
                top = struct.unpack_from("<q", self.data, self.va2off(q - 8))[0] if self.va2off(q - 8) else None
                if top == 0 and self.in_text(self.rel.get(q + 8, 0)):
                    found.add(q + 8)
        return found.pop() if len(found) == 1 else None


def locate(path):
    lib = Lib(path)
    res = lib.xref_funcs(ROUTE_STRINGS)
    vt = lib.vtable(FACTORY)
    res["create_slot"] = vt + 16 if vt and all(lib.in_text(lib.rel.get(vt + 8 * i, 0)) for i in range(3)) else None
    res["clipper_vt"] = lib.vtable(CLIPPER)
    return res


if __name__ == "__main__":
    for k, v in locate(sys.argv[1]).items():
        print(f"{k:12} {v:#x}" if v else f"{k:12} НЕ НАЙДЕНО")
