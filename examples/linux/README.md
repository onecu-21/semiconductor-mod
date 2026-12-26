# PCB에서 Linux

NOMMU RV32 Linux 커널을 부팅하는 칩이다. 콘솔은 디스플레이 패널에 64×32자로 나오고 키보드 블록으로 입력한다. 커널은 GPL이며 이 저장소에 없다.

## 칩 만들기

1. 모드와 `chipc` 0.10.0 이상을 사용한다.
2. 압축하지 않은 RISC-V `Image`를 이 폴더에 `Image`라는 이름으로 넣는다. [mini-rv32ima-images](https://github.com/cnlohr/mini-rv32ima-images)의 `linux-6.8-rc1-rv32nommu-cnl-1.zip`에 든 것으로 확인했다. BusyBox 셸이 포함되어 있다.
3. 저장소 루트에서 `chipc build examples/linux`를 실행한다.
4. `Linux.chip`을 설계 단말기에 올리고 PCB 작업대에 놓는다. `screen`은 41비트 디스플레이, `keys`는 64비트 키보드에 연결한다. 전체 화면을 보려면 디스플레이를 8×8로 합친다. 콘솔 블록을 쓰면 `screen`만 연결해도 글자 출력과 입력이 모두 된다.

`[linux]`에는 `kernel`, `ram`(MiB, 기본 64, 최대 256, 커널 크기의 두 배 이상), `cmdline`(기본 `console=ttyS0`)을 쓴다. `.chip`은 8MiB를 넘을 수 없다.

## 콘솔

- 키를 누르고 있으면 반복 입력된다. Ctrl+C 같은 조합을 쓸 수 있다. Esc는 게임이 키보드를 닫는 데 쓰므로 Ctrl+`[`로 대신한다.
- 화면 크기를 묻는 프로그램에는 64×32로 답한다. 이 이미지의 셸은 80칸을 가정해서 긴 줄이 어긋날 수 있다.
- `poweroff`와 `reboot`은 모두 칩을 멈춘다. 다시 켜려면 작업대 전원을 껐다 켠다.

전원이 켜진 채로 월드를 저장하면 메모리와 화면이 함께 저장되어 이어서 실행된다. RAM에 있는 파일도 남지만 전원을 끄면 사라진다. GPIO 핀은 쓰지 않는다. `status`는 0이면 실행 중, 8이면 전원이 꺼진 상태다.

## 커널이 보는 기계

RV32IMA, Zicsr, Zifencei를 M 모드와 U 모드로 실행한다. MMU는 없다. 디바이스 트리는 모드가 만들어 `a1`로 넘긴다.

| 주소 | 장치 |
|---|---|
| `0x10000000` | 16550 호환 UART. 인터럽트가 없어 커널이 타이머로 확인한다 |
| `0x11004000`, `0x1100BFF8` | `mtimecmp`, `mtime`. 1MHz이며 게임 틱마다 50ms가 흐른다 |
| `0x11100000` | syscon. `0x5555`는 전원 끄기, `0x7777`은 재시작 |
| `0x80000000` | RAM과 커널 시작 주소 |

직접 빌드하는 커널에는 `CONFIG_NONPORTABLE=y`, `CONFIG_ARCH_RV32I=y`, `CONFIG_MMU=n`과 8250 시리얼 드라이버가 필요하다.
