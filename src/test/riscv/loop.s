.text
.globl _start
_start:
  li x1, 1
loop:
  slli x2,x1,13
  xor x1,x1,x2
  srli x2,x1,17
  xor x1,x1,x2
  slli x2,x1,5
  xor x1,x1,x2
  sw x1,256(zero)
  j loop
