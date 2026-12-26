# DRAM을 연결하는 Sv32 컴퓨터

모드와 `chipc` 0.11.0 이상이 필요하다. 저장소 루트에서 두 칩을 만든다.

```sh
chipc build examples/dram
chipc build examples/sv32
```

1. 설계 단말기에 `examples/dram/DRAM64.chip`과 `examples/sv32/Sv32.chip`을 올려 각각 제작한다.
2. PCB 작업대의 빈 슬롯 두 곳에 하나씩 놓는다. CPU의 `dram` 핀과 DRAM의 `dram` 핀을 선 하나로 연결한다. 이 선은 메모리 전용 연결을 뜻한다. 다른 칩이나 외부 커넥터와 공유할 수 없다.
3. CPU의 `keys`에 64비트 키보드 커넥터를, `screen`에 41비트 화면 커넥터를 직접 연결한다. 키보드와 디스플레이를 해당 면에 놓고 전원을 켠다.
4. `Sv32 DRAM ready`가 표시되면 한 줄을 입력한다. Enter를 누르면 DRAM에 저장한 줄을 다시 읽어 표시한다. 새 글자를 입력하기 전까지 Enter로 다시 읽을 수 있다. Backspace는 마지막 글자를 지우고 Ctrl+L은 줄을 비운다. 한 줄은 최대 255바이트다.

[DRAM 설정](../dram/chip.toml)의 `ram`은 MiB 단위이며 4~256을 지원한다. 예제는 64MiB다. CPU 자체에는 별도 RAM이 없다. 월드 저장 시 CPU 상태와 함께 실제로 사용한 DRAM 페이지를 저장한다. DRAM을 분리해 옮길 때 내용이 따라가지는 않는다.

## 펌웨어

`[sv32].file`은 S 모드에서 물리 주소 `0x80000000`부터 실행할 평면 RV32IMA 바이너리다. DRAM은 이미지 크기의 두 배 이상이어야 한다. `a0`은 0, `a1`은 디바이스 트리 주소다. 처음에는 주소 변환이 꺼져 있다. 예제는 루트 테이블을 `0x80001000`에 만들고 `satp`를 설정한다.

| 가상 주소 | 물리 주소 | 용도 |
|---|---|---|
| `0x80000000` | `0x80000000` | 첫 4MiB의 코드와 페이지 테이블 |
| `0x10000000` | `0x10000000` | UART |
| `0x40000000` | `0x80003000` | 4KiB 페이지에 한 줄 저장 |

Java와 C 모두 페이지 테이블을 직접 읽는다. 주소 변환이 활성화된 동안 C 루프 JIT를 우회한다. 이 예제는 직접 작성한 S 모드 펌웨어다. [Sv32 Linux 예제](../sv32-linux/README.md)로 같은 DRAM에서 BusyBox 셸도 실행할 수 있다. 기존 [NOMMU Linux 칩](../linux/README.md)은 단독으로 동작한다.

`boot.bin`을 다시 만들려면 Clang과 LLD로 다음을 실행한다.

```sh
clang --target=riscv32-unknown-elf -march=rv32ima_zicsr -nostdlib \
  -Wl,-Ttext=0x80000000 -Wl,--oformat=binary examples/sv32/boot.s -o examples/sv32/boot.bin
```
