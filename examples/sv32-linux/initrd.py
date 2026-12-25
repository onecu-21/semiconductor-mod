"""Filter the rv32emu Buildroot newc archive without extracting device files."""
import pathlib
import sys

archive = pathlib.Path(sys.argv[1]).read_bytes()
keep = {"lib32", "dev", "dev/console", "dev/null", "bin", "lib", "usr", "usr/bin", "sbin",
        "usr/sbin", "proc", "sys", "tmp", "lib/libc.so.6", "lib/libresolv.so.2",
        "lib/ld-linux-riscv32-ilp32.so.1", "TRAILER!!!"}
init = pathlib.Path(__file__).with_name("init").read_bytes()
pos = 0
with open(sys.argv[2], "wb") as out:
    while True:
        header = archive[pos:pos + 110]
        if header[:6] != b"070701":
            raise ValueError("expected a newc archive")
        size = int(header[54:62], 16)
        length = int(header[94:102], 16)
        name = archive[pos + 110:pos + 110 + length - 1].decode()
        start = (pos + 110 + length + 3) & ~3
        end = (start + size + 3) & ~3
        if end > len(archive) or not length:
            raise ValueError("truncated newc entry")
        if name == "init":
            out.write(header[:54] + f"{len(init):08x}".encode() + archive[pos + 62:start])
            out.write(init + bytes(-len(init) % 4))
        elif name in keep or name == "bin/busybox" or (size <= 32 and archive[start:start + size].endswith(b"busybox")):
            out.write(archive[pos:end])
        if name == "TRAILER!!!":
            break
        pos = end
