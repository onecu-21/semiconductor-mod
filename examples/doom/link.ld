/* Code and initialized data stay below the I/O words at 0xbffe0; bss and heap start at 1 MiB. */
ENTRY(_start)
SECTIONS {
  . = 0;
  .text : { *(.text.start) *(.text .text.*) }
  .rodata : { *(.rodata .rodata.* .srodata .srodata.*) }
  .init_array : { PROVIDE(__init_array_start = .); KEEP(*(SORT(.init_array.*) .init_array)) PROVIDE(__init_array_end = .); }
  .data : { . = ALIGN(4); *(.data .data.*) . = ALIGN(8); PROVIDE(__global_pointer$ = . + 0x800); *(.sdata .sdata.*) }
  ASSERT(. <= 0xbffe0, "image reaches the I/O words")
  . = 0x100000;
  .bss (NOLOAD) : { *(.sbss .sbss.*) *(.bss .bss.*) *(COMMON) . = ALIGN(16); PROVIDE(end = .); }
}
