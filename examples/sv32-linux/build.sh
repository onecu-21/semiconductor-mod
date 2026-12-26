#!/bin/sh
# Builds the programs in net/ that are written in C. Needs clang and lld.
set -e
cd "$(dirname "$0")"
for name in curl nginx mitm; do
    clang --target=riscv32-unknown-elf -march=rv32ima -mabi=ilp32 -Os -ffreestanding -fno-builtin -Wall -Wextra \
        -nostdlib -static -fuse-ld=lld -Wl,-s,--build-id=none $name.c -o net/$name
done
