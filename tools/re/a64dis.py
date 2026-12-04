import sys
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
from elftools.elf.elffile import ELFFile
so = sys.argv[1]; f = open(so, 'rb'); elf = ELFFile(f)
text = elf.get_section_by_name('.text')
def va2off(va): return va - text['sh_addr'] + text['sh_offset']
md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
for a in sys.argv[2:]:
    va, before, after = [int(x, 0) for x in a.split(':')]
    f.seek(va2off(va - before)); code = f.read(before + after)
    print('----', hex(va))
    for i in md.disasm(code, va - before):
        print(('>> ' if i.address == va else '   ') + f'{i.address:x}: {i.mnemonic} {i.op_str}')
