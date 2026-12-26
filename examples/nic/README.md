# 네트워크 칩

Sv32 Linux 컴퓨터를 인터넷에 연결한다. 모드 0.12.1 이상과 `chipc` 0.12.0 이상이 필요하다.

```sh
chipc build examples/nic
```

1. [Sv32 Linux](../sv32-linux/README.md)처럼 CPU와 DRAM을 놓고 `dram` 핀끼리 연결한다. 네트워크 칩이 나오기 전에 만든 Linux 칩은 `initrd.cpio`부터 다시 만들어야 한다.
2. `NIC.chip`을 제작해 빈 슬롯에 놓고 `bus` 핀을 `dram` 핀에 연결한다. SSD와 함께 쓸 수 있고 CPU 하나에 하나만 단다.
3. 작업대나 케이스에 랜선을 붙이고 다른 컴퓨터까지 잇는다. 이름(`pc3`)과 실제 인터넷을 쓰려면 랜선에 공유기도 단다. 케이스 앞면에는 꽂히지 않고, 가상 전선으로는 연결할 수 없다.
4. 전원을 켜면 `This is pc2, 10.0.0.2`처럼 이름과 주소가 나온다. 주소는 칩을 따라다니며 바뀌지 않는다.

랜선은 한 번에 4096블록까지 이어지고, 불러오지 않은 청크에서 끊긴다. 랜선을 고치면 0.5초 안에 반영된다.

## 명령

| 명령 | 하는 일 |
|---|---|
| `addr` | 이 컴퓨터의 이름과 IPv4, 5, 6, 7 주소 |
| `ping pc3` | 응답 확인. IPv4~7 주소도 된다 |
| `curl`, `wget` | 파일 받기와 보내기 |
| `web http://pc3/` | 웹 페이지를 글자로 보기 |
| `nginx` | 웹서버. 부팅할 때 켜져서 80번 포트로 `/www`를 공개한다 |
| `serve 8000 /tmp &` | 폴더 하나를 웹에 공개 |
| `mitm` | 랜선 사이에 끼어 지나가는 HTTP를 보고 바꾸기 |

`curl`은 직접 만든 작은 프로그램이다. `-s -S -L -i -I -f -v -O -o -d -H -X -A`를 지원한다.

SSD가 있으면 `/www`와 `/etc/nginx`는 SSD에 있어서 전원을 꺼도 남는다.

```sh
echo "<h1>My page</h1>" > /www/index.html
```

`http://router/`에서 랜선으로 이어진 컴퓨터를 볼 수 있다.

## nginx

진짜 nginx가 아니라 설정 형식을 맞춰 직접 만든 작은 웹서버다. `/etc/nginx/nginx.conf`를 고치고 다시 읽힌다.

```sh
vi /etc/nginx/nginx.conf
nginx -t
nginx -s reload
```

`server`(여러 개), `listen`, `server_name`, `root`, `index`, `autoindex`, `location /경로`와 `location = /경로`, `alias`, `return`, `proxy_pass`, `error_page 404`, `access_log`를 지원한다. `proxy_pass`에는 `http://pc3/`뿐 아니라 `ehttp://example.com/`도 쓸 수 있다. 변수는 `return`의 `$request_uri`만 되고 정규식은 안 된다. 점으로 시작하는 파일은 공개하지 않는다. 접속 기록은 `/tmp/access.log`에 남고 64KiB를 넘으면 새로 쓴다.

## mitm

마크넷에는 아직 HTTPS가 없어서 중간에 있는 컴퓨터가 내용을 다 볼 수 있다. 두 랜선이 직접 닿지 않게 하고 그 사이에 컴퓨터를 놓는다.

```
[pc2] ─ 랜선 ─ [pc4] ─ 랜선 ─ [pc3]
```

`pc4`에서 `mitm`을 켜면 두 랜선이 이어지고, 지나가는 80번 포트의 HTTP가 화면에 나온다. 끄면 선이 끊긴다.

```sh
mitm                     # 누가 어디에 접속하는지, 무엇을 보내는지
mitm -v                  # 헤더와 페이지 내용까지
mitm -r Hello Hacked     # 페이지의 글자 바꾸기
mitm -p 8000             # 다른 포트
```

공유기로 가는 통신(`ehttp://`, `ehttps://`, IPv5와 IPv7의 실제 인터넷)은 그대로 지나가고 `mitm`에 보이지 않는다. 진짜 비밀번호가 다른 플레이어에게 새지 않게 하기 위해서다.

## 주소

- IPv4와 IPv6은 월드 안에서만 통한다. `pcN`의 IPv6 주소는 `fd05::N`(16진수)이다.
- IPv5와 IPv7은 각각 IPv4와 IPv6 뒤에 네트워크 번호 1바이트를 붙인 것이다. `0`은 월드 안, `1`은 실제 인터넷이다. IPv7의 네트워크 번호는 점 뒤에 10진수로 쓴다.
- 실제 웹은 `ehttp://`나 `ehttps://`로 연다. 암호화와 리디렉션은 공유기(`10.0.0.1`)가 처리하므로 공유기를 운영하는 서버는 내용을 볼 수 있다.
- 실제 IPv7 주소에 접속하려면 게임을 실행하는 컴퓨터에 IPv6 회선이 있어야 한다.

칩의 Linux 커널은 IPv4만 안다. 패킷은 IPv4로 나가고, 나머지 주소는 `/net`의 명령과 공유기가 바꿔 준다. 그래서 이 명령들을 거치지 않는 프로그램은 IPv4 주소와 이름만 쓸 수 있다. IETF의 옛 실험용 IPv5(ST-II)와는 관계가 없다.

실제 인터넷으로는 TCP만 나가고 메일(25번 포트)은 막는다. 외부 `ping`은 진짜 ICMP 대신 443, 80, 53번 포트에 접속해 보고 답한다.

`-Dsemiconductor.internet` 설정은 [README](../../README.ko-KR.md#인터넷)에 있다.
