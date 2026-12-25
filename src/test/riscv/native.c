// Compile twice with identical flags, adding -DRV32_NO_JIT for the baseline.
#include "../../main/resources/semiconductor/rv32.c"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

static uint8_t ram[1 << 20], touched[16] = {1};
static Cpu cpu;
static void reset(const u32 *program, size_t bytes, u32 base) {
    cpu = (Cpu){.size = sizeof ram, .pages = 16, .used = 1, .pc = base, .base = base, .mode = 3, .system = !!base};
    memset(ram, 0, sizeof ram);
    memcpy(ram, program, bytes);
}

static void check(u32 base) {
    // addi x1,x1,1; sw x1,0(x2); bne x1,x3,-8; ecall
    u32 loop[] = {0x00108093, 0x00112023, 0xfe309ce3, 0x73};
    reset(loop, sizeof loop, base);
    cpu.x[2] = base + 256;
    cpu.x[3] = 10001;
    assert(rv32_run(&cpu, ram, touched, 30004, 1000000000) == (base ? 30004 : 30003));
    u32 value;
    memcpy(&value, ram + 256, 4);
    assert(value == 10001 && cpu.x[1] == value);
    if (base) assert(cpu.mepc == base + 12 && cpu.mcause == 11 && cpu.mtime == 50000);
    else assert(cpu.stop == ECALL && cpu.pc == 12);
#ifdef RV32_JIT
    Trace t = {.count = 3, .start = base};
    memcpy(t.words, loop, 12);
    t.block = translate(&t);
    assert(t.block);
    t.hits = 512;
    Trace cache[SLOTS] = {t};
    cpu.x[2] = base + 4;
    assert(!dispatch(cache, &cpu, ram, touched, base, base + 8, 100));
    cpu.x[2] = base + 256;
    ram[2] ^= 1;
    assert(!dispatch(cache, &cpu, ram, touched, base, base + 8, 100));
    munmap((void *)t.block, CODE_BYTES);
#endif
}

static int compare(const void *a, const void *b) { return *(const int *)a - *(const int *)b; }
int main(void) {
    check(0);
    check(0x80000000);
    // loop.s, starting after the initial li.
    u32 loop[] = {0x00d09113,0x0020c0b3,0x0110d113,0x0020c0b3,0x00509113,0x0020c0b3,0x10102023,0xfe5ff06f};
    reset(loop, sizeof loop, 0);
    u32 expected = cpu.x[1] = 1;
    int samples[11];
    for (int i = -10; i < 11; i++) {
        int n = rv32_run(&cpu, ram, touched, INT32_MAX, 40000000);
        assert(n > 0 && !(n % 8) && !cpu.pc && !cpu.stop);
        for (int j = 0; j < n / 8; j++) {
            expected ^= expected << 13;
            expected ^= expected >> 17;
            expected ^= expected << 5;
        }
        assert(cpu.x[1] == expected && !memcmp(ram + 256, &expected, 4));
        if (i >= 0) samples[i] = n;
    }
    qsort(samples, 11, sizeof(int), compare);
#ifdef RV32_JIT
    printf("C JIT");
#else
    printf("C interpreter");
#endif
    printf(" median %d instructions/40ms\n", samples[5]);
}
