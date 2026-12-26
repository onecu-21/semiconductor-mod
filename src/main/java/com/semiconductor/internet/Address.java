package com.semiconductor.internet;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * An address of any version. IPv4 and IPv6 reach computers in the world. IPv5 is IPv4 and
 * IPv7 is IPv6 with one more byte, the network: {@link #WORLD} or {@link #OUTSIDE}.
 */
public record Address(byte[] bytes, int network) {
	public static final int WORLD = 0;
	public static final int OUTSIDE = 1;
	/** The network of IPv4 and IPv6, which have no byte for it. */
	private static final int NONE = -1;

	public int version() {
		return (bytes.length == 4 ? 4 : 6) + (network == NONE ? 0 : 1);
	}

	public boolean outside() {
		return network == OUTSIDE;
	}

	/** The number of the computer in the world, or -1. */
	public int host() {
		if (network > WORLD) return -1;
		byte[] prefix = bytes.length == 4 ? new byte[] {10, 0} : new byte[] {(byte) 0xfd, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
		if (!Arrays.equals(prefix, Arrays.copyOf(bytes, prefix.length))) return -1;
		return (bytes[bytes.length - 2] & 255) << 8 | bytes[bytes.length - 1] & 255;
	}

	public InetAddress real() {
		try {
			return InetAddress.getByAddress(bytes);
		} catch (UnknownHostException e) {
			throw new AssertionError(e);
		}
	}

	/** Reads {@code 10.0.0.2}, {@code 10.0.0.2.0}, {@code fd05::2} and {@code fd05::2.0}. Null for anything else. */
	public static Address parse(String text) {
		if (text.isEmpty() || text.length() > 64) return null;
		int network = NONE;
		if (text.indexOf(':') < 0) {
			String[] parts = text.split("\\.", -1);
			if (parts.length != 4 && parts.length != 5) return null;
			byte[] bytes = new byte[4];
			for (int i = 0; i < parts.length; i++) {
				int value = octet(parts[i]);
				if (value < 0) return null;
				if (i < 4) bytes[i] = (byte) value;
				else network = value;
			}
			return new Address(bytes, network);
		}
		int dot = text.indexOf('.');
		if (dot >= 0) {
			network = octet(text.substring(dot + 1));
			if (network < 0) return null;
			text = text.substring(0, dot);
		}
		byte[] bytes = sixteen(text);
		return bytes == null ? null : new Address(bytes, network);
	}

	private static int octet(String text) {
		if (!text.matches("0|[1-9][0-9]{0,2}")) return -1;
		int value = Integer.parseInt(text);
		return value < 256 ? value : -1;
	}

	private static byte[] sixteen(String text) {
		int gap = text.indexOf("::");
		if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) return null;
		String[] left = groups(gap < 0 ? text : text.substring(0, gap));
		String[] right = groups(gap < 0 ? "" : text.substring(gap + 2));
		int count = left.length + right.length;
		if (gap < 0 ? count != 8 : count > 7) return null;
		byte[] bytes = new byte[16];
		for (int i = 0; i < count; i++) {
			String group = i < left.length ? left[i] : right[i - left.length];
			if (!group.matches("[0-9a-fA-F]{1,4}")) return null;
			int value = Integer.parseInt(group, 16);
			int at = i < left.length ? i : 8 - count + i;
			bytes[at * 2] = (byte) (value >> 8);
			bytes[at * 2 + 1] = (byte) value;
		}
		return bytes;
	}

	private static String[] groups(String text) {
		return text.isEmpty() ? new String[0] : text.split(":", -1);
	}

	/**
	 * Whether an address on the real internet is public. Private ones would let players
	 * reach into the network that the game runs in.
	 */
	public static boolean isPublic(InetAddress address) {
		if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
				|| address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
		byte[] b = address.getAddress();
		int first = b[0] & 255, second = b[1] & 255, third = b[2] & 255;
		if (b.length == 4) {
			return first != 0 && first < 240 && !(first == 100 && (second & 0xc0) == 64)
					&& !(first == 192 && second == 0 && (third == 0 || third == 2)) && !(first == 192 && second == 88 && third == 99)
					&& !(first == 198 && (second & 0xfe) == 18) && !(first == 198 && second == 51 && third == 100)
					&& !(first == 203 && second == 0 && third == 113);
		}
		// Only global unicast, without the ranges that carry an IPv4 address inside.
		return (first & 0xe0) == 0x20 && !(first == 0x20 && second == 2)
				&& !(first == 0x20 && second == 1 && (third < 2 || third == 0x0d && (b[3] & 255) == 0xb8));
	}
}
