#!/bin/sh
# Rebuilds the test chips with chipc (cargo build --release in tool/ first).
set -e
cd "$(dirname "$0")"
for dir in verilog/*/; do
    name=$(basename "$dir")
    ../../tool/target/release/chipc build "$dir" -o "resources/chips/$name.chip"
done
../../tool/target/release/chipc build ../../examples/rv32 -o resources/chips/rv32.chip
for part in dram sv32; do
    ../../tool/target/release/chipc build "../../examples/$part" -o "resources/chips/$part.chip"
done
