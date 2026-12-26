# 외장 DRAM에서 Linux 6.1.196 부팅

[기본 Sv32 예제](../sv32/README.md)와 배선은 같다. CPU만 `LinuxSv32.chip`으로 바꾼다. 64MiB DRAM과 공정 3nm에서 Java 및 C 실행을 확인했다.

## 칩 만들기

커널과 루트 파일 시스템은 저장소에 넣지 않는다. [rv32emu의 2026.12.20 빌드](https://github.com/sysprog21/rv32emu-prebuilt/releases/tag/2026.12.20-b1d0ef1-Linux-Image)를 사용한다. Linux에서 저장소 루트를 기준으로 실행한다.

```sh
set -e
work=$(mktemp -d)
curl -fL https://github.com/sysprog21/rv32emu-prebuilt/releases/download/2026.12.20-b1d0ef1-Linux-Image/rv32emu-linux-image-prebuilt.tar.gz -o "$work/image.tar.gz"
echo "6fa9ebf5cda0b560dc2abaaad20dd5a1906ea721b0e09637220962ab4768d409  $work/image.tar.gz" | sha256sum -c -
tar -xzf "$work/image.tar.gz" -C "$work" --strip-components=2 \
    rv32emu-linux-image-prebuilt/linux-image/Image rv32emu-linux-image-prebuilt/linux-image/rootfs.cpio
cp "$work/Image" examples/sv32-linux/
python3 examples/sv32-linux/initrd.py "$work/rootfs.cpio" examples/sv32-linux/initrd.cpio
chipc build examples/dram
chipc build examples/sv32-linux
```

`initrd.py`는 BusyBox, 동적 로더, 필요한 공유 라이브러리를 남기고 시작 스크립트를 이 폴더의 `init`으로 교체하고 `net/`을 추가한다. 예전에 만든 `initrd.cpio`를 입력으로 주어도 된다. `[sv32].initrd`를 지정하면 CPU가 물리 DRAM 상단의 디바이스 트리 아래에 이미지를 올린다. 이 구성은 단일 코어 S 모드에서 시작하고 SBI 기본 정보, 타이머 및 초기 콘솔 호출을 처리한다.

## 확인

PCB에서 CPU와 DRAM의 `dram` 핀끼리 연결한다. `keys`는 64비트 키보드, `screen`은 41비트 화면 커넥터에 연결한다. 전원을 켜고 `sv32 #`가 나오면 다음 명령을 입력한다.

```sh
uname -r
cat /proc/cpuinfo
free
```

커널 버전은 `6.1.196`, ISA는 `rv32ima`, MMU는 `sv32`다. 셸은 `/dev/ttyS0`에서 실행한다. 루트 파일 시스템은 RAM에 있으므로 전원을 끄면 변경 사항이 사라진다. [SSD](../ssd/README.md)를 연결하면 `/mnt`에 둔 파일은 남는다. [네트워크 칩](../nic/README.md)을 연결하면 부팅할 때 주소가 정해지고 웹서버가 켜진다. 통신하려면 랜선이 필요하다.

`net/`의 명령은 이미지의 `/net`에 들어간다. `curl`, `nginx`, `mitm`은 같은 이름의 `.c`에서 만든 실행 파일이며, 고쳤으면 `./build.sh`로 다시 빌드한다(clang, lld 필요).

칩을 빌드한 뒤 다음 명령으로 PCB의 키보드 입력과 화면 출력을 자동 검증할 수 있다.

```sh
./gradlew test --tests '*Rv32Test.linuxSv32Shell' --rerun-tasks
./gradlew aotTest --tests '*Rv32Test.linuxSv32Shell' --rerun-tasks
```
