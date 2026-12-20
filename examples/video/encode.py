#!/usr/bin/env python3
"""Turns a video file into a ROM image for the player chips. Needs ffmpeg.

usage: encode.py [--hd] VIDEO [OUTPUT [PICTURES]]

PICTURES receives the shade of every pixel as the player will show it.

Without --hd: 128x96 black and white, up to 1 MiB, for player/.
With --hd: 256x192 in eight shades, up to 4 MiB, for player-hd/. Only what
changed since the frame before is stored.
"""
import os
import re
import subprocess
import sys

FPS = 10
hd = "--hd" in sys.argv
args = [a for a in sys.argv[1:] if a != "--hd"]
source = args[0]
output = args[1] if len(args) > 1 else os.path.join(os.path.dirname(__file__), "rom", "video.bin")
width, height = (256, 192) if hd else (128, 96)
limit = 1 << (22 if hd else 20)  # the player's address bits
shades = 8 if hd else 2
bits = 8 - shades.bit_length() + 1  # a byte is a shade above a run length
scale = (f"fps={FPS},scale={width}:{height}:force_original_aspect_ratio=decrease:flags=lanczos,"
         f"pad={width}:{height}:(ow-iw)/2:(oh-ih)/2,format=gray")
if hd:
    scale = "hqdn3d=4," + scale  # film grain would break up the runs
ffmpeg = subprocess.Popen(["ffmpeg", "-v", "error", "-i", source, "-vf", scale, "-f", "rawvideo", "-"],
                          stdout=subprocess.PIPE)
levels = bytes((v * (shades - 1) + 127) // 255 for v in range(256))
longest = (1 << bits) - 1
runs = re.compile(b"|".join(b"\\x%02x{1,%d}" % (v, longest) for v in range(shades)))

# Operations of the HD stream; every other byte has a length and draws.
END, FRAME_END, SKIP = 0x00, 0x20, 0x40
KEY_FRAMES = 100  # a whole picture now and then, for a screen that was cleared
STEP = 255 / (shades - 1)
# A pixel keeps its shade until the film is clearly elsewhere, or grain would
# change thousands of them every frame.
HOLD = STEP * 0.72


def draw(pixels):
    return bytes(run[0][0] << bits | len(run[0]) for run in runs.finditer(pixels))


def settle(frame, shown):
    """The shades to show: the previous ones wherever they are still close."""
    near = [bytes(abs(v - level * STEP) <= HOLD for v in range(256)) for level in range(shades)]
    return bytes(old if near[old][v] else levels[v] for v, old in zip(frame, shown))


def changes(now, shown):
    """Draws what differs and skips the rest; short equal stretches are drawn."""
    differ = bytes(a != b for a, b in zip(now, shown))
    out = bytearray()
    done = 0
    for match in re.finditer(rb"\x01+(?:\x00{1,6}\x01+)*", differ):
        gap = match.start() - done
        if gap > 6:
            out += bytes((SKIP, gap & 255, gap >> 8))
        else:
            out += draw(now[done:match.start()])
        out += draw(now[match.start():match.end()])
        done = match.end()
    return bytes(out)


rom = bytearray()
pictures = open(args[2], "wb") if len(args) > 2 else None
shown = None
frames = 0
while len(frame := ffmpeg.stdout.read(width * height)) == width * height:
    if not hd:
        now = frame.translate(levels)
        coded = draw(now)
    elif frames % KEY_FRAMES == 0:
        now = frame.translate(levels)
        coded = draw(now) + bytes((FRAME_END,))
    else:
        now = settle(frame, shown)
        coded = changes(now, shown) + bytes((FRAME_END,))
    if len(rom) + len(coded) + 1 > limit:
        print(f"cut after {frames / FPS:.0f} s: the ROM is full", file=sys.stderr)
        ffmpeg.kill()
        break
    rom += coded
    shown = now
    if pictures:
        pictures.write(now)
    frames += 1
ffmpeg.wait()
if not frames:
    sys.exit("no frames; is this a video file?")
rom.append(END)
with open(output, "wb") as out:
    out.write(rom)
print(f"{output}: {frames} frames ({frames / FPS:.0f} s), {len(rom)} bytes")
