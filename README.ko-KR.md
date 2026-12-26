# Semiconductor (반도체 마크 모드)

[English](README.md)

Verilog로 칩을 설계하면 그 칩이 마인크래프트 안에서 실제로 동작하는 Fabric 모드입니다.
Yosys가 코드를 합성하고, 그 넷리스트가 칩의 동작·크기·속도·비용을 정합니다.

- Minecraft 26.4.x(26.4.1에서 개발), Fabric Loader 0.20.1+, Fabric API, Java 25

## 설치

**모드** (플레이어, 서버가 있으면 서버에도):

1. 공식 런처로 마인크래프트 26.4.1을 한 번 실행합니다.
2. [Fabric 설치 프로그램](https://fabricmc.net/use/installer/)으로 26.4.1용 Fabric을 설치합니다.
3. [Fabric API](https://modrinth.com/mod/fabric-api)와
   [Releases](https://github.com/onecu-21/semiconductor-mod/releases)의 `semiconductor-<버전>.jar`를 `mods` 폴더에 넣습니다.

| OS | Fabric 설치 프로그램 | `mods` |
| --- | --- | --- |
| Windows | `.exe` | `%APPDATA%\.minecraft\mods` |
| macOS | `.jar` (Java 필요) | `~/Library/Application Support/minecraft/mods` |
| Linux | `java -jar fabric-installer-*.jar` | `~/.minecraft/mods` |

**빌드 도구** (칩을 설계하는 사람만 필요). `chipc`는 Yosys가 들어 있는 실행 파일 하나라서
Node.js, Python, Yosys를 따로 설치하지 않아도 됩니다.

```sh
# Linux (x86_64, ARM64), macOS (Apple Silicon)
curl -fsSL https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/install.sh | sh
```

```bat
rem Windows (cmd)
curl -fsSLo install.cmd https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/install.cmd && install.cmd
```

Windows 스크립트는 `%USERPROFILE%\chipc`에 설치하고 PATH에 등록합니다.
PowerShell에서는 `curl` 대신 `curl.exe`라고 쓰고, 스크립트는 `.\install.cmd`로 실행합니다.

```sh
# Intel Mac (소스에서 빌드. Rust 필요)
git clone https://github.com/onecu-21/semiconductor-mod
cd semiconductor-mod && cargo install --path tool
```

## 설계 가이드: Codex나 Claude Code에게 물어보기

Verilog를 몰라도 됩니다. `chipc`를 설치하고, 빈 폴더에서 [Codex](https://openai.com/codex/)나
[Claude Code](https://claude.com/claude-code)를 연 다음 아래를 붙여 넣습니다.

```text
https://raw.githubusercontent.com/onecu-21/semiconductor-mod/main/DESIGN.md 를 읽고
마인크래프트 반도체 모드용으로 이런 칩을 만들어 줘: <원하는 것>.
chipc로 빌드하고, 게임에서 어떻게 연결하는지 알려 줘.
```

AI가 따르는 규칙은 [DESIGN.md](DESIGN.md)에 있습니다(영어).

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

**전선.** 신호를 약해지지 않고 멀리 나르고, 작업대 면에서 나온 그림을 전선에 닿은 모든
디스플레이에 보냅니다. 이어진 전선에 닿은 것은 신호 하나를 같이 쓰므로, 다른 선끼리는
떨어뜨려 놓으세요. 레드스톤 가루는 전선에서 신호를 받을 수는 있지만 넣을 수는 없어서,
넣을 때는 중계기를 씁니다. 한 줄은 최대 512블록입니다.

| 제작 | 조합법(위에서 아래) |
| --- | --- |
| 칩 설계 단말기 | 유리 3 / 철, 레드스톤 블록, 철 / 철 3 |
| PCB 작업대 | 구리, 레드스톤, 구리 / 판자 3 / 판자, 빈칸, 판자 |

편집기에서 우클릭하면 칩(몸통), 핀의 연결(핀), 면 커넥터를 제거합니다. 커넥터를 클릭하면
버스의 비트 범위가 바뀝니다. **기판 꺼내기**를 누르면 기판이 아이템이 되어 다른 빈 작업대에
장착할 수 있습니다.

## 컴퓨터 케이스

완성한 PCB를 작업대 없이 실행합니다.

1. 편집기의 기판 꺼내기로 만든 PCB를 들고 케이스를 우클릭하면 들어갑니다.
2. 뒷면에 포트가 6개 있습니다. 이름은 편집기의 면과 같습니다. 윗줄은 왼쪽부터 아래, 위, 북이고
   아랫줄은 남, 서, 동입니다. 포트를 우클릭한 뒤 장치를 우클릭하면 가상 전선으로 이어집니다.
   64블록까지 닿으며 사이에 전선 블록을 놓지 않아도 됩니다. 같은 순서로 다시 누르면 끊어집니다.
3. 앞면을 우클릭하면 전원이 켜지고 꺼집니다.

포트에는 디스플레이, 키보드, 콘솔, RGB 램프, 전선, 그리고 레버처럼 레드스톤 신호를 내는 블록을
연결할 수 있습니다. 다른 블록에 레드스톤 신호를 보내려면 그 옆에 전선을 놓고 포트를 전선에
연결하세요. 케이스 옆면에 직접 붙인 장치는 연결되지 않습니다.

빈손으로 웅크리고 앞면을 우클릭하면 PCB를 꺼내고, 포트를 우클릭하면 그 포트의 전선을 모두 뺍니다.
케이스를 부수면 PCB가 든 채로 나와서 들고 다닐 수 있습니다. 옮긴 뒤에는 전선을 다시 연결하고
전원을 켜야 합니다. 철 7개로 구리 주괴를 둘러싸고 구리 아래에 돌 버튼을 놓아 만듭니다.

## 인터넷

[Sv32 Linux](examples/sv32-linux/README.md) 컴퓨터에 [네트워크 칩](examples/nic/README.md)을 놓고 `bus` 핀을
`dram` 배선에 연결합니다. 그다음 컴퓨터끼리 **랜선**으로 잇습니다. 랜선은 작업대에, 또는 케이스의 앞면을 뺀
아무 면에나 꽂힙니다. 월드 안의 인터넷 이름은 마크넷이고, 랜선이 닿는 곳까지만 이어집니다. 가상 전선이나
레드스톤용 전선으로는 연결되지 않습니다.

**공유기**는 꽂힌 랜선을 모두 이어 주고, `pc3` 같은 이름과 실제 인터넷을 제공합니다. 공유기가 없어도 같은
랜선에 있는 컴퓨터끼리는 주소로 통신할 수 있습니다. 공유기를 우클릭하면 켜진 컴퓨터 수가 나옵니다.

| | 주소 | 연결되는 곳 |
| --- | --- | --- |
| IPv4 | `10.0.0.3` | 월드 안의 컴퓨터 |
| IPv5 | IPv4 뒤에 1바이트 추가: `1.1.1.1.1` | 끝이 1이면 실제 인터넷, 0이면 월드 안 |
| IPv6 | `fd05::3` | 월드 안의 컴퓨터 |
| IPv7 | IPv6 뒤에 1바이트 추가: `2606:4700:4700::1111.1` | IPv5와 같음 |

`http://`는 월드 안의 웹이고 `ehttp://`와 `ehttps://`는 실제 인터넷입니다.

```sh
addr                          # 이 컴퓨터의 주소
curl http://pc3/              # 다른 컴퓨터를 이름으로
web ehttp://example.com/      # 실제 웹 페이지를 글자로 보기
ping 1.1.1.1.1
```

컴퓨터마다 `nginx`가 켜져 있습니다. 설정 파일 형식을 nginx에 맞춰 직접 만든 작은 웹서버입니다. `/www`에 있는
파일을 공개하며, 설정은 `/etc/nginx/nginx.conf`에 있습니다.

마크넷에는 아직 암호화가 없고 `http://`만 있습니다. 두 랜선 **사이에** 컴퓨터를 끼우고 `mitm`을 켜면 지나가는
내용을 보고 바꿀 수 있습니다. `ehttp://`와 `ehttps://`는 `mitm`에 보이지 않습니다.

실제 인터넷은 게임을 실행하는 컴퓨터의 회선을 씁니다. 싱글플레이에서는 켜져 있습니다. 전용 서버에서는
꺼져 있고 `-Dsemiconductor.internet=true`를 주면 모든 플레이어가 서버의 회선을 쓰게 됩니다.
`-Dsemiconductor.internet=false`를 주면 어디서나 꺼집니다. 집 공유기 같은 사설 주소는 항상 막습니다.

## 디스플레이와 RGB 램프

**디스플레이**(32×32 픽셀, 24비트 색). 작업대의 한 면에 붙여 놓고, 35비트 출력을 그 면에 연결합니다.

```verilog
output [34:0] screen   // {we, y[4:0], x[4:0], r[7:0], g[7:0], b[7:0]}
```

판에서 모든 픽셀을 그리려면 41비트 출력을 씁니다. 35비트 칩은 판 크기에 맞춰 확대됩니다.

```verilog
output [40:0] screen   // {we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}
```

움직인 부분만 다시 그리는 예제는 [examples/bounce](examples/bounce)에 있습니다.

`we`가 1인 클럭 사이클마다 픽셀 하나를 씁니다. (0, 0)은 왼쪽 위입니다.
움직이는 그라데이션 예제는 [examples/screen](examples/screen)에 있습니다.

**디스플레이 판.** 디스플레이를 평평하게 쌓은 뒤, 빈손으로 한쪽 꼭짓점과 반대쪽 꼭짓점을
우클릭하면 화면 하나로 묶입니다(최대 16×16블록). 해상도는 블록당 32픽셀씩, 최대 256×256입니다.
작업대나 전선은 그중 아무 블록에나 연결하면 됩니다. 같은 블록을 두 번 우클릭하면 풀리고,
블록을 하나 부숴도 풀립니다.

**RGB 램프.** 우클릭해서 빨강, 초록, 파랑(각 0–255)을 정합니다. 밝기는 받는 레드스톤 신호
세기(0–15)이며, 칩은 필요 없습니다.

| 제작 | 조합법(위에서 아래) |
| --- | --- |
| 디스플레이 | 철 3 / 유리, 레드스톤 블록, 유리 / 철 3 |
| RGB 램프 | 빨강 염료(가운데) / 초록 염료, 레드스톤 조명, 파랑 염료 |
| 전선 (6개) | 구리 주괴 3개 가로 |
| 랜선 (16개) | 구리 주괴 3개 가로, 가운데 아래에 파란색 염료 |
| 공유기 | 구리, 빈칸, 구리 / 철, 레드스톤, 철 / 철 3개 |

## 키보드

키보드를 우클릭하면 입력할 수 있습니다(Esc로 끝). 작업대 면 옆이나 그 면의 전선에 놓고,
입력 핀을 그 면에 끌어다 연결합니다.

```verilog
input [63:0] keys    // 키마다 1비트: 0..25 A..Z, 26..35 숫자, 36 스페이스, 37 엔터,
                     // 38 백스페이스, 39 위, 40 아래, 41 왼쪽, 42 오른쪽,
                     // 43 시프트, 44 컨트롤, 45 탭, 46 쉼표, 47 마침표, 48 빼기
input [8:0]  key     // 마지막 키의 {눌림, 문자}. 방향키는 0x80..0x83
```

예제는 [examples/keyboard](examples/keyboard)에 있습니다. 돌 버튼 3개 아래에
철, 레드스톤, 철을 놓아 만듭니다.

## 콘솔

키보드와 64×32자 글자 화면이 한 블록에 들어 있습니다. [Linux](examples/linux/README.md)와
[Sv32](examples/sv32/README.md) 칩에 씁니다. 작업대 면 옆이나 그 면의 전선에 놓고, 칩의 41비트
`screen` 출력을 그 면에 연결하세요. 키 입력도 같은 연결로 들어가므로 `keys`는 연결하지 않아도 됩니다.
우클릭하면 전체 화면으로 열리고 Esc로 닫습니다. 블록 앞면에도 같은 글자가 보입니다.

글자만 그립니다. Verilog나 Doom처럼 픽셀을 그리는 칩에는 디스플레이를 쓰세요.
디스플레이와 키보드를 합쳐 만듭니다.

## 속도

전원을 켠 기판은 자바 바이트코드로 컴파일해 실행해서, 해석해서 돌리는 것보다 훨씬 빠릅니다.

[버전별 최적화 이력과 네이티브 벤치마크](optimization.md)

## Verilog 회로의 LLVM JIT

Linux에서 같은 LLVM 설치본의 `llvm-config`, Clang, `libLLVM.so`를 준비하고 게임을 실행하는 JVM에 `-Dsemiconductor.jit=true --enable-native-access=ALL-UNNAMED`를 추가합니다. 멀티플레이에서는 서버에 설정합니다. Linux x86-64, JDK 25, LLVM 19에서 검증했습니다.

기존 Verilog 칩을 그대로 사용합니다. PCB를 연결하면 백그라운드에서 검증된 회로를 C와 LLVM IR로 변환하고 LLVM ORC로 컴파일합니다. 준비 중이거나 컴파일과 검증에 실패하면 JVM에서 실행합니다. `-Dsemiconductor.aot=true`도 함께 주면 기존 GCC·Clang 후보와 비교해 회로별로 가장 빠른 코드를 선택합니다. RV32 CPU 가속은 별도 AOT 옵션을 사용합니다.

컴파일한 기계어는 `~/.cache/semiconductor/objects`에 최대 256개까지 보관합니다. 게임을 다시 켜면 Clang을 건너뛰며, 여러 칩을 연결한 기판에도 적용됩니다. CPU, 컴파일러, 회로가 바뀌면 새로 컴파일합니다. 이 폴더는 언제든 지워도 됩니다.

### 제작할 때 LLVM IR 포함하기

`chipc build --llvm`은 Verilog를 합성한 뒤 LLVM 비트코드 `simulate.bc`와 기존 `netlist.json`을 함께 저장합니다. JDK 25와 LLVM 19를 설치하고 이 버전의 `chipc` 옆에 `chipc-llvm.jar`를 놓거나 아래처럼 위치를 지정하세요.

```sh
./gradlew chipcLlvm
export CHIPC_LLVM_JAR="$PWD/build/llvm/chipc-llvm.jar"
chipc build examples/counter --llvm
unzip -p examples/counter/counter.chip simulate.bc | llvm-dis -o -
```

게임에서 위 JVM 옵션을 켜면 이 PC의 CPU에 맞춰 컴파일한 기계어를 먼저 사용합니다. 범용 비트코드는 더 느릴 수 있어서 이 컴파일이 실패할 때만 단독 칩의 검증된 비트코드를 LLVM ORC로 실행합니다. 같은 계정에서 제작했다면 `~/.cache/semiconductor/llvm`에 기록한 해시를 확인해 Clang 단계를 건너뜁니다. 다른 PC에서 만든 칩은 로컬 컴파일 결과와 비교하고, 다르면 로컬 결과를 사용합니다. 칩 사이에 배선이 있거나 여러 칩을 장착하면 연결된 회로 전체를 다시 컴파일합니다. 한 회로당 RAM 1개와 슬롯 8,192개까지 지원하며, RV32 펌웨어와 별도 ROM·DRAM 칩은 기존 빌드 명령을 사용합니다.

## RV32IM CPU 칩

`chipc build examples/rv32`로 [예제 펌웨어](examples/rv32/README.md)를 패키징할 수 있습니다. PCB에서 바이너리를 직접 실행하며 키보드, 4비트 입출력, 256×256 화면을 지원합니다. 이 기능은 모드와 chipc 0.10.0 이상이 필요합니다. 이 칩에서 [Doom을 돌리는 예제](examples/doom/README.md)도 있습니다. 그 폴더는 GPL-2.0-or-later입니다. [Linux를 부팅하는 칩](examples/linux/README.md)도 만들 수 있습니다. Linux PC에 GCC나 Clang이 있으면 JVM 옵션 `-Dsemiconductor.aot=true`로 이 칩들을 더 빠르게 실행할 수 있습니다.

[외장 DRAM과 Sv32 CPU](examples/sv32/README.md)를 따로 제작해 PCB에서 연결할 수도 있습니다. 예제 펌웨어로 가상 메모리에 한 줄을 저장하고 다시 읽을 수 있습니다. [Sv32 Linux 부팅](examples/sv32-linux/README.md)도 지원합니다. 최대 1GiB [SSD](examples/ssd/README.md)를 달면 전원을 꺼도 파일이 남고, [네트워크 칩](#인터넷)을 달면 인터넷에 연결됩니다.

## ROM 칩

Verilog 없이 바이트 표만 담은 칩을 만들 수 있습니다(최대 8 MiB).

```toml
name = "video"
process = "28nm"
package = "BGA256"

[rom]
file = "video.bin"

[pins]
addr = "1..20"
data = "21..28"
```

기판에서 `addr`과 `data`를 다른 칩에 연결합니다. 압축한 영상을 재생하는
예제(흑백, 256×192 회색 8단계)가 [examples/video](examples/video)에 있습니다.

## chip.toml

```toml
name = "counter"
top = "counter"          # 최상위 모듈, 생략하면 name
process = "28nm"         # 180nm, 90nm, 65nm, 28nm, 7nm, 3nm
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
따릅니다. 한 틱에 CPU를 40ms 넘게 쓰는 기판은 서버를 느리게 하는 대신 사이클을 줄입니다.

| 공정 | µm²/게이트 | 속도 | 게이트 1000개당 레드스톤 |
| --- | --- | --- | --- |
| 180nm | 10 | 20,000 | 2 |
| 90nm | 4 | 45,000 | 4 |
| 65nm | 2.5 | 70,000 | 6 |
| 28nm | 1 | 160,000 | 12 |
| 7nm | 0.25 | 400,000 | 40 |
| 3nm | 0.12 | 4,000,000 | 100 |

chip.toml에 `cycles = 30000`을 넣으면 (칩이 그만큼 빠를 때) 틱당 정확히 그 수만큼
실행합니다. 사이클을 세어 시간을 재는 칩에 씁니다.

틱당 10,000사이클을 넘길 수 있는 공정은 3nm뿐이며, 최대 1,000,000(20 MHz)입니다. 아래의 40ms 제한은 그대로 적용됩니다.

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
- 신호는 최대 64비트, 메모리는 합계 8Mbit까지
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

[WTFPL](LICENSE). 단, [`examples/doom`](examples/doom)은 WTFPL이 아니라
[GPL-2.0-or-later](examples/doom/LICENSE)입니다. `chipc` 실행 파일에는 [YoWASP](https://yowasp.org/)가 빌드한
[Yosys](https://github.com/YosysHQ/yosys)(ISC)가 들어 있습니다.
