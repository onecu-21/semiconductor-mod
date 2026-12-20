# Chip design guide

For AI coding agents (Codex, Claude Code) and people designing a chip for the
semiconductor mod. Read all of it before writing Verilog.

## Workflow

```sh
chipc new myc           # creates myc/chip.toml and myc/src/myc.v
chipc build myc         # synthesizes and writes myc/myc.chip
```

Run `chipc build` after every change and fix what it reports. It checks that the
design synthesizes and that the pins fit. It does **not** report size or speed:
the game shows those when the player opens the `.chip` in the Chip Design
Terminal. There is no simulator outside the game, so ask the player what they see.

When you hand over, tell the player which pin goes to which workbench face, and
what to put there (redstone, display, keyboard, another chip).

## chip.toml

```toml
name = "myc"             # also the default top module
# top = "myc"
process = "28nm"         # 180nm, 90nm, 65nm, 28nm, 7nm, 3nm
package = "QFP64"        # DIP8, DIP40, QFP64, QFP144, BGA256
clock = "clk"            # omit for a purely combinational chip
# cycles = 30000         # run at exactly this many cycles per tick, if fast enough
# sources = ["src/**/*.v", "src/**/*.sv"]

[pins]                   # every port of the top module, and nothing else
clk = 1
rst = 2
out = "10..13"           # one package pin per bit, least significant first
```

Unknown keys are errors. A package pin may be used once.

| Package | Pins | Speed factor |
| --- | --- | --- |
| DIP8 | 8 | 70% |
| DIP40 | 40 | 80% |
| QFP64 | 64 | 90% |
| QFP144 | 144 | 95% |
| BGA256 | 256 | 100% |

## Verilog limits

- One clock, rising edge only. No derived or gated clocks; use enables.
- No `inout`, latches or combinational loops.
- Ports and signals are at most 64 bits.
- Memories: at most 8 Mbit in total. A ROM chip holds larger read-only data.
- At most 20,000 word-level cells per chip and per board.
- `#delay`, `$display` and testbenches mean nothing. `$readmemh` cannot read
  files: only the Verilog sources are passed to synthesis.
- Give registers initial values (`reg [7:0] x = 0;`). A keyboard or redstone
  cannot be relied on to send a reset.

## Speed

One game tick is 1/20 s.

```
cycles per tick = process speed × package factor ÷ logic depth
```

| Process | Speed | Most cycles per tick |
| --- | --- | --- |
| 180nm | 20,000 | 10,000 |
| 90nm | 45,000 | 10,000 |
| 65nm | 70,000 | 10,000 |
| 28nm | 160,000 | 10,000 |
| 7nm | 400,000 | 10,000 |
| 3nm | 4,000,000 | 1,000,000 |

Logic depth is the longest path between registers: 1 for bitwise logic, about
`2 + log2(width)` for add, subtract and compare, `4 + 2 log2(width)` for
multiply, `3 × width` for divide (avoid it), 4 for a memory read, more for wide
multiplexers. Shorten long paths by adding a register stage.

A board uses its **slowest** chip's number for all of them, ROM chips included,
and runs fewer cycles if a tick would need over 40 ms of CPU. To keep time by
counting, set `cycles` and count `cycles × 20` per second.

## Connecting to the world

Each of the six workbench faces takes one connector.

| Connect to | Port | Meaning |
| --- | --- | --- |
| redstone in | 1 or 4 bits of an input | any power is 1, or strength 0–15 |
| redstone out | 1 or 4 bits of an output | a 1 emits 15, or strength 0–15 |
| display | `output [34:0]` | `{we, y[4:0], x[4:0], r[7:0], g[7:0], b[7:0]}` |
| display | `output [40:0]` | `{we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}` |
| keyboard | `input [8:0]` | `{down, character}` of the latest key; arrows 0x80–0x83 |
| keyboard | `input [63:0]` | one bit per key, see below |

Key bits: 0–25 A–Z, 26–35 digits 0–9, 36 space, 37 enter, 38 backspace, 39 up,
40 down, 41 left, 42 right, 43 shift, 44 ctrl, 45 tab, 46 comma, 47 period,
48 minus.

**Display.** Every clock cycle with `we` = 1 writes one pixel; (0, 0) is the top
left and the picture stays until overwritten. The 35-bit form is 32×32 and is
scaled to fill the panel. The 41-bit form draws single pixels on a panel, 32 per
block, up to 256×256. It does not fit a DIP40. Redraw only what changed, and
scan the whole screen in the background so that a newly joined panel fills in.
Keys are held levels: act on a change, or at a slow tick, not on every cycle.

## ROM chips

A table of bytes (up to 8 MiB) without Verilog, clock or `sources`:

```toml
name = "data"
process = "3nm"          # so that it does not slow the board down
package = "BGA256"

[rom]
file = "data.bin"

[pins]
addr = "1..20"           # enough bits to address the whole file
data = "21..28"
```

The player wires `addr` and `data` to another chip on the same board.

## A small complete example

A dot moved by the arrow keys on a 32×32 display. `package = "QFP144"`, pins
`clk = 1`, `keys = "2..65"`, `screen = "66..100"`.

```verilog
module dot(input clk, input [63:0] keys, output [34:0] screen);
    reg [13:0] slow = 0;            // moves every 16384 cycles
    reg [4:0] px = 16, py = 16;
    reg [9:0] scan = 0;             // redraws the whole screen all the time

    always @(posedge clk) begin
        slow <= slow + 14'd1;
        scan <= scan + 10'd1;
        if (&slow) begin
            if (keys[39] && py != 0) py <= py - 5'd1;
            if (keys[40] && py != 31) py <= py + 5'd1;
            if (keys[41] && px != 0) px <= px - 5'd1;
            if (keys[42] && px != 31) px <= px + 5'd1;
        end
    end

    wire here = scan == {py, px};
    assign screen = {1'b1, scan, here ? 24'hffffff : 24'h000000};
endmodule
```

More examples are in [examples](examples).
