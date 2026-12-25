// The loop of Rv32.java and Rv32Loop.java in C, instruction for instruction: a state
// saved by one must continue identically in the other. Compiled on the player's machine.
#define _GNU_SOURCE
#include <stdint.h>
#include <string.h>
#include <time.h>
typedef uint32_t u32;
typedef int32_t i32;
typedef uint64_t u64;
typedef int64_t i64;
enum { RUNNING, ECALL, BREAKPOINT, ILLEGAL, FETCH, LOADF, STOREF, MISALIGNED, POWER_OFF };
enum { OUTPUT_BYTES = 8192 };
// Rv32Native.java writes and reads this struct by offset.
typedef struct {
    u64 mtime, mtimecmp, cycle;
    u32 x[32], pc, stop, base, size, system;
    u32 mstatus, mie, mip, mtvec, mscratch, mepc, mcause, mtval, mode, waiting, reservation;
    u32 used, pages, inputs, consumed, outputs;
    uint8_t input[256], output[OUTPUT_BYTES * 2];
} Cpu;
static i64 now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000000000ll + t.tv_nsec; }
static void timer(Cpu *c) { if (c->mtimecmp && c->mtime >= c->mtimecmp) c->mip |= 0x80; else c->mip &= ~0x80u; }
static int interrupting(Cpu *c) { timer(c); return (c->mip & c->mie & 0x80) && (c->mode < 3 || (c->mstatus & 8)); }
static u32 trap(Cpu *c, u32 cause, u32 at, u32 value) {
    c->mcause = cause; c->mepc = at; c->mtval = value;
    c->mstatus = (c->mstatus & ~0x1888u) | (c->mstatus & 8) << 4 | c->mode << 11;
    c->mode = 3; c->waiting = 0; return c->mtvec & ~3u;
}
static u32 rcsr(Cpu *c, u32 n) {
    switch (n) {
    case 0x300: return c->mstatus; case 0x301: return 0x40101101; case 0x304: return c->mie; case 0x305: return c->mtvec;
    case 0x340: return c->mscratch; case 0x341: return c->mepc; case 0x342: return c->mcause; case 0x343: return c->mtval;
    case 0x344: return c->mip; case 0xc00: return c->cycle; case 0xc01: return c->mtime; case 0xc80: return c->cycle >> 32;
    case 0xc81: return c->mtime >> 32; default: return 0; }
}
static void wcsr(Cpu *c, u32 n, u32 v) {
    switch (n) {
    case 0x300: c->mstatus = v; break; case 0x304: c->mie = v; break; case 0x305: c->mtvec = v; break;
    case 0x340: c->mscratch = v; break; case 0x341: c->mepc = v; break; case 0x342: c->mcause = v; break;
    case 0x343: c->mtval = v; break; case 0x344: c->mip = v; break; }
}
static u32 dread(Cpu *c, u32 a) {
    switch (a) {
    case 0x10000000: return c->consumed < c->inputs ? c->input[c->consumed++] : 0;
    case 0x10000005: return (c->consumed < c->inputs) | (c->outputs < OUTPUT_BYTES ? 0x60 : 0);
    case 0x1100bff8: return c->mtime; case 0x1100bffc: return c->mtime >> 32;
    case 0x11004000: return c->mtimecmp; case 0x11004004: return c->mtimecmp >> 32; default: return 0; }
}
static void dwrite(Cpu *c, u32 a, u32 v) {
    switch (a) {
    case 0x10000000: if (c->outputs < OUTPUT_BYTES * 2) c->output[c->outputs++] = v; break;
    case 0x11004000: c->mtimecmp = (c->mtimecmp & ~0xffffffffull) | v; break;
    case 0x11004004: c->mtimecmp = (c->mtimecmp & 0xffffffffull) | (u64)v << 32; break;
    case 0x11100000: if (v == 0x5555 || v == 0x7777) c->stop = POWER_OFF; break; }
}
// RAM is reserved whole, and the kernel backs it on first use. Pages of 64 KiB are counted
// here so that a chip cannot exceed its share and saving can skip the rest.
static inline int touch(Cpu *c, uint8_t *touched, u32 page) {
    if (__builtin_expect(touched[page], 1)) return 1;
    if (c->used == c->pages) return 0;
    c->used++;
    return touched[page] = 1;
}
static inline __attribute__((always_inline)) i32 loop(Cpu *c, uint8_t *ram, uint8_t *touched, i32 limit, i64 deadline, const int system) {
    if (c->stop) return 0;
    u32 ip = c->pc, base = c->base, bytes = c->size, fault = 0, reason = ILLEGAL; i32 retired = 0;
    u32 *r = c->x;
    while (retired < limit) {
        if (!(retired & 255)) {
            if (now() - deadline >= 0) { reason = RUNNING; break; }
            if (system) { c->mtime++; if (interrupting(c)) ip = trap(c, 0x80000007u, ip, 0); }
        }
        u32 at = ip - base;
        if (at >= bytes) { reason = FETCH; break; }
        u32 ins;
        memcpy(&ins, ram + at, 4);
        u32 next = ip + 4, rd = ins >> 7 & 31, f = ins >> 12 & 7;
        u32 a = r[ins >> 15 & 31], b = r[ins >> 20 & 31], imm = (i32)ins >> 20, v = 0;
        switch (ins & 127) {
        case 0x37: v = ins & ~4095u; break;
        case 0x17: v = ip + (ins & ~4095u); break;
        case 0x6f: v = next; next = ip + (((i32)ins >> 31) << 20 | (ins & 0xff000) | (ins >> 9 & 0x800) | (ins >> 20 & 0x7fe)); break;
        case 0x67: if (f) goto stop; v = next; next = (a + imm) & ~1u; break;
        case 0x63: {
            int t;
            switch (f) {
            case 0: t = a == b; break; case 1: t = a != b; break; case 4: t = (i32)a < (i32)b; break;
            case 5: t = (i32)a >= (i32)b; break; case 6: t = a < b; break; case 7: t = a >= b; break; default: goto stop; }
            if (t) next = ip + (((i32)ins >> 31) << 12 | (ins << 4 & 0x800) | (ins >> 20 & 0x7e0) | (rd & 30));
            rd = 0; break; }
        case 0x13:
            if (f == 1 || f == 5) { u32 h = ins >> 25; if (h && !(h == 32 && f == 5)) goto stop; }
            switch (f) {
            case 0: v = a + imm; break; case 1: v = a << (imm & 31); break; case 2: v = (i32)a < (i32)imm; break;
            case 3: v = a < imm; break; case 4: v = a ^ imm; break;
            case 5: v = ins >> 30 ? (u32)((i32)a >> (imm & 31)) : a >> (imm & 31); break;
            case 6: v = a | imm; break; default: v = a & imm; } break;
        case 0x33: {
            u32 h = ins >> 25;
            if (h == 1) switch (f) {
                case 0: v = a * b; break; case 1: v = (u64)((i64)(i32)a * (i32)b) >> 32; break;
                case 2: v = (u64)((i64)(i32)a * (i64)(u64)b) >> 32; break; case 3: v = (u64)a * b >> 32; break;
                case 4: v = !b ? -1u : a == 0x80000000u && b == -1u ? a : (u32)((i32)a / (i32)b); break;
                case 5: v = b ? a / b : -1u; break;
                case 6: v = !b ? a : a == 0x80000000u && b == -1u ? 0 : (u32)((i32)a % (i32)b); break;
                default: v = b ? a % b : a; }
            else {
                if (h && !(h == 32 && (f == 0 || f == 5))) goto stop;
                switch (f) {
                case 0: v = h ? a - b : a + b; break; case 1: v = a << (b & 31); break; case 2: v = (i32)a < (i32)b; break;
                case 3: v = a < b; break; case 4: v = a ^ b; break; case 5: v = h ? (u32)((i32)a >> (b & 31)) : a >> (b & 31); break;
                case 6: v = a | b; break; default: v = a & b; } } break; }
        case 0x03: {
            if (f > 2 && f != 4 && f != 5) goto stop;
            u32 ad = a + imm, w = 1u << (f & 3), o = ad - base;
            if (!system && (ad & (w - 1))) { reason = MISALIGNED; goto stop; }
            if (o >= bytes || o + w > bytes) {
                if (!system || (ad & (w - 1)) || ad < 0x10000000 || ad >= 0x12000000) { reason = LOADF; fault = ad; goto stop; }
                v = dread(c, ad);
                if (f == 0) v = (int8_t)v; else if (f == 1) v = (int16_t)v; else if (f == 4) v &= 255; else if (f == 5) v &= 65535;
                break;
            }
            switch (f) {
            case 0: v = (int8_t)ram[o]; break;
            case 1: { int16_t h; memcpy(&h, ram + o, 2); v = h; break; }
            case 2: memcpy(&v, ram + o, 4); break;
            case 4: v = ram[o]; break;
            default: { uint16_t h; memcpy(&h, ram + o, 2); v = h; } } break; }
        case 0x23: {
            if (f > 2) goto stop;
            u32 ad = a + (((i32)ins >> 25) << 5 | rd), w = 1u << f, o = ad - base;
            if (!system && (ad & (w - 1))) { reason = MISALIGNED; goto stop; }
            if (o >= bytes || o + w > bytes) {
                if (!system || (ad & (w - 1)) || ad < 0x10000000 || ad >= 0x12000000) { reason = STOREF; fault = ad; goto stop; }
                dwrite(c, ad, b); if (c->stop) limit = retired + 1;
            } else {
                if (!touch(c, touched, o >> 16) || (system && !touch(c, touched, (o + w - 1) >> 16))) { reason = STOREF; fault = ad; goto stop; }
                switch (f) { case 0: ram[o] = b; break; case 1: memcpy(ram + o, &b, 2); break; default: memcpy(ram + o, &b, 4); }
                if (ad == 0xbffe8) limit = retired + 1;
            }
            rd = 0; break; }
        case 0x2f: {
            if (!system || f != 2) goto stop;
            u32 op = ins >> 27, o = a - base;
            if ((a & 3) || o >= bytes || !touch(c, touched, o >> 16)) { reason = STOREF; fault = a; goto stop; }
            u32 *p = (u32 *)(ram + o), old = *p; v = old;
            switch (op) {
            case 2: c->reservation = a; break;
            case 3: v = c->reservation != a; if (!v) *p = b; c->reservation = -1u; break;
            case 1: *p = b; break; case 0: *p = old + b; break; case 4: *p = old ^ b; break; case 12: *p = old & b; break;
            case 8: *p = old | b; break; case 16: *p = (i32)old < (i32)b ? old : b; break; case 20: *p = (i32)old > (i32)b ? old : b; break;
            case 24: *p = old < b ? old : b; break; case 28: *p = old > b ? old : b; break; default: goto stop; } break; }
        case 0x0f: if (f && !(system && f == 1)) goto stop; rd = 0; break;
        case 0x73:
            if (system && f) {
                if (f == 4) goto stop;
                u32 n = ins >> 20, o = f > 4 ? ins >> 15 & 31 : a; v = rcsr(c, n);
                if ((f & 3) == 1) wcsr(c, n, o); else if (ins >> 15 & 31) wcsr(c, n, (f & 3) == 2 ? v | o : v & ~o);
                if (interrupting(c)) limit = retired + 1;
                break;
            }
            if (system && ins == 0x30200073) {
                next = c->mepc; u32 p = c->mstatus >> 11 & 3;
                c->mstatus = (c->mstatus & ~0x1888u) | (c->mstatus & 0x80) >> 4 | 0x80; c->mode = p;
                if (interrupting(c)) limit = retired + 1;
                rd = 0; break;
            }
            if (system && ins == 0x10500073) { c->waiting = 1; limit = retired + 1; rd = 0; break; }
            if (ins == 0x73) reason = ECALL; if (ins == 0x100073) reason = BREAKPOINT;
            goto stop;
        default: goto stop;
        }
        if (next & 3) { reason = MISALIGNED; break; }
        r[rd] = v; r[0] = 0;
        ip = next; retired++;
    }
stop:
    if (retired < limit && reason) {
        if (system) {
            static const u32 cause[] = {0, 0, 3, 2, 1, 5, 7, 0};
            ip = trap(c, reason == ECALL ? (c->mode == 3 ? 11 : 8) : cause[reason], ip, fault);
            retired++; // so that a trap loop reaches the limit
        } else c->stop = reason;
    }
    c->cycle += retired;
    c->pc = ip;
    return retired;
}
static __attribute__((noinline)) i32 bare(Cpu *c, uint8_t *m, uint8_t *t, i32 l, i64 d) { return loop(c, m, t, l, d, 0); }
static __attribute__((noinline)) i32 privileged(Cpu *c, uint8_t *m, uint8_t *t, i32 l, i64 d) { return loop(c, m, t, l, d, 1); }
i32 rv32_run(Cpu *c, uint8_t *ram, uint8_t *touched, i32 limit, i64 nanos) {
    i64 deadline = now() + nanos;
    if (!c->system) return bare(c, ram, touched, limit, deadline);
    u64 end = c->mtime + 50000; i32 total = 0;
    while (total < limit && !c->stop) {
        if (c->waiting) {
            timer(c);
            if (!(c->mip & c->mie)) { if (!c->mtimecmp || c->mtimecmp > end || !(c->mie & 0x80)) break; c->mtime = c->mtimecmp; continue; }
            c->waiting = 0;
        }
        total += privileged(c, ram, touched, limit - total, deadline);
        if (now() - deadline >= 0) break;
    }
    if (c->mtime < end) c->mtime = end;
    return total;
}
