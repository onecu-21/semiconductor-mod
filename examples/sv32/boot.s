# Direct S-mode entry at 0x80000000. The first page holds this program.
.text
.globl _start
_start:
    li t0, 0x80001000          # root
    li t1, 0x2000000f          # identity map first 4 MiB of DRAM, RWX
    addi t2, t0, 1024
    sw t1, 1024(t2)
    li t1, 0x04000007          # identity map UART, RW
    sw t1, 256(t0)
    li t1, 0x20000801          # second-level table at 0x80002000
    sw t1, 1024(t0)
    li t1, 0x20000c07          # VA 0x40000000 -> PA 0x80003000
    li t2, 0x80002000
    sw t1, 0(t2)
    li t0, 0x80080001
    csrw satp, t0
    sfence.vma
    li s0, 0x10000000
    li s1, 0x40000000
    addi s2, s1, 256           # 256-byte scratchpad in the mapped page
    li s3, 0                   # write cursor
    la t0, hello
print:
    lbu t1, 0(t0)
    beqz t1, echo
    sw t1, 0(s1)
    lw t2, 0(s1)
    sb t2, 0(s0)
    addi t0, t0, 1
    j print
echo:
    lbu t1, 5(s0)
    andi t1, t1, 1
    beqz t1, echo
    lbu t1, 0(s0)
    li t2, 13                  # Enter recalls the saved line
    beq t1, t2, recall
    li t2, 8                   # Backspace
    beq t1, t2, erase
    li t2, 127
    beq t1, t2, erase
    li t2, 12                  # Ctrl+L clears the line
    beq t1, t2, clear
    li t2, 255
    beq s3, t2, echo
    add t0, s2, s3
    sb t1, 0(t0)
    sb zero, 1(t0)
    addi s3, s3, 1
    sw t1, 0(s1)
    lw t2, 0(s1)
    sb t2, 0(s0)
    j echo
erase:
    beqz s3, echo
    addi s3, s3, -1
    add t0, s2, s3
    sb zero, 0(t0)
    la t0, back
    j print
clear:
    sb zero, 0(s2)
    la t0, prompt
    li s3, 0
    j print
recall:
    li t0, 13
    sb t0, 0(s0)
    li t0, 10
    sb t0, 0(s0)
    mv t0, s2
    li s3, 0
read:
    lbu t1, 0(t0)
    beqz t1, done
    sb t1, 0(s0)
    addi t0, t0, 1
    j read
done:
    la t0, prompt
    j print
back:
    .asciz "\b \b"
prompt:
    .asciz "\r\n> "
hello:
    .asciz "Sv32 DRAM ready\r\n> "
