# Semiconductor (반도체 마크 모드)

[English](README.md)

Verilog로 칩을 설계하면 그 칩이 마인크래프트 안에서 실제로 동작하는 Fabric 모드입니다.
Yosys가 코드를 합성하고, 그 넷리스트가 칩의 동작·크기·속도·비용을 정합니다.

- Minecraft 26.4.x(26.4.1에서 개발), Fabric Loader 0.20.1+, Fabric API, Java 25

## 설치

**모드:** [Releases](https://github.com/onecu-21/semiconductor-mod/releases)의
`semiconductor-<버전>.jar`와 Fabric API를 `mods` 폴더에 넣습니다(서버와 클라이언트 모두).

**빌드 도구**(칩을 설계하는 사람만 필요). `chipc`는 Yosys가 들어 있는 단일 실행 파일이라
Node.js, Python, Yosys를 따로 설치할 필요가 없습니다.

```sh
# Linux, macOS
curl -fsSL https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/install.sh | sh
```

Windows는 Releases에서 `chipc-x86_64-pc-windows-msvc.zip`을 받으세요.

## Verilog에서 레드스톤까지

```sh
chipc new counter
chipc build counter        # counter/counter.chip 생성
```

1. **칩 설계 단말기**를 만들어 사용하고 **파일 열기…**에서 `.chip` 파일을 고릅니다.
   서바이벌에서는 레드스톤 가루가 듭니다. 다시 빌드한 뒤에는 **다시 불러오기**를 누르면 됩니다.
2. **PCB 작업대**를 만들어 사용합니다. 목록의 칩을 칸에 끌어다 놓고, 핀에서 핀으로 끌어
   연결하고, 핀에서 면(아래, 위, 북, 남, 서, 동)으로 끌어 월드와 연결합니다.
3. **전원 켜기**를 누릅니다.

| 제작 | 조합법(위에서 아래) |
| --- | --- |
| 칩 설계 단말기 | 유리 3 / 철, 레드스톤 블록, 철 / 철 3 |
| PCB 작업대 | 구리, 레드스톤, 구리 / 판자 3 / 판자, 빈칸, 판자 |

편집기에서 우클릭하면 칩(몸통), 핀의 연결(핀), 면 커넥터를 제거합니다. 커넥터를 클릭하면
버스의 비트 범위가 바뀝니다. **기판 꺼내기**를 누르면 기판이 아이템이 되어 다른 빈 작업대에
장착할 수 있습니다.

## chip.toml

```toml
name = "counter"
top = "counter"          # 최상위 모듈, 생략하면 name
process = "28nm"         # 180nm, 90nm, 65nm, 28nm, 7nm
package = "DIP40"        # DIP8, DIP40, QFP64, QFP144, BGA256
clock = "clk"            # 조합 회로만 있으면 생략
# sources = ["src/**/*.v", "src/**/*.sv"]

[pins]                   # 최상위 모듈의 모든 포트
clk = 1
rst = 2
out = "10..13"           # 최하위 비트부터
```

## 하드웨어 규칙

**레드스톤.** 커넥터는 1비트(신호가 있으면 1, 1은 세기 15 출력) 또는 4비트(신호 세기 0–15)입니다.
면마다 커넥터는 하나입니다.

**클럭.** 기판마다 클럭 하나가 자동으로 연결됩니다. 틱당 사이클 수는
`속도 × 패키지 계수 ÷ 논리 깊이`이며 최대 10,000(20TPS에서 200kHz)이고, 기판은 가장 느린 칩을
따릅니다. 한 틱에 CPU를 20ms 넘게 쓰는 기판은 서버를 느리게 하는 대신 사이클을 줄입니다.

| 공정 | µm²/게이트 | 속도 | 게이트 1000개당 레드스톤 |
| --- | --- | --- | --- |
| 180nm | 10 | 20,000 | 2 |
| 90nm | 4 | 45,000 | 4 |
| 65nm | 2.5 | 70,000 | 6 |
| 28nm | 1 | 160,000 | 12 |
| 7nm | 0.25 | 400,000 | 40 |

| 패키지 | 핀 | 레드스톤 | 속도 계수 |
| --- | --- | --- | --- |
| DIP8 | 8 | 1 | 70% |
| DIP40 | 40 | 2 | 80% |
| QFP64 | 64 | 6 | 90% |
| QFP144 | 144 | 12 | 95% |
| BGA256 | 256 | 32 | 100% |

**Verilog.** Yosys가 합성할 수 있는 코드를 쓰되 다음 제한이 있습니다.

- 클럭 하나, 상승 에지만 지원. 파생 클럭·게이트 클럭 불가
- `inout`, 래치, 조합 루프 불가
- 신호는 최대 64비트, 메모리는 합계 1Mbit까지
- 클럭 블록에서 읽는 메모리는 메모리 뒤의 레지스터가 됩니다
- 칩당, 기판당 워드 레벨 셀 20,000개까지
- 테스트벤치 구문(`#10`, `$display`)은 칩에 반영되지 않습니다

## 서버

서버는 Verilog 도구를 실행하지 않습니다. `.chip` 파일(최대 1MiB)을 받아 검증하고, 넷리스트에서
스펙을 직접 계산한 뒤 설계를 월드 데이터에 저장합니다. 시뮬레이션은 워커 스레드에서 돌고 핀 값은
틱 경계에서 월드와 주고받습니다. 청크가 언로드되면 일시정지하며, 레지스터와 메모리는 재시작 후에도
유지됩니다.

## 개발

```sh
./gradlew build                 # build/libs에 모드 jar, 단위·서버 게임 테스트
./gradlew runClientGameTest     # 화면을 조작하고 스크린샷 저장
cargo build --release --manifest-path tool/Cargo.toml
src/test/build-chips.sh         # 테스트 칩 다시 빌드
```

아직 없는 것: Foundry 모드, 월드에서 직접 하는 패키징 공정, 어드밴스드 패키징,
Doom 같은 것을 돌리기 위한 성능 작업.

## 라이선스

[WTFPL](LICENSE). `chipc` 실행 파일에는 [YoWASP](https://yowasp.org/)가 빌드한
[Yosys](https://github.com/YosysHQ/yosys)(ISC)가 들어 있습니다.
