# PCB에서 Doom

[RV32IM 전용 칩](../rv32/README.md)에서 [doomgeneric](https://github.com/ozkl/doomgeneric)을 돌리는 예제다. 화면은 디스플레이 패널에 나오고 키보드 블록으로 조작한다. 소리는 없다.

이 폴더는 저장소의 다른 부분과 라이선스가 다르다. 포팅 코드는 GPL-2.0-or-later이며 [LICENSE](LICENSE)를 따른다. Doom 소스, 게임 데이터, 빌드 결과물은 저장소에 없다. `doom.bin`과 `.chip`을 배포하려면 GPL 조건을 지켜야 한다.

## 준비

- 이 소스에서 빌드한 모드와 `chipc`. 0.9.0은 RV32IM 칩을 읽지 못한다.
- newlib이 포함된 bare-metal RISC-V GCC. [xPack GNU RISC-V Embedded GCC](https://github.com/xpack-dev-tools/riscv-none-elf-gcc-xpack/releases) 15.2.0-1로 확인했다.
- `git`
- 셰어웨어 `doom1.wad`. Debian 계열에서는 `doom-wad-shareware` 패키지에 들어 있다.

## 빌드

저장소 루트에서 실행한다. `RISCV_PREFIX`는 설치한 툴체인 경로에 맞춘다.

```sh
RISCV_PREFIX=/opt/xpack-riscv-none-elf-gcc-15.2.0-1/bin/riscv-none-elf- examples/doom/build.sh
cp /usr/share/games/doom/doom1.wad examples/doom/
chipc build examples/doom
```

`examples/doom/Doom.chip`이 생긴다.

## 게임에서 켜기

1. 설계 단말기에 `Doom.chip`을 올려 칩을 받고 PCB 작업대에 놓는다. 서바이벌에서는 게임 데이터까지 비용에 들어가 레드스톤이 약 6만 개 필요하다.
2. 디스플레이를 8×8로 세워 패널 하나로 합친다. 그보다 작으면 화면이 잘린다.
3. `screen`을 41비트 디스플레이 커넥터로, `keys`를 64비트 키보드 커넥터로 연결하고 전원을 켠다.
4. 키보드를 우클릭하면 조작할 수 있다. 핫바가 화면을 가리면 F1로 숨긴다.

| 키 | 동작 |
|---|---|
| Backspace | 메뉴 |
| Enter | 선택 |
| 방향키 | 이동과 회전 |
| Ctrl | 발사 |
| Space | 문 열기 |
| Shift | 달리기 |
| `,` `.` | 옆걸음 |

CPU가 틱 예산 40ms의 대부분을 쓰므로 느린 컴퓨터에서는 프레임이 줄어든다.
