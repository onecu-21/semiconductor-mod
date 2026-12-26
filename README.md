# Semiconductor

[한국어](README.ko-KR.md)

A Fabric mod where you design chips in Verilog and run them inside Minecraft.
Yosys synthesizes your code, and the resulting netlist decides how the chip
behaves, how big it is, how fast it runs and what it costs.

- Minecraft 26.4.x (developed on 26.4.1), Fabric Loader 0.20.1+, Fabric API, Java 25

## Install

**Mod** (players, and the server if there is one):

1. Run Minecraft 26.4.1 once from the official launcher.
2. Install Fabric for 26.4.1 with the [Fabric installer](https://fabricmc.net/use/installer/).
3. Put [Fabric API](https://modrinth.com/mod/fabric-api) and `semiconductor-<version>.jar` from
   [Releases](https://github.com/onecu-21/semiconductor-mod/releases) into your `mods` folder.

| OS | Fabric installer | `mods` |
| --- | --- | --- |
| Windows | `.exe` | `%APPDATA%\.minecraft\mods` |
| macOS | `.jar` (needs Java) | `~/Library/Application Support/minecraft/mods` |
| Linux | `java -jar fabric-installer-*.jar` | `~/.minecraft/mods` |

**Build tool** (only needed by whoever designs chips). `chipc` is a single
executable with Yosys built in; no Node.js, Python or Yosys install is needed.

```sh
# Linux (x86_64, ARM64), macOS (Apple Silicon)
curl -fsSL https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/install.sh | sh
```

```bat
rem Windows (cmd)
curl -fsSLo install.cmd https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/install.cmd && install.cmd
```

The Windows script installs into `%USERPROFILE%\chipc` and adds it to your PATH.
In PowerShell write `curl.exe` instead of `curl`, and start the script with `.\install.cmd`.

```sh
# Intel Mac (build from source; needs Rust)
git clone https://github.com/onecu-21/semiconductor-mod
cd semiconductor-mod && cargo install --path tool
```

## Design guide: ask Codex or Claude Code

You do not need to know Verilog. Open [Codex](https://openai.com/codex/) or
[Claude Code](https://claude.com/claude-code) in an empty folder, with `chipc`
installed, and paste:

```text
Read https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/DESIGN.md
and make me a chip for the Minecraft semiconductor mod that does: <what you want>.
Build it with chipc, then tell me how to connect it in the game.
```

The rules it follows are in [DESIGN.md](DESIGN.md).

## From Verilog to redstone

```sh
chipc new counter
chipc build counter        # writes counter/counter.chip
```

1. Craft a **Chip Design Terminal**, use it, choose **Open file…** and pick the
   `.chip` file. In survival the chip costs redstone dust. **Reload** sends the
   same file again after you rebuild it.
2. Craft a **PCB Workbench** and use it. Drag chips from the list into slots,
   drag from pin to pin to wire them, and drag from a pin to a face (Down, Up,
   North, South, West, East) to connect it to the world.
3. Press **Power on**.

**Cable.** Carries a signal any distance without losing strength, and carries the
picture from a workbench face to every display on it. Everything touching one
run of cable shares one signal, so keep separate lines apart. Redstone dust can
take a signal from a cable but not feed one; use a repeater for that. A run is at
most 512 blocks.

| Craft | Recipe (top to bottom) |
| --- | --- |
| Chip Design Terminal | glass glass glass / iron, redstone block, iron / iron iron iron |
| PCB Workbench | copper, redstone, copper / three planks / plank, empty, plank |

In the editor, right click removes a chip (on its body), a pin's wires (on the
pin) or a face connector. Clicking a connector steps through the bits of a bus.
**Eject board** turns the board into an item that can be installed in another
empty workbench.

## Computer case

Runs a finished board without the workbench.

1. Right-click the case with a board from **Eject board** to put it in.
2. The back has six ports, named after the faces in the editor: Down, Up, North
   in the top row, South, West, East below. Right-click a port, then a device.
   A virtual wire joins them, up to 64 blocks apart, with no cable in between.
   The same two clicks again remove it.
3. The front is the power button.

A port connects to displays, keyboards, consoles, RGB lamps, cables and anything
that gives off redstone, such as a lever. To send redstone to other blocks, connect
the port to a cable next to them. The faces of the case itself carry nothing.

With empty hands, sneak and right-click the front to take the board out, or a port to
remove all its wires. A broken case keeps the board, so it can be carried around;
it has to be wired up and switched on again. Craft it from seven iron ingots around
a copper ingot, with a stone button below the copper.

## Internet

Add a [network chip](examples/nic/README.md) to an [Sv32 Linux](examples/sv32-linux/README.md) computer and
connect its `bus` pin to the `dram` wire. Then join the computers with **LAN cable**: it plugs into a
workbench, or into any side of a case but the front. The network of the world is called MarkNet, and it only
goes where the cable goes. Virtual wires and the redstone cable cannot carry it.

A **router** joins the cables plugged into it and adds names such as `pc3` and the real internet. Without one,
computers on the same cable still reach each other by address. Right-click it to see how many are on.

| | Address | Reaches |
| --- | --- | --- |
| IPv4 | `10.0.0.3` | computers in the world |
| IPv5 | IPv4 and one more byte: `1.1.1.1.1` | the real internet if that byte is 1, the world if it is 0 |
| IPv6 | `fd05::3` | computers in the world |
| IPv7 | IPv6 and one more byte: `2606:4700:4700::1111.1` | as IPv5 |

`http://` is the web in the world, `ehttp://` and `ehttps://` are the real one:

```sh
addr                          # the addresses of this computer
curl http://pc3/              # its neighbour, by name
web ehttp://example.com/      # a real page, as text
ping 1.1.1.1.1
```

Each computer runs `nginx`, a small server of our own with nginx's configuration format. It serves the files in
`/www` and is set up in `/etc/nginx/nginx.conf`.

MarkNet has no encryption yet, only `http://`. Put a computer *between* two runs of cable and start `mitm` on
it to see what goes through, and to change it. `ehttp://` and `ehttps://` are hidden from it.

The real internet is reached from the machine that runs the game. It is on in singleplayer and off on a
dedicated server, where `-Dsemiconductor.internet=true` turns it on for every player, using the server's
connection. `-Dsemiconductor.internet=false` turns it off anywhere. Private addresses, such as those of
your home network, are always refused.

## Display and RGB lamp

**Display** (32×32 pixels, 24-bit color). Put it against a face of the workbench
and connect a 35-bit output to that face:

```verilog
output [34:0] screen   // {we, y[4:0], x[4:0], r[7:0], g[7:0], b[7:0]}
```

A panel has more pixels than these coordinates reach, so a 32×32 chip is scaled
up. To draw every pixel, use a 41-bit output:

```verilog
output [40:0] screen   // {we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}
```

See [examples/bounce](examples/bounce), which redraws only what moved.

Every clock cycle in which `we` is 1 writes one pixel; (0, 0) is the top left.
See [examples/screen](examples/screen) for a moving gradient.

**Panels.** Build a flat wall of displays, then right-click one corner and the
opposite corner with an empty hand. They become one screen, up to 16×16 blocks,
with 32 pixels per block, up to 256×256. Connect the workbench or a cable to any
of them. Right-click the same display twice to split the panel; breaking a
block also splits it.

**RGB Lamp.** Use it to choose red, green and blue (0–255 each). Its brightness
is the redstone signal it receives (0–15); no chip is needed.

| Craft | Recipe (top to bottom) |
| --- | --- |
| Display | iron iron iron / glass, redstone block, glass / iron iron iron |
| RGB Lamp | red dye (middle) / green dye, redstone lamp, blue dye |
| Cable (6) | three copper ingots in a row |
| LAN cable (16) | three copper ingots in a row, blue dye below the middle one |
| Router | copper, nothing, copper / iron, redstone, iron / three iron |

## Keyboard

Right-click a keyboard to type on it (Esc stops). Put it next to a workbench
face, or on a cable there, and drag an input pin to that face:

```verilog
input [63:0] keys    // one bit per key: 0..25 A..Z, 26..35 digits, 36 space,
                     // 37 enter, 38 backspace, 39 up, 40 down, 41 left, 42 right,
                     // 43 shift, 44 ctrl, 45 tab, 46 comma, 47 period, 48 minus
input [8:0]  key     // {down, character} of the latest key; arrows are 0x80..0x83
```

See [examples/keyboard](examples/keyboard). Craft it from three stone buttons
over iron, redstone, iron.

## Console

One block with a keyboard and a 64×32 text screen, for [Linux](examples/linux/README.md)
and [Sv32](examples/sv32/README.md) chips. Put it next to a workbench face, or on a
cable there, and connect the chip's 41-bit `screen` output to that face. Keys go back
over the same connection, so `keys` can stay unconnected. Right-click to use it full
screen; Esc closes it. The text also shows on the front of the block.

It only draws characters. Chips that draw pixels, such as Verilog and Doom chips,
need a display. Craft it from a display and a keyboard.

## Speed

A running board is compiled to JVM code, which is many times faster than
interpreting it.

[Optimization history and native benchmarks (Korean)](optimization.md)

## LLVM JIT for Verilog circuits

On Linux, install matching versions of `llvm-config`, Clang and `libLLVM.so`. Add `-Dsemiconductor.jit=true --enable-native-access=ALL-UNNAMED` to the game JVM, or the server JVM in multiplayer. Tested on Linux x86-64 with JDK 25 and LLVM 19.

Existing Verilog chips work unchanged. A background worker lowers the validated board netlist to C and LLVM IR, then compiles it with LLVM ORC. The JVM runs the circuit during compilation and handles unsupported circuits or failed verification. Enable `-Dsemiconductor.aot=true` as well to race the verified LLVM kernel against the existing GCC and Clang candidates. RV32 processor acceleration uses the separate AOT option.

Compiled machine code is kept in `~/.cache/semiconductor/objects` (up to 256 circuits), so a later game session skips Clang. This covers every supported board, including boards with several chips. A different CPU, compiler or circuit gets a new entry. You can delete the directory at any time.

### Embed LLVM IR at build time

With JDK 25 and LLVM 19, place `chipc-llvm.jar` next to this version of `chipc` or set its path explicitly. The optional flag packages LLVM bitcode as `simulate.bc` alongside `netlist.json`.

```sh
./gradlew chipcLlvm
export CHIPC_LLVM_JAR="$PWD/build/llvm/chipc-llvm.jar"
chipc build examples/counter --llvm
unzip -p examples/counter/counter.chip simulate.bc | llvm-dis -o -
```

With the JVM options above, a single unwired chip can use the verified module if compiling machine code for this CPU fails. The game prefers that machine code because portable bitcode can run slower. A matching compiler receipt in `~/.cache/semiconductor/llvm` skips Clang. Other machines compare the module against locally generated bitcode and use the local result on mismatch. Boards with multiple chips or internal wires compile as a linked circuit. The helper supports one RAM and up to 8,192 slots. Use the normal build for RV32 firmware and standalone ROM or DRAM chips.

## RV32IM processor chips

Run `chipc build examples/rv32` with version 0.10.0 or later of the tool and mod. The [example](examples/rv32) runs a bare-metal RV32IM binary on the PCB with 4-bit GPIO, a 64-bit keyboard input and a 256×256 framebuffer. Wire `screen` directly to a 41-bit display connector. The [Doom example](examples/doom/README.md) builds on it; its instructions are in Korean and that directory is GPL-2.0-or-later. A [Linux chip](examples/linux/README.md) boots a NOMMU kernel to a shell (also in Korean). On Linux with GCC or Clang installed, the JVM option `-Dsemiconductor.aot=true` runs these chips faster.

Build a separate [Sv32 CPU and DRAM](examples/sv32/README.md) and connect their `dram` pins on the PCB. The example firmware stores a line of keyboard input in a virtual page and reads it back. The [Sv32 Linux example](examples/sv32-linux/README.md) boots BusyBox on the same DRAM. Add an [SSD](examples/ssd/README.md) of up to 1 GiB to keep files when the power is off, and a [network chip](#internet) to put it online.

## ROM chips

A chip can be nothing but a table of bytes, up to 8 MiB, with no Verilog:

```toml
name = "video"
process = "28nm"
package = "BGA256"

[rom]
file = "video.bin"

[pins]
addr = "1..20"
data = "21..28"
```

Wire `addr` and `data` to another chip on the board. See
[examples/video](examples/video), a player for run-length coded video, in black and white or in 256×192 with eight shades.

## chip.toml

```toml
name = "counter"
top = "counter"          # top module; defaults to name
process = "28nm"         # 180nm, 90nm, 65nm, 28nm, 7nm, 3nm
package = "DIP40"        # DIP8, DIP40, QFP64, QFP144, BGA256
clock = "clk"            # omit for purely combinational chips
# sources = ["src/**/*.v", "src/**/*.sv"]

[pins]                   # every port of the top module
clk = 1
rst = 2
out = "10..13"           # least significant bit first
```

## Rules of the hardware

**Redstone.** A connector is one bit (any power is 1; a 1 emits 15) or four bits
(signal strength 0–15). Each face has one connector.

**Clock.** Each board has one clock, wired automatically. The number of cycles
per game tick is `speed × package factor ÷ logic depth`, at most 10,000
(200 kHz at 20 TPS); a board uses its slowest chip. A board that needs more than
40 ms of CPU for a tick runs fewer cycles instead of lagging the server.

| Process | µm²/gate | Speed | Redstone per 1000 gates |
| --- | --- | --- | --- |
| 180nm | 10 | 20,000 | 2 |
| 90nm | 4 | 45,000 | 4 |
| 65nm | 2.5 | 70,000 | 6 |
| 28nm | 1 | 160,000 | 12 |
| 7nm | 0.25 | 400,000 | 40 |
| 3nm | 0.12 | 4,000,000 | 100 |

Add `cycles = 30000` to chip.toml to run at exactly that many cycles per tick
(if the chip is that fast), for chips that keep time by counting.

3nm is the only node that runs past 10,000 cycles per tick, up to 1,000,000 (20 MHz). The 40 ms budget below still applies.

| Package | Pins | Redstone | Speed factor |
| --- | --- | --- | --- |
| DIP8 | 8 | 1 | 70% |
| DIP40 | 40 | 2 | 80% |
| QFP64 | 64 | 6 | 90% |
| QFP144 | 144 | 12 | 95% |
| BGA256 | 256 | 32 | 100% |

**Verilog.** Anything Yosys can synthesize, with these limits:

- one clock, rising edge only; no derived or gated clocks
- no `inout`, latches or combinational loops
- signals up to 64 bits; memories up to 8 Mbit in total
- memory reads through a clocked process become a register after the memory
- at most 20,000 word-level cells per chip and per board
- testbench constructs (`#10`, `$display`) have no effect on the chip

## Servers

The server never runs your Verilog tools. It receives the `.chip` file (at most
1 MiB), checks it, computes the specification from the netlist itself and keeps
the design in the world data. Simulation runs on worker threads and exchanges
pin values with the world at tick boundaries. Boards pause when their chunk
unloads and keep their registers and memory across restarts.

## Development

```sh
./gradlew build                 # mod jar in build/libs, unit and server game tests
./gradlew runClientGameTest     # drives the screens and takes screenshots
cargo build --release --manifest-path tool/Cargo.toml
src/test/build-chips.sh         # rebuild the test chips
```

Not implemented yet: the Foundry mode, packaging processes you perform in the
world, advanced packaging, and the performance work needed to run something
like Doom.

## License

[WTFPL](LICENSE), except [`examples/doom`](examples/doom), which is
[GPL-2.0-or-later](examples/doom/LICENSE). The `chipc` binary embeds [Yosys](https://github.com/YosysHQ/yosys)
(ISC) as built by [YoWASP](https://yowasp.org/).
