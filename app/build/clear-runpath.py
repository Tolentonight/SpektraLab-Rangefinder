#!/usr/bin/env python3
"""Blank Termux RUNPATH/RPATH strings in place in ELF shared libraries.

build-fotu.sh links Fotufilm libraries on a Termux host, so their RUNPATH
points at /data/data/com.termux/files/usr/lib. On a phone that path belongs
to a different uid (and to an app that may not exist at all); leaving it in
makes the loader try a directory it must not read. This script blanks the
string in place: the replacement is the same length, so no offset moves.

The file is missing from the upstream repository (it is not in
SAINTTaiYi/SpektraLab-Android's app/build/ either) and exists only on the
author's build machine. This is a clean-room reimplementation from
build-fotu.sh's own comments and the readelf check that follows it: blank
any RUNPATH/RPATH string containing 'com.termux', leave everything else
(including a legitimate $ORIGIN entry) untouched.

Usage: python3 clear-runpath.py <lib.so> [<lib.so> ...]
Exits 0 when there is nothing to blank. Fails loudly on unreadable files,
non-ELF input, a non-64-bit or big-endian file, or a truncated dynamic
section.
"""

import struct
import sys

DT_NULL = 0
DT_STRTAB = 5
DT_RPATH = 15
DT_RUNPATH = 29
PT_LOAD = 1
PT_DYNAMIC = 2


def fail(msg):
    print(f"clear-runpath: ERROR: {msg}", file=sys.stderr)
    sys.exit(1)


def u16(b, o):
    return struct.unpack_from("<H", b, o)[0]


def u32(b, o):
    return struct.unpack_from("<I", b, o)[0]


def u64(b, o):
    return struct.unpack_from("<Q", b, o)[0]


def i64(b, o):
    return struct.unpack_from("<q", b, o)[0]


def blank_termux_runpaths(path):
    with open(path, "r+b") as f:
        data = bytearray(f.read())

    if len(data) < 64 or data[:4] != b"\x7fELF":
        fail(f"{path}: not an ELF file")
    if data[4] != 2:
        fail(f"{path}: only 64-bit ELF is supported")
    if data[5] != 1:
        fail(f"{path}: only little-endian ELF is supported")

    e_phoff = u64(data, 32)
    e_phentsize = u16(data, 54)
    e_phnum = u16(data, 56)
    if e_phoff == 0 or e_phnum == 0 or e_phentsize < 56:
        fail(f"{path}: no program headers")

    loads = []  # (vaddr, offset, filesz)
    dynamic = None  # (offset, filesz)
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if off + 56 > len(data):
            fail(f"{path}: truncated program headers")
        p_type = u32(data, off)
        p_offset = u64(data, off + 8)
        p_vaddr = u64(data, off + 16)
        p_filesz = u64(data, off + 32)
        if p_type == PT_LOAD:
            loads.append((p_vaddr, p_offset, p_filesz))
        elif p_type == PT_DYNAMIC:
            dynamic = (p_offset, p_filesz)

    if dynamic is None:
        return 0

    def vaddr_to_offset(vaddr):
        for seg_vaddr, seg_off, seg_filesz in loads:
            if seg_vaddr <= vaddr < seg_vaddr + seg_filesz:
                return seg_off + (vaddr - seg_vaddr)
        fail(f"{path}: address {vaddr:#x} is not in any loaded segment")

    dyn_off, dyn_filesz = dynamic
    if dyn_off + dyn_filesz > len(data):
        fail(f"{path}: truncated dynamic section")

    strtab_off = None
    path_entries = []  # (d_tag, string file offset, string length)
    for i in range(dyn_filesz // 16):
        off = dyn_off + i * 16
        d_tag = i64(data, off)
        d_val = u64(data, off + 8)
        if d_tag == DT_NULL:
            break
        if d_tag == DT_STRTAB:
            strtab_off = vaddr_to_offset(d_val)
        elif d_tag in (DT_RPATH, DT_RUNPATH):
            path_entries.append(d_val)

    if strtab_off is None:
        fail(f"{path}: dynamic section has no string table")

    blanked = 0
    for d_val in path_entries:
        s_off = strtab_off + d_val
        if s_off >= len(data):
            fail(f"{path}: RUNPATH/RPATH string offset out of bounds")
        end = data.index(b"\x00", s_off)
        value = bytes(data[s_off:end])
        if b"com.termux" in value:
            data[s_off:end] = b"\x00" * (end - s_off)
            blanked += 1

    if blanked:
        with open(path, "wb") as f:
            f.write(data)
    return blanked


def main(argv):
    if len(argv) < 2:
        fail("usage: clear-runpath.py <lib.so> [...]")
    total = 0
    for path in argv[1:]:
        try:
            total += blank_termux_runpaths(path)
        except OSError as e:
            fail(f"cannot open {path}: {e}")
    if total:
        print(f"clear-runpath: blanked {total} Termux RUNPATH/RPATH string(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
