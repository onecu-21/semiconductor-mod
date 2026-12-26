package com.semiconductor.sim;

/** The interpreter loop of {@link Rv32}. Keep src/main/resources/semiconductor/rv32.c in step with it. */
final class Rv32Loop implements Rv32.Loop {
	private static int multiplyDivide(int f, int a, int b) {
		return switch (f) {
			case 0 -> a * b;
			case 1 -> (int) (((long) a * b) >>> 32);
			case 2 -> (int) (((long) a * Integer.toUnsignedLong(b)) >>> 32);
			case 3 -> (int) ((Integer.toUnsignedLong(a) * Integer.toUnsignedLong(b)) >>> 32);
			case 4 -> b == 0 ? -1 : a / b;
			case 5 -> b == 0 ? -1 : Integer.divideUnsigned(a, b);
			case 6 -> b == 0 ? a : a % b;
			default -> b == 0 ? a : Integer.remainderUnsigned(a, b);
		};
	}

	private static int atomic(int op, int old, int b) {
		return switch (op) {
			case 1 -> b;
			case 0 -> old + b;
			case 4 -> old ^ b;
			case 12 -> old & b;
			case 8 -> old | b;
			case 16 -> Math.min(old, b);
			case 20 -> Math.max(old, b);
			case 24 -> Integer.compareUnsigned(old, b) < 0 ? old : b;
			default -> Integer.compareUnsigned(old, b) > 0 ? old : b;
		};
	}

	@Override
	public int execute(Rv32 cpu, int limit, long deadlineNanos) {
		if (cpu.stop != Rv32.Stop.RUNNING) return 0;
		int ip = cpu.pc;
		int retired = 0;
		int[] r = cpu.x;
		int base = cpu.base;
		boolean system = cpu.system;
		int trapCause = -1;
		int fault = 0; // mtval of a trap
		int[][] mem = cpu.pages;
		int[] code = null;
		int codePage = -1, size = cpu.words;
		Rv32.Stop reason = Rv32.Stop.ILLEGAL;
		execute: while (retired < limit) {
			if ((retired & 255) == 0) {
				if (System.nanoTime() - deadlineNanos >= 0) {
					reason = Rv32.Stop.RUNNING;
					break;
				}
				if (system) {
					cpu.mtime++;
					if (cpu.interrupting()) ip = cpu.trap(cpu.interruptCause(), ip, 0);
				}
			}
			boolean paged = cpu.supervisor && cpu.satp < 0;
			int physical = paged ? Sv32.translate(cpu, ip, Sv32.EXEC) : ip;
			if (paged && physical == -1) {
				trapCause = 12;
				fault = ip;
				break;
			}
			int at = physical - base >>> 2;
			if (at >= size) {
				if (cpu.supervisor) fault = ip;
				reason = Rv32.Stop.FETCH_FAULT;
				break execute;
			}
			if (at >>> Rv32.PAGE_BITS != codePage) {
				codePage = at >>> Rv32.PAGE_BITS;
				code = mem[codePage];
				if (code == null) {
					reason = Rv32.Stop.ILLEGAL; // never written, so all zeros
					break execute;
				}
			}
			int ins = code[at & Rv32.PAGE_WORDS - 1];
			int next = ip + 4;
			int rd = ins >>> 7 & 31;
			int f = ins >>> 12 & 7;
			int a = r[ins >>> 15 & 31];
			int b = r[ins >>> 20 & 31];
			int imm = ins >> 20;
			int value;
			switch (ins & 127) {
				case 0x37 -> value = ins & ~4095; // LUI
				case 0x17 -> value = ip + (ins & ~4095); // AUIPC
				case 0x6f -> {
					value = next;
					next = ip + ((ins >> 31 << 20) | (ins & 0xff000) | (ins >>> 9 & 0x800) | (ins >>> 20 & 0x7fe));
				}
				case 0x67 -> {
					if (f != 0) break execute;
					value = next;
					next = (a + imm) & ~1;
				}
				case 0x63 -> {
					boolean take;
					switch (f) {
						case 0 -> take = a == b;
						case 1 -> take = a != b;
						case 4 -> take = a < b;
						case 5 -> take = a >= b;
						case 6 -> take = Integer.compareUnsigned(a, b) < 0;
						case 7 -> take = Integer.compareUnsigned(a, b) >= 0;
						default -> { break execute; }
					}
					if (take) next = ip + ((ins >> 31 << 12) | (ins << 4 & 0x800) | (ins >>> 20 & 0x7e0) | (rd & 30));
					rd = 0;
					value = 0;
				}
				case 0x13, 0x33 -> {
					boolean immediate = (ins & 32) == 0;
					int funct7 = ins >>> 25;
					if (!immediate && funct7 == 1) {
						value = multiplyDivide(f, a, b);
						break;
					}
					if (immediate) b = imm;
					if ((!immediate || f == 1 || f == 5) && funct7 != 0
							&& !(funct7 == 32 && (f == 5 || f == 0 && !immediate))) break execute;
					// Java int shifts already mask the shift count to five bits.
					value = switch (f) {
						case 0 -> !immediate && funct7 == 32 ? a - b : a + b;
						case 1 -> a << b;
						case 2 -> a < b ? 1 : 0;
						case 3 -> Integer.compareUnsigned(a, b) < 0 ? 1 : 0;
						case 4 -> a ^ b;
						case 5 -> funct7 == 32 ? a >> b : a >>> b;
						case 6 -> a | b;
						default -> a & b;
					};
				}
				case 0x03, 0x23 -> {
					boolean store = (ins & 32) != 0;
					if (f > 2 && (store || f != 4 && f != 5)) break execute;
					int addr = a + (store ? (ins >> 25 << 5) | rd : imm);
					int width = 1 << (f & 3);
					boolean split = (addr & (width - 1)) != 0;
					int virtual = addr;
					if (split && cpu.supervisor) {
						trapCause = store ? 6 : 4;
						fault = virtual;
						break execute;
					}
					if (paged) {
						addr = Sv32.translate(cpu, addr, store ? Sv32.WRITE : Sv32.READ);
						if (addr == -1) {
							trapCause = store ? 15 : 13;
							fault = virtual;
							break execute;
						}
					}
					if (split && !system) {
						reason = Rv32.Stop.MISALIGNED;
						break execute;
					}
					int index = addr - base >>> 2;
					int data;
					if (index >= size || split && (addr + width - 1 - base >>> 2) >= size) {
						if (!system || split || !Rv32.device(addr)) {
							reason = store ? Rv32.Stop.STORE_FAULT : Rv32.Stop.LOAD_FAULT;
							fault = virtual;
							break execute;
						}
						if (store) {
							cpu.deviceWrite(addr, b);
							// The disk may have interrupted, or used up the time.
							if (cpu.stop != Rv32.Stop.RUNNING || VirtioDisk.at(addr)) limit = retired + 1;
							rd = 0;
							value = 0;
							break;
						}
						data = cpu.deviceRead(addr);
					} else if (store) {
						if (split) {
							if (!cpu.writeBytes(addr, width, b)) {
								reason = Rv32.Stop.STORE_FAULT;
								fault = virtual;
								break execute;
							}
						} else {
							int shift = (addr & 3) * 8;
							int mask = (-1 >>> (32 - width * 8)) << shift;
							int[] page = mem[index >>> Rv32.PAGE_BITS];
							if (page == null) {
								page = cpu.page(index >>> Rv32.PAGE_BITS);
								if (page == null) {
									reason = Rv32.Stop.STORE_FAULT;
									fault = virtual;
									break execute;
								}
							}
							int slot = index & Rv32.PAGE_WORDS - 1;
							page[slot] = (page[slot] & ~mask) | ((b << shift) & mask);
							if (addr == Rv32.YIELD) limit = retired + 1;
						}
						rd = 0;
						value = 0;
						break;
					} else if (split) {
						data = cpu.readBytes(addr, width);
					} else {
						int[] page = mem[index >>> Rv32.PAGE_BITS];
						data = page == null ? 0 : page[index & Rv32.PAGE_WORDS - 1] >>> (addr & 3) * 8;
					}
					value = switch (f) {
						case 0 -> (byte) data;
						case 1 -> (short) data;
						case 2 -> data;
						case 4 -> data & 255;
						default -> data & 65535;
					};
				}
				case 0x2f -> { // A: the only core, so a cpu.reservation lasts until the next SC
					if (!system || f != 2) break execute;
					int op = ins >>> 27;
					int virtual = a;
					if (paged) {
						a = Sv32.translate(cpu, a, op == 2 ? Sv32.READ : Sv32.WRITE);
						if (a == -1) {
							trapCause = op == 2 ? 13 : 15;
							fault = virtual;
							break execute;
						}
					}
					int index = a - base >>> 2;
					if ((a & 3) != 0 || index >= size) {
						reason = Rv32.Stop.STORE_FAULT;
						fault = virtual;
						break execute;
					}
					int[] page = cpu.page(index >>> Rv32.PAGE_BITS);
					if (page == null) {
						reason = Rv32.Stop.STORE_FAULT;
						fault = virtual;
						break execute;
					}
					int slot = index & Rv32.PAGE_WORDS - 1;
					int old = page[slot];
					if (op == 2) { // LR
						cpu.reservation = a;
						value = old;
					} else if (op == 3) { // SC
						value = cpu.reservation == a ? 0 : 1;
						if (value == 0) page[slot] = b;
						cpu.reservation = -1;
					} else {
						if (op != 1 && op % 4 != 0) break execute;
						page[slot] = atomic(op, old, b);
						value = old;
					}
				}
				case 0x0f -> {
					if (f != 0 && !(system && f == 1)) break execute;
					rd = 0; // FENCE: single hart, no pending writes
					value = 0;
				}
				case 0x73 -> {
					int number = ins >>> 20;
					if (cpu.supervisor) {
						if (cpu.mode == 1 && ins == 0x73) {
							Sv32.sbi(cpu);
							if (cpu.stop != Rv32.Stop.RUNNING || cpu.interrupting()) limit = retired + 1;
							rd = value = 0;
							break;
						}
						if (f != 0 && ((number >>> 8 & 3) > cpu.mode)) break execute;
						if (cpu.mode == 1 && (ins & 0xfe007fff) == 0x12000073) {
							rd = value = 0;
							break;
						}
						if (cpu.mode == 1 && ins == 0x10200073) {
							next = cpu.mepc;
							cpu.mode = cpu.mstatus >>> 8 & 1;
							cpu.mstatus = (cpu.mstatus & ~0x122) | (cpu.mstatus & 32) >>> 4 | 32;
							if (cpu.interrupting()) limit = retired + 1;
							rd = value = 0;
							break;
						}
						if (ins == 0x30200073 || cpu.mode == 0 && ins == 0x10500073) break execute;
					}
					if (system && f != 0) {
						if (f == 4) break execute;
						int operand = f > 4 ? ins >>> 15 & 31 : a;
						value = cpu.readCsr(number);
						if ((f & 3) == 1) cpu.writeCsr(number, operand);
						else if ((ins >>> 15 & 31) != 0) cpu.writeCsr(number, (f & 3) == 2 ? value | operand : value & ~operand);
						// An idle loop enables interrupts only briefly, so take a pending one at once.
						if (cpu.interrupting()) limit = retired + 1;
						break;
					}
					if (system && ins == 0x30200073) { // MRET
						next = cpu.mepc;
						int previous = cpu.mstatus >>> 11 & 3;
						cpu.mstatus = (cpu.mstatus & ~0x1888) | ((cpu.mstatus & 0x80) >>> 4) | 0x80;
						cpu.mode = previous;
						if (cpu.interrupting()) limit = retired + 1;
						rd = 0;
						value = 0;
						break;
					}
					if (system && ins == 0x10500073) { // WFI
						cpu.waiting = true;
						limit = retired + 1;
						rd = 0;
						value = 0;
						break;
					}
					if (ins == 0x73) reason = Rv32.Stop.ECALL;
					if (ins == 0x100073) reason = Rv32.Stop.BREAKPOINT;
					break execute;
				}
				default -> { break execute; }
			}
			if ((next & 3) != 0) {
				reason = Rv32.Stop.MISALIGNED;
				break execute;
			}
			if (rd != 0) r[rd] = value;
			ip = next;
			retired++;
		}
		if (retired < limit && reason != Rv32.Stop.RUNNING) {
			if (system) {
				int cause = switch (reason) {
					case FETCH_FAULT -> 1;
					case ILLEGAL -> 2;
					case BREAKPOINT -> 3;
					case LOAD_FAULT -> 5;
					case STORE_FAULT -> 7;
					case ECALL -> 8 + cpu.mode;
					default -> 0;
				};
				ip = cpu.trap(trapCause < 0 ? cause : trapCause, ip, fault);
				retired++; // so that a trap loop reaches the limit
			} else {
				cpu.stop = reason;
			}
		}
		cpu.cycle += retired;
		cpu.pc = ip;
		return retired;
	}
}
