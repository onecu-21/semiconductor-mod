#!/usr/bin/env bash
# Run from the repo root. RTL_DIR optionally points to local, pinned upstream checkouts.
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
src=src/test/riscv
gson=${GSON_JAR:-$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/com.google.code.gson/gson" -name 'gson-*.jar' | sort -V | tail -1)}
javac -cp "$gson" -d "$tmp" src/main/java/com/semiconductor/sim/*.java "$src/RiscvBenchmark.java"
clang --target=riscv32-unknown-elf -march=rv32i -nostdlib -Wl,-Ttext=0 -Wl,--oformat=binary "$src/loop.s" -o "$tmp/loop.bin"
python3 - "$tmp/loop.bin" "$src/bench.v" <<'PY'
import pathlib, re, struct, sys
rom = re.findall(r"pc == (\d+) \? 32'h(\w+)", pathlib.Path(sys.argv[2]).read_text())
assert [int(address) for address, _ in rom] == list(range(len(rom)))
assert pathlib.Path(sys.argv[1]).read_bytes() == b''.join(struct.pack('<I', int(value,16)) for _,value in rom)
PY
nets=()
synthesize() {
    local name=$1 rtl=$2 defines=$3 passes=$4
    yosys -q -p "read_verilog -sv $defines \"$rtl\" $src/bench.v; hierarchy -check -top bench; proc; flatten; tribuf; opt -nodffe -nosdff; memory_collect; clean; $passes check -assert; write_json $tmp/$name.json"
    nets+=("$tmp/$name.json")
}
if [[ -n ${RTL_DIR:-} ]]; then
    synthesize pico0 "$RTL_DIR/picorv32/picorv32.v" '-DPICO -DBARREL=0' ''
    synthesize pico1 "$RTL_DIR/picorv32/picorv32.v" '-DPICO -DBARREL=1' ''
    synthesize VexRiscv_Min "$RTL_DIR/pythondata-cpu-vexriscv/pythondata_cpu_vexriscv/verilog/VexRiscv_Min.v" '' ''
    if [[ -f "$RTL_DIR/VexiiRiscv/VexiiRiscv.v" ]]; then
        synthesize VexiiRiscv "$RTL_DIR/VexiiRiscv/VexiiRiscv.v" '-DVEXII' 'splitcells; memory_map; opt -nodffe -nosdff; clean;'
    fi
fi
java --enable-native-access=ALL-UNNAMED -Dsemiconductor.aot=true -cp "$tmp:$gson" RiscvBenchmark "$tmp/loop.bin" "${nets[@]}"
