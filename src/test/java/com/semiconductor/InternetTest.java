package com.semiconductor;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.BoardDesign.Connector;
import com.semiconductor.board.BoardDesign.PinRef;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.internet.Address;
import com.semiconductor.internet.Internet;
import com.semiconductor.sim.Nic;
import com.semiconductor.sim.SimException;
import com.semiconductor.world.Keys;

class InternetTest {
	private static final String A = "00000000-0000-0000-0000-00000000000a", B = "00000000-0000-0000-0000-00000000000b";

	@Test
	void addresses() {
		assertEquals(4, Address.parse("10.0.0.3").version());
		assertEquals(5, Address.parse("1.1.1.1.1").version());
		assertEquals(6, Address.parse("fd05::3").version());
		assertEquals(7, Address.parse("2606:4700:4700::1111.1").version());
		for (String same : new String[] {"10.0.1.3", "10.0.1.3.0", "fd05::103", "fd05::103.0", "FD05:0:0:0:0:0:0:0103"}) {
			assertEquals(259, Address.parse(same).host(), same);
			assertFalse(Address.parse(same).outside());
		}
		assertTrue(Address.parse("1.1.1.1.1").outside());
		assertEquals(-1, Address.parse("10.0.1.3.1").host());
		assertEquals(-1, Address.parse("1.1.1.1").host());
		assertEquals("2606:4700:4700:0:0:0:0:1111", Address.parse("2606:4700:4700::1111.1").real().getHostAddress());
		for (String bad : new String[] {"", "1.2.3", "1.2.3.4.5.6", "256.1.1.1", "01.1.1.1", "1.1.1.1.256", "::1::", "1:2:3", ":::", "g::1",
				"1:2:3:4:5:6:7:8:9", "::1.", "::1.1.1", "1:2:3:4:5:6:7::8.x", "pc2", "1..1.1.1", "12345::"}) {
			assertNull(Address.parse(bad), bad);
		}
	}

	@Test
	void privateAddressesStayPrivate() throws Exception {
		for (String no : new String[] {"127.0.0.1", "10.1.2.3", "192.168.0.1", "172.16.0.1", "169.254.169.254", "0.0.0.0", "100.64.0.1",
				"198.18.0.1", "224.0.0.1", "255.255.255.255", "192.0.0.8", "::1", "::", "fe80::1", "fd00::1", "fc00::1", "ff02::1",
				"::ffff:127.0.0.1", "64:ff9b::7f00:1", "2002:7f00:1::", "2001::1", "2001:db8::1", "::7f00:1"}) {
			assertFalse(Address.isPublic(InetAddress.getByName(no)), no);
		}
		for (String yes : new String[] {"1.1.1.1", "8.8.8.8", "172.32.0.1", "192.0.1.1", "2606:4700:4700::1111", "2001:4860:4860::8888"}) {
			assertTrue(Address.isPublic(InetAddress.getByName(yes)), yes);
		}
	}

	@Test
	void chipsKeepTheirAddress(@TempDir Path dir) {
		Path file = dir.resolve("a/network.txt");
		try (var internet = new Internet(file, null)) {
			Nic a = internet.connect(A);
			assertArrayEquals(new byte[] {2, 5, 10, 0, 0, 2}, a.mac());
			assertThrows(SimException.class, () -> internet.connect(A));
			assertThrows(SimException.class, () -> internet.connect("../x"));
			assertEquals(3, internet.connect(B).mac()[5]);
			a.close();
			internet.connect(A);
		}
		try (var internet = new Internet(file, null)) {
			assertEquals(3, internet.connect(B).mac()[5]);
			assertEquals(2, internet.connect(A).mac()[5]);
		}
	}

	private static byte[] frame(int from, int to, int protocol, byte[] body) {
		var out = java.nio.ByteBuffer.allocate(34 + body.length);
		out.put(new byte[] {2, 5, 10, 0, 0, 1, 2, 5, 10, 0, 0, (byte) from, 8, 0, 0x45, 0}).putShort((short) (20 + body.length));
		out.putInt(0).put((byte) 64).put((byte) protocol).putShort((short) 0).putInt(0x0a000000 | from).putInt(to).put(body);
		return out.array();
	}

	private static byte[] segment(int port, int seq, int ack, int flags, int window, String data) {
		byte[] text = data.getBytes(StandardCharsets.ISO_8859_1);
		return java.nio.ByteBuffer.allocate(20 + text.length).putShort((short) 5000).putShort((short) port).putInt(seq).putInt(ack)
				.put((byte) 0x50).put((byte) flags).putShort((short) window).putInt(0).put(text).array();
	}

	private static byte[] next(Nic nic, long millis) throws InterruptedException {
		for (long end = System.nanoTime() + millis * 1_000_000; System.nanoTime() < end; Thread.sleep(2)) {
			byte[] frame = nic.receive();
			if (frame != null) return frame;
		}
		return null;
	}

	private static String word(int value) {
		return (value >>> 24) + "." + (value >> 16 & 255) + "." + (value >> 8 & 255) + "." + (value & 255);
	}

	/** Addresses, ports and data of the next packet. The checksums have to be right. */
	private static String packet(Nic nic) {
		byte[] frame = nic.receive();
		if (frame == null) return null;
		var in = java.nio.ByteBuffer.wrap(frame);
		int sum = 0;
		for (int i = 14; i < 34; i += 2) sum += in.getShort(i) & 0xffff;
		assertEquals(0xffff, (sum & 0xffff) + (sum >>> 16));
		sum = frame[23] + frame.length - 34;
		for (int i = 26; i < frame.length; i += 2) sum += i + 1 < frame.length ? in.getShort(i) & 0xffff : (frame[i] & 255) << 8;
		assertEquals(0xffff, (sum & 0xffff) + (sum >>> 16));
		assertArrayEquals(new byte[] {2, 5}, new byte[] {frame[0], frame[1]});
		assertEquals(in.getInt(26), in.getInt(8));
		return word(in.getInt(26)) + ":" + (in.getShort(34) & 0xffff) + " " + word(in.getInt(30)) + ":" + (in.getShort(36) & 0xffff)
				+ " " + new String(frame, 54, frame.length - 54, StandardCharsets.ISO_8859_1);
	}

	private static byte[] tcp(int from, int to, int fromPort, int toPort, int flags, String data) {
		byte[] body = segment(toPort, 1, 1, flags, 9000, data);
		java.nio.ByteBuffer.wrap(body).putShort(0, (short) fromPort);
		byte[] frame = frame(from, 0x0a000000 | to, 6, body);
		var out = java.nio.ByteBuffer.wrap(frame);
		out.putInt(2, 0x0a000000 | to);
		int sum = 0;
		for (int i = 14; i < 34; i += 2) sum += out.getShort(i) & 0xffff;
		out.putShort(24, (short) ~((sum & 0xffff) + (sum >>> 16)));
		sum = 6 + body.length;
		for (int i = 26; i < frame.length; i += 2) sum += i + 1 < frame.length ? out.getShort(i) & 0xffff : (frame[i] & 255) << 8;
		sum = (sum & 0xffff) + (sum >>> 16);
		out.putShort(50, (short) ~((sum & 0xffff) + (sum >>> 16)));
		return frame;
	}

	private static byte[] toChip(int from, byte... data) {
		byte[] body = java.nio.ByteBuffer.allocate(8 + data.length).putShort((short) 4000).putShort((short) 1).putShort((short) (8 + data.length)).putShort((short) 0).put(data).array();
		byte[] frame = frame(from, 0x0afffffe, 17, body);
		java.nio.ByteBuffer.wrap(frame).putInt(2, 0x0afffffe);
		return frame;
	}

	@Test
	void onlyCablesConnect() throws Exception {
		try (var internet = new Internet(null, null)) {
			Nic a = internet.connect(A), b = internet.connect(B), m = internet.connect(new java.util.UUID(1, 1).toString());
			byte[] hello = tcp(2, 3, 1000, 80, 2, "hello");
			a.send(hello.clone());
			assertNull(b.receive(), "no cables");
			internet.plug(a, java.util.Map.of("x", false));
			internet.plug(b, java.util.Map.of("y", true));
			a.send(hello.clone());
			assertNull(b.receive(), "different cables");
			// The router is on the other cable as well.
			a.send(frame(2, 0x0a000001, 6, segment(80, 100, 0, 2, 0, "")));
			assertNull(next(a, 50));
			internet.plug(b, java.util.Map.of("x", false, "y", true));
			a.send(hello.clone());
			assertEquals("10.0.0.2:1000 10.0.0.3:80 hello", packet(b));
			a.send(frame(2, 0x0a000001, 6, segment(80, 100, 0, 2, 0, "")));
			assertNull(next(a, 50));
			// A computer between two cables keeps them apart until it passes things on.
			internet.plug(b, java.util.Map.of("y", true));
			internet.plug(m, java.util.Map.of("x", false, "y", true));
			assertEquals(2, internet.count(java.util.Set.of("x")));
			a.send(hello.clone());
			assertNull(b.receive());
			m.send(toChip(4, (byte) 'T', (byte) 0, (byte) 80, (byte) 31, (byte) 152));
			assertEquals(2, m.receive()[42]);
			a.send(hello.clone());
			assertNull(b.receive());
			assertEquals("10.0.0.2:1000 10.0.0.4:8088 hello", packet(m));
			m.send(toChip(4, (byte) 'Q', (byte) 10, (byte) 0, (byte) 0, (byte) 2, (byte) (1000 >> 8), (byte) 1000));
			assertArrayEquals(new byte[] {10, 0, 0, 3, 0, 80}, java.util.Arrays.copyOfRange(m.receive(), 42, 48));
			m.send(tcp(4, 2, 8088, 1000, 18, "forged!"));
			assertEquals("10.0.0.3:80 10.0.0.2:1000 forged!", packet(a));
			// Its own connections, other ports and what goes to the router are left alone.
			m.send(tcp(4, 3, 2000, 80, 2, "mine"));
			assertEquals("10.0.0.4:2000 10.0.0.3:80 mine", packet(b));
			a.send(tcp(2, 3, 1000, 81, 2, "odd"));
			assertEquals("10.0.0.2:1000 10.0.0.3:81 odd", packet(b));
			a.send(frame(2, 0x0a000001, 6, segment(80, 100, 0, 2, 0, "")));
			assertEquals(18, next(a, 1000)[47]);
			assertNull(m.receive());
			m.send(toChip(4, (byte) 'T', (byte) 0, (byte) 0, (byte) 0, (byte) 0));
			a.send(hello.clone());
			assertNull(b.receive());
		}
	}

	/** Loses every third frame on the way, and lets the window close. */
	@Test
	void tcpSurvivesLossAndAClosedWindow() throws Exception {
		try (var internet = new Internet(null, null)) {
			Nic a = internet.connect(A);
			var cable = java.util.Map.of("lan", true);
			internet.plug(a, cable);
			for (int i = 0; i < 40; i++) internet.plug(internet.connect(new java.util.UUID(1, i).toString()), cable);
			int gateway = 0x0a000001;
			// Somebody else's address is not passed on, and an unknown connection is refused.
			a.send(frame(3, gateway, 6, segment(80, 1, 0, 2, 9000, "")));
			assertNull(next(a, 30));
			a.send(frame(2, gateway, 6, segment(80, 1, 7, 16, 9000, "x")));
			assertEquals(4, next(a, 1000)[47]);
			a.send(frame(2, gateway, 6, segment(80, 100, 0, 2, 0, "")));
			byte[] reply = next(a, 1000);
			assertEquals(18, reply[47]);
			int start = java.nio.ByteBuffer.wrap(reply).getInt(38) + 1, expected = start;
			String request = "GET / HTTP/1.1\r\n\r\n";
			a.send(frame(2, gateway, 6, segment(80, 101, start, 16, 0, request)));
			var text = new StringBuilder();
			boolean ended = false;
			int window = 0, lost = 0;
			for (int n = 1; !ended; n++) {
				reply = next(a, 5000);
				assertNotNull(reply, "stalled after " + text.length());
				// The probe of a closed window is answered by opening it.
				if (n > 1) window = 200;
				if (n % 3 == 0) {
					lost++;
					continue;
				}
				var in = java.nio.ByteBuffer.wrap(reply);
				int size = in.getShort(16) - 40;
				assertTrue(size <= Math.max(1, window));
				if (in.getInt(38) == expected) {
					text.append(new String(reply, 54, size, StandardCharsets.ISO_8859_1));
					expected += size;
					if ((reply[47] & 1) != 0) {
						expected++;
						ended = true;
					}
				}
				if (size > 0 || ended) a.send(frame(2, gateway, 6, segment(80, 101 + request.length(), expected, 16, window, "")));
			}
			assertTrue(lost > 2);
			assertTrue(text.toString().endsWith("pc42</a></li>\n</ul>\n"), text.toString());
			assertEquals(41, text.toString().split("<li>").length - 1);
		}
	}

	private static Board computer(ChipFile cpu, String id, Internet internet) throws IOException {
		ChipFile dram = SimulationTest.chip("dram"), nic = SimulationTest.chip("nic");
		assertTrue(nic.nic());
		var design = BoardDesign.EMPTY.withChip(0, cpu.spec()).withChip(1, dram.spec()).withChip(2, nic.spec().withDisk(id))
				.withWire(pin(cpu, 0, "dram"), pin(dram, 1, "dram")).withWire(pin(dram, 1, "dram"), pin(nic, 2, "bus"))
				.withConnector(0, new Connector(0, pin(cpu, 0, "keys"), 0, 64))
				.withConnector(1, new Connector(1, pin(cpu, 0, "screen"), 0, 41));
		return Board.link(design, spec -> spec.hash().equals(cpu.spec().hash()) ? cpu : spec.hash().equals(dram.spec().hash()) ? dram : nic,
				(spec, bytes) -> fail("no SSD"), spec -> internet.connect(spec.disk()));
	}

	private static void plug(Internet internet, Board board, java.util.Map<String, Boolean> cables) {
		board.nics().forEach(nic -> internet.plug(nic, cables));
	}

	private static PinRef pin(ChipFile file, int slot, String name) {
		return new PinRef(slot, file.spec().pins().stream().map(ChipSpec.Pin::name).toList().indexOf(name));
	}

	private static List<String> screen(Board board) {
		var console = board.processors().getFirst().console();
		var lines = new ArrayList<String>();
		for (int row = 0; row < 32; row++) lines.add(console.line(row));
		return lines;
	}

	/** Types on the first computer while all of them run, until a line on its screen matches. */
	private static void shell(List<Board> boards, String line, String expected) throws InterruptedException {
		String typed = line.isEmpty() ? "" : "clear;" + line + "\r";
		int[][] frames = {new int[65536]};
		int sent = 0;
		long end = System.nanoTime() + 25_000_000_000L;
		for (int tick = 0; System.nanoTime() < end; tick++) {
			for (Board board : boards) {
				boolean first = board == boards.getFirst();
				board.circuit().setInput(0, first && sent < typed.length() && tick % 2 == 0 ? keys(typed.charAt(sent++)) : 0);
				board.runProcessors(frames, System.nanoTime() + 40_000_000);
			}
			if (sent == typed.length() && screen(boards.getFirst()).stream().anyMatch(l -> l.matches(expected))) return;
			// The real internet does not run on ticks.
			Thread.sleep(1);
		}
		fail(line + "\n" + String.join("\n", screen(boards.getFirst())));
	}

	private static long keys(char c) {
		long shift = 1L << Keys.SHIFT;
		return switch (c) {
			case ' ' -> 1L << Keys.SPACE;
			case '\r' -> 1L << Keys.ENTER;
			case '/' -> 1L << Keys.SLASH;
			case '.' -> 1L << Keys.PERIOD;
			case ';' -> 1L << Keys.SEMICOLON;
			case ':' -> shift | 1L << Keys.SEMICOLON;
			case '-' -> 1L << Keys.MINUS;
			case '=' -> 1L << Keys.EQUALS;
			case ',' -> 1L << Keys.COMMA;
			case '\\' -> 1L << Keys.BACKSLASH;
			case '#' -> shift | 1L << Keys.DIGIT_0 + 3;
			case '&' -> shift | 1L << Keys.DIGIT_0 + 7;
			case '[' -> 1L << Keys.LEFT_BRACKET;
			case ']' -> 1L << Keys.RIGHT_BRACKET;
			case '|' -> shift | 1L << Keys.BACKSLASH;
			case '>' -> shift | 1L << Keys.PERIOD;
			default -> c >= 'A' && c <= 'Z' ? shift | 1L << c - 'A' : 1L << (c >= 'a' ? c - 'a' : Keys.DIGIT_0 + c - '0');
		};
	}

	/** Two computers and a stand-in for the real internet on this machine. */
	@Test
	void linuxOnTheInternet() throws Exception {
		Path path = Path.of("examples/sv32-linux/LinuxSv32.chip");
		Assumptions.assumeTrue(Files.isRegularFile(path));
		ChipFile cpu = ChipFile.read(Files.readAllBytes(path));
		HttpServer outside = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		byte[] big = new byte[300_000];
		new java.util.Random(5).nextBytes(big);
		outside.createContext("/", exchange -> {
			String at = exchange.getRequestURI().getPath();
			byte[] body = at.equals("/big") ? big : ("<title>t</title><p>real &amp; " + exchange.getRequestHeaders().getFirst("Host").split(":")[0] + "</p>").getBytes();
			if (at.equals("/moved")) {
				exchange.getResponseHeaders().add("Location", "/");
				exchange.sendResponseHeaders(302, -1);
			} else {
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
			exchange.close();
		});
		outside.start();
		int port = outside.getAddress().getPort();
		String sum = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest(big));
		try (var internet = new Internet(null, address -> address.isLoopbackAddress() && address.getAddress().length == 4);
				Board one = computer(cpu, A, internet); Board two = computer(cpu, B, internet);
				Board middle = computer(cpu, "00000000-0000-0000-0000-00000000000c", internet)) {
			plug(internet, one, java.util.Map.of("left", true));
			plug(internet, two, java.util.Map.of("left", true));
			plug(internet, middle, java.util.Map.of("left", true, "right", false));
			assertThrows(SimException.class, () -> computer(cpu, A, internet));
			if (Boolean.getBoolean("semiconductor.aot")) assertTrue(one.processors().getFirst().core().awaitNative());
			var both = List.of(one, two);
			shell(both, "", "sv32 #.*");
			for (int i = 0; i < 100; i++) for (Board board : List.of(two, middle)) board.runProcessors(new int[][] {new int[65536]}, System.nanoTime() + 40_000_000);
			shell(both, "addr", "IPv7 fd05::2.0");
			// In the game, by every kind of address.
			for (String name : new String[] {"pc3", "10.0.0.3", "10.0.0.3.0", "fd05::3", "fd05::3.0"}) {
				shell(both, "ping -c 1 " + name + " | grep loss", "1 packets transmitted, 1 packets received, 0% packet loss");
			}
			shell(both, "web http://pc3/", "pc3");
			shell(both, "web http://[fd05::3.0]/index.html", "Edit /www/index.html on pc3 .*");
			shell(both, "curl -I http://10.0.0.3.0/", "HTTP/1.1 200 OK");
			shell(both, "curl -s http://[fd05::3]/ | head -c 12", "<h1>pc3</h1>.*");
			shell(both, "wget -q -O - http://[fd05::3.0]/ | head -c 12", "<h1>pc3</h1>.*");
			shell(both, "web http://router/", "\\* pc3");
			// The web server's settings.
			shell(both, "nginx -t 2>&1 | tail -n 1", "nginx: configuration file /etc/nginx/nginx.conf test is successf");
			shell(both, "sed -i s,#.location./pc3,location\\ /pc3, /etc/nginx/nginx.conf; nginx -s reload; sleep 2; curl -s http://pc2/pc3/ | head -c 12", "<h1>pc3</h1>.*");
			// Outside: IPv5 with programs that never heard of it, and the router's ehttp.
			shell(both, "web http://127.0.0.1.1:" + port + "/", "real & 127.0.0.1.1");
			shell(both, "web ehttp://127.0.0.1.1:" + port + "/moved", "real & 127.0.0.1");
			shell(both, "web ehttp://localhost:" + port + "/", "real & localhost");
			shell(both, "curl -s http://127.0.0.1.1:" + port + "/big | md5sum", sum + ".*");
			shell(both, "curl -s ehttp://localhost:" + port + "/big | md5sum", sum + ".*");
			shell(both, "curl http://127.0.0.1.2/", "curl: Could not resolve host: 127.0.0.1.2");
			shell(both, "ping -c 1 127.0.0.1.1 | grep loss", "1 packets transmitted, 1 packets received, 0% packet loss");
			shell(both, "wget -q -O - http://127.0.0.1.1:" + port + "/big | md5sum", sum + ".*");
			shell(both, "wget -q -O - ehttp://127.0.0.1.1:" + port + "/big | md5sum", sum + ".*");
			// Not allowed, or not there.
			shell(both, "wget -O - ehttp://127.0.0.1:" + port + "/", ".*502.*");
			shell(both, "wget -O - http://127.0.0.1.2/", ".*bad address.*");
			shell(both, "ping -c 1 1.1.1.1.1", ".*bad address.*");
			shell(both, "ping -c 1 1.1.1.1 | grep loss", ".*100% packet loss");
			// Somebody gets in between, and the cable without a router is no way out by itself.
			plug(internet, two, java.util.Map.of("right", false));
			shell(both, "ping -c 1 10.0.0.3 | grep loss", ".*100% packet loss");
			shell(List.of(middle, one, two), "mitm -r pc3 hacked", "In the middle. Showing http on port 80.*");
			shell(List.of(one, two, middle), "web http://pc3/", "hacked");
			shell(List.of(one, two, middle), "curl -s -d pw=1234 http://10.0.0.3/ | grep -c Allowed", "2");
			assertTrue(screen(middle).stream().anyMatch(l -> l.equals("pc2 > pc3  GET /  200 72") || l.startsWith("pc2 > pc3  GET /  200 ")), String.join("\n", screen(middle)));
			assertTrue(screen(middle).contains("  > pw=1234"), String.join("\n", screen(middle)));
			// Not what goes to the router.
			shell(List.of(two, one, middle), "curl -s ehttp://localhost:" + port + "/", ".*real &amp; localhost.*");
			assertFalse(String.join("", screen(middle)).contains("localhost"));
			plug(internet, two, java.util.Map.of("left", true));
			// Saved and loaded, the network goes on.
			long[] state = one.saveState();
			one.close();
			try (Board again = computer(cpu, A, internet)) {
				again.loadState(state);
				plug(internet, again, java.util.Map.of("left", true));
				assertArrayEquals(state, again.saveState());
				shell(List.of(again, two), "web http://pc3/ | grep pc3 | head -n 1", "pc3");
			}
		} finally {
			outside.stop(0);
		}
	}
}
