# Exercises what a NOMMU kernel needs, then echoes the serial port. Embedded in LinuxTest.
# clang --target=riscv32-unknown-elf -march=rv32ima_zicsr_zifencei -nostdlib -Wl,-Ttext=0x80000000 -Wl,--oformat=binary linux.s -o linux.bin
.globl _start
_start:
    li s0, 0x10000000
    li s1, 0x11000000
    la t0, handler
    csrw mtvec, t0
    lw t1, 0(a1)            # device tree magic, big endian
    li t2, 0xedfe0dd0
    bne t1, t2, fail
    la s2, word
    li t0, 5
    amoadd.w t1, t0, (s2)   # 7 -> 12
    amomaxu.w t2, t0, (s2)
    lr.w t3, (s2)
    addi t3, t3, 1
    sc.w t4, t3, (s2)       # 13
    sc.w t5, t3, (s2)       # no reservation left
    lw t6, 0(s2)
    li a0, 13
    bne t6, a0, fail
    bnez t4, fail
    beqz t5, fail
    fence.i
    lw t0, 1(s2)            # misaligned: 0x44000000
    li t1, 0x44000000
    bne t0, t1, fail
    la t0, user
    csrw mepc, t0
    csrw mstatus, zero
    mret                    # to user mode
user:
    ecall                   # cause 8, handler returns to machine mode
    .word 0xffffffff        # cause 2
    li a0, 'K'
    sb a0, 0(s0)
    # Like the kernel's idle loop, enable interrupts for only a few instructions.
    li t0, 0x4000
    add t0, t0, s1
    li t1, 120000
    sw t1, 0(t0)
    sw zero, 4(t0)
    li t1, 0x80
    csrw mie, t1
idle:
    wfi
    csrsi mstatus, 8
    csrci mstatus, 8
    beqz s3, idle
    li a0, 'T'
    sb a0, 0(s0)
echo:
    lbu t0, 5(s0)
    andi t0, t0, 1
    beqz t0, sleep
    lbu a0, 0(s0)
    li t1, 'q'
    beq a0, t1, off
    sb a0, 0(s0)
    j echo
sleep:                      # there is no serial interrupt: poll again in 10 ms
    li t0, 0x1100bff8
    lw t1, 0(t0)
    li t2, 10000
    add t1, t1, t2
    li t0, 0x11004000
    sw t1, 0(t0)
    sw zero, 4(t0)
    wfi
    j echo
off:
    li t0, 0x11100000
    li t1, 0x5555
    sw t1, 0(t0)
fail:
    li a0, 'F'
    sb a0, 0(s0)
    j fail
.balign 4
handler:
    csrr t0, mcause
    bltz t0, timer
    addi t0, t0, '0'        # prints 8 then 2
    sb t0, 0(s0)
    csrr t0, mepc
    addi t0, t0, 4
    csrw mepc, t0
    li t0, 0x1800
    csrs mstatus, t0
    mret
timer:
    li s3, 1
    li t0, 0x4000
    add t0, t0, s1
    li t1, -1
    sw t1, 4(t0)
    mret
.balign 4
word: .word 7, 0x44
