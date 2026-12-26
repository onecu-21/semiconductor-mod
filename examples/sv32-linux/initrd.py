"""Filter the rv32emu Buildroot newc archive without extracting device files."""
import pathlib
import sys

archive = pathlib.Path(sys.argv[1]).read_bytes()
keep = {"lib32", "dev", "dev/console", "dev/null", "bin", "lib", "usr", "usr/bin", "sbin",
        "usr/sbin", "proc", "sys", "tmp", "lib/libc.so.6", "lib/libresolv.so.2",
        "lib/ld-linux-riscv32-ilp32.so.1", "TRAILER!!!"}
here = pathlib.Path(__file__).parent
init = (here / "init").read_bytes()


def entry(name, mode, data=b"", links=1):
    """A newc entry owned by root. Inode 0 is fine, since none of these share data."""
    fields = [0, mode, 0, 0, links, 0, len(data), 0, 0, 0, 0, len(name) + 1, 0]
    head = b"070701" + b"".join(b"%08x" % f for f in fields) + name.encode() + b"\0"
    return head + bytes(-len(head) % 4) + data + bytes(-len(data) % 4)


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
        if name == "TRAILER!!!":
            out.write(entry("net", 0o40755, links=2))
            for file in sorted((here / "net").iterdir()):
                out.write(entry("net/" + file.name, 0o100755, file.read_bytes()))
        if name == "init":
            out.write(header[:54] + f"{len(init):08x}".encode() + archive[pos + 62:start])
            out.write(init + bytes(-len(init) % 4))
        elif name == "net" or name.startswith("net/"):
            pass  # From an earlier run of this script.
        elif name in keep or name == "bin/busybox" or (size <= 32 and archive[start:start + size].endswith(b"busybox")):
            out.write(archive[pos:end])
        if name == "TRAILER!!!":
            break
        pos = end
