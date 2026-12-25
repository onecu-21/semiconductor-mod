#!/bin/sh
# Builds doom.bin. RISCV_PREFIX names a bare-metal GCC with newlib and an rv32im/ilp32 multilib.
set -e
cd "$(dirname "$0")"
prefix=${RISCV_PREFIX:-riscv-none-elf-}
commit=$(cat doomgeneric.commit)
if [ ! -d doomgeneric ]; then
    git clone -q https://github.com/ozkl/doomgeneric.git
    git -C doomgeneric checkout -q "$commit"
fi
src=doomgeneric/doomgeneric
files=""
for o in $(sed -n 's/^SRC_DOOM = //p' $src/Makefile); do
    [ "$o" = doomgeneric_xlib.o ] || files="$files $src/${o%.o}.c"
done
"${prefix}gcc" -march=rv32im -mabi=ilp32 -mstrict-align -O2 -ffunction-sections -fdata-sections -w \
    -DDOOMGENERIC_RESX=320 -DDOOMGENERIC_RESY=200 -I$src \
    -nostartfiles -Wl,--gc-sections -T link.ld start.s port.c $files -o doom.elf
"${prefix}objcopy" -O binary doom.elf doom.bin
echo "built doom.bin; put doom1.wad here and run chipc build"
