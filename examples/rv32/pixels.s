# Bare-metal RV32IM. Each pixel is 0x00RRGGBB at 0xc0000 + 4*(256*y+x).
.text
.globl _start
_start:
    li s0, 0xc0000
    li s1, 0x100000
    mv t0, s0
    li t1, 0
paint:
    andi t2, t1, 255
    slli t2, t2, 16
    srli t3, t1, 8
    slli t3, t3, 8
    or t2, t2, t3
    ori t2, t2, 85
    sw t2, 0(t0)
    addi t0, t0, 4
    addi t1, t1, 1
    bne t0, s1, paint
poll:
    lw t0, -8(s0)     # gpio_in
    lw t1, -16(s0)    # keys 0..31
    andi t1, t1, 1    # A inverts the signal
    neg t1, t1
    xor t0, t0, t1
    andi t0, t0, 15
    sw t0, -4(s0)     # gpio_out
    j poll
