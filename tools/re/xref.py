# Найти места в .text, ссылающиеся (ADRP+ADD) на заданные строки.
import sys, numpy as np
from elftools.elf.elffile import ELFFile
so = sys.argv[1]; needles = [s.encode() for s in sys.argv[2:]]
f = open(so, 'rb'); elf = ELFFile(f); data = open(so, 'rb').read()
def off2va(off):
    for seg in elf.iter_segments():
        if seg['p_type'] == 'PT_LOAD' and seg['p_offset'] <= off < seg['p_offset'] + seg['p_filesz']:
            return off - seg['p_offset'] + seg['p_vaddr']
text = elf.get_section_by_name('.text')
toff, tva, tsz = text['sh_offset'], text['sh_addr'], text['sh_size']
w = np.frombuffer(data, dtype='<u4', count=tsz // 4, offset=toff)
pcs = tva + np.arange(len(w), dtype=np.int64) * 4
isadrp = (w & 0x9F000000) == 0x90000000
idx = np.nonzero(isadrp)[0]
ww = w[idx].astype(np.int64)
immlo = (ww >> 29) & 3; immhi = (ww >> 5) & 0x7FFFF
imm = (immhi << 2) | immlo
imm = np.where(imm & (1 << 20), imm - (1 << 21), imm)
page = (pcs[idx] & ~0xFFF) + (imm << 12)
rd = ww & 31
for nd in needles:
    pos = data.find(nd)
    while pos >= 0 and data[pos-1:pos] not in (b'\0',):  # начало строки
        pos = data.find(nd, pos + 1)
    if pos < 0: print('not found', nd); continue
    va = off2va(pos); tpage = va & ~0xFFF; lo = va & 0xFFF
    hits = []
    for j in np.nonzero(page == tpage)[0]:
        i = idx[j]; r = rd[j]
        for k in range(1, 6):  # ADD Xd, Xr, #lo в нескольких следующих инструкциях
            if i + k >= len(w): break
            a = int(w[i + k])
            if (a & 0xFF800000) == 0x91000000 and ((a >> 5) & 31) == r and ((a >> 10) & 0xFFF) == lo:
                hits.append(int(pcs[i])); break
    print(nd[:70], hex(va), [hex(h) for h in hits[:10]])
