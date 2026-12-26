package com.semiconductor.internet;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * The gateway's web server: a page about the network, and the way out for {@code ehttp://} and
 * {@code ehttps://}. It does the encryption, which would take a computer in the game too long,
 * and follows redirects, since those often lead from one to the other.
 */
final class Web {
	static final int PLAIN = 8080;
	static final int SECURE = 8443;
	private static final int MAX_HEAD = 65536;
	private static final int MAX_BODY = 1 << 20;
	private static final int REDIRECTS = 5;
	private static final int READ_MILLIS = 20_000;
	private static final Set<String> NOT_FORWARDED = Set.of("host", "connection", "proxy-connection", "keep-alive", "content-length",
			"transfer-encoding", "accept-encoding", "te", "upgrade", "expect");

	private final Gateway gateway;
	private final Tcp connection;

	Web(Gateway gateway, Tcp connection) {
		this.gateway = gateway;
		this.connection = connection;
	}

	void serve() throws IOException {
		connection.accept();
		var input = new BufferedInputStream(connection.input);
		List<String> head = head(input);
		String[] request = head.isEmpty() ? new String[0] : head.getFirst().split(" ");
		if (request.length != 3) {
			respond(400, "Bad request");
		} else if (connection.port == 80) {
			var page = new StringBuilder("<h1>Router</h1>\n<p>Real internet: " + (gateway.outside() ? "on" : "off") + "</p>\n<ul>\n");
			for (int number : gateway.online(connection.host)) page.append("<li><a href=\"http://pc%d/\">pc%<d</a></li>\n".formatted(number));
			respond(200, page.append("</ul>").toString());
		} else if (!gateway.outside()) {
			respond(403, "This server does not allow the real internet.");
		} else {
			try {
				fetch(request[0], request[1], head, input);
			} catch (IOException | IllegalArgumentException e) {
				respond(502, "Cannot get " + escape(request[1]) + ": " + escape(String.valueOf(e.getMessage())));
			}
		}
		connection.output.close();
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;");
	}

	private void respond(int status, String body) throws IOException {
		byte[] bytes = (body + "\n").getBytes(StandardCharsets.UTF_8);
		String reason = status == 200 ? "OK" : status == 403 ? "Forbidden" : status == 400 ? "Bad Request" : "Bad Gateway";
		connection.output.write(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
				+ bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
		connection.output.write(bytes);
	}

	/** The lines up to the empty one. */
	private static List<String> head(InputStream input) throws IOException {
		var lines = new ArrayList<String>();
		var line = new ByteArrayOutputStream();
		for (int total = 0; ; total++) {
			int c = input.read();
			if (c < 0 || total > MAX_HEAD) throw new IOException("incomplete header");
			if (c == '\n') {
				String text = line.toString(StandardCharsets.ISO_8859_1).stripTrailing();
				if (text.isEmpty()) return lines;
				lines.add(text);
				line.reset();
			} else {
				line.write(c);
			}
		}
	}

	private static String field(List<String> head, String name) {
		for (String line : head.subList(1, head.size())) {
			int colon = line.indexOf(':');
			if (colon > 0 && line.substring(0, colon).equalsIgnoreCase(name)) return line.substring(colon + 1).strip();
		}
		return null;
	}

	private void fetch(String method, String target, List<String> head, InputStream input) throws IOException {
		if (!Set.of("GET", "HEAD", "POST", "PUT", "DELETE").contains(method)) throw new IOException("unsupported method");
		String size = field(head, "Content-Length");
		int length = size == null ? 0 : Integer.parseInt(size);
		if (length < 0 || length > MAX_BODY) throw new IOException("request too large");
		byte[] body = input.readNBytes(length);
		if (!target.startsWith("http://")) throw new IOException("not a web address");
		String url = connection.port == SECURE ? "https" + target.substring(4) : target;
		for (int hop = 0; hop <= REDIRECTS; hop++) {
			url = attempt(method, url, head, body, hop > 0);
			if (url == null) return;
		}
		throw new IOException("too many redirects");
	}

	/** Passes on the answer and returns null, or returns where it redirects to. */
	private String attempt(String method, String url, List<String> head, byte[] body, boolean redirected) throws IOException {
		boolean secure = url.startsWith("https://");
		if (!secure && !url.startsWith("http://")) throw new IOException("not a web address");
		int start = secure ? 8 : 7;
		int slash = start;
		while (slash < url.length() && "/?#".indexOf(url.charAt(slash)) < 0) slash++;
		String authority = url.substring(start, slash);
		String path = url.substring(slash).replaceFirst("#.*", "");
		if (!path.startsWith("/")) path = "/" + path;
		if (path.chars().anyMatch(c -> c <= ' ') || authority.indexOf('@') >= 0) throw new IOException("not a web address");
		int port = secure ? 443 : 80;
		String host = authority;
		int colon = authority.lastIndexOf(':');
		if (colon > authority.lastIndexOf(']') && colon >= 0) {
			host = authority.substring(0, colon);
			port = Integer.parseInt(authority.substring(colon + 1));
		}
		if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
		if (host.endsWith(".v7")) host = host.substring(0, host.length() - 3).replace('-', ':');
		// IPv5 and IPv7 addresses go out as the IPv4 or IPv6 one inside.
		Address literal = Address.parse(host);
		InetAddress address;
		if (literal != null) {
			if (!redirected && !literal.outside()) throw new IOException("that address is in the game; use http://");
			address = literal.real();
			host = address.getHostAddress();
			if (address.getAddress().length == 16) host = "[" + host + "]";
		} else {
			if (!host.matches("[A-Za-z0-9._-]+")) throw new IOException("not a web address");
			address = gateway.lookup(host);
			if (address == null) throw new IOException("no such computer");
		}
		try (Socket plain = gateway.connect(address, port)) {
			plain.setSoTimeout(READ_MILLIS);
			Socket socket = secure ? secure(plain, host, port) : plain;
			var request = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: " + host
					+ (port == (secure ? 443 : 80) ? "" : ":" + port) + "\r\nConnection: close\r\nAccept-Encoding: identity\r\n");
			for (String line : head.subList(1, head.size())) {
				String name = line.substring(0, Math.max(0, line.indexOf(':'))).toLowerCase(Locale.ROOT);
				// What was meant for the first server is not for where it redirects to.
				boolean secret = redirected && (name.equals("authorization") || name.equals("cookie"));
				if (!name.isEmpty() && !NOT_FORWARDED.contains(name) && !secret) request.append(line).append("\r\n");
			}
			if (body.length > 0 || method.startsWith("P")) request.append("Content-Length: ").append(body.length).append("\r\n");
			var output = socket.getOutputStream();
			output.write(request.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
			output.write(body);
			output.flush();
			var input = new BufferedInputStream(socket.getInputStream(), 16384);
			List<String> answer = head(input);
			String status = answer.isEmpty() ? "" : answer.getFirst().replaceFirst("^HTTP/1\\.[01] ", "");
			String location = field(answer.isEmpty() ? List.of("") : answer, "Location");
			if (status.matches("30[12378].*") && location != null && (method.equals("GET") || method.equals("HEAD"))) {
				return URI.create(url.replaceFirst("#.*", "")).resolve(location).toString();
			}
			if (status.isEmpty()) throw new IOException("not a web server");
			var reply = new StringBuilder();
			for (String line : answer) {
				if (!line.regionMatches(true, 0, "Connection:", 0, 11)) reply.append(line).append("\r\n");
			}
			connection.output.write(reply.append("Connection: close\r\n\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
			input.transferTo(connection.output);
			return null;
		}
	}

	/** Checks that the certificate belongs to the name. */
	private static Socket secure(Socket plain, String host, int port) throws IOException {
		var socket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, host, port, true);
		SSLParameters parameters = socket.getSSLParameters();
		parameters.setEndpointIdentificationAlgorithm("HTTPS");
		socket.setSSLParameters(parameters);
		socket.startHandshake();
		return socket;
	}
}
