/*
 * Copyright (c) 2026 CARLOS EMR Project Contributors. All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.carlos_emr.drugref2026.util;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.Logger;

/**
 * The set of client addresses allowed to call DrugRef: every loopback address, plus the IP
 * addresses and CIDR ranges an operator lists.
 *
 * <p>DrugRef speaks unauthenticated XML-RPC, so the network address of the caller is its only
 * access control. Both deployments CARLOS ships call it over loopback (the Debian package runs it
 * inside the EMR's own Tomcat; carlos-podman runs it in the EMR's pod, sharing its network
 * namespace), which is why loopback needs no configuration and everything else does.</p>
 *
 * <p>Only address literals are accepted, in the list and from the peer: a host name would need a
 * DNS lookup per request and would trust whatever the resolver answered. An entry that cannot be
 * parsed is logged and skipped, so a typo narrows access rather than widening it. The address
 * checked is the one the container reports, which is the forwarded client address where a
 * RemoteIpValve trusts the proxy in front.</p>
 *
 * @since 2026-12-04
 */
public final class RemoteAddressAllowlist {

    private static final Logger logger = MiscUtils.getLogger();

    private static final Pattern DOTTED_QUAD =
            Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");

    /** Longest client address {@link #forLog} reproduces; a textual IPv6 literal with a zone fits. */
    private static final int MAX_LOGGED_ADDRESS = 64;

    private final List<Range> ranges;

    private RemoteAddressAllowlist(List<Range> ranges) {
        this.ranges = List.copyOf(ranges);
    }

    /**
     * Builds an allowlist of loopback plus the configured entries.
     *
     * @param configured IP addresses and CIDR ranges ({@code 10.0.0.0/8}, {@code fd00::/8},
     *                   {@code 192.0.2.7}) separated by commas and/or whitespace; {@code null}
     *                   or blank for loopback only
     * @return the allowlist; never {@code null}
     */
    public static RemoteAddressAllowlist loopbackAnd(String configured) {
        List<Range> ranges = new ArrayList<>();
        if (configured != null) {
            for (String entry : configured.trim().split("[,\\s]+")) {
                if (entry.isEmpty()) {
                    continue;
                }
                Range range = Range.parse(entry);
                if (range == null) {
                    logger.error("DrugRef: ignoring remote address entry [" + entry + "]: expected an IP"
                            + " address or a CIDR range such as 10.0.0.0/8 (host names are not accepted;"
                            + " an IPv4-mapped range such as ::ffff:10.0.0.0/104 needs a prefix of 96 to 128)");
                } else {
                    ranges.add(range);
                }
            }
        }
        return new RemoteAddressAllowlist(ranges);
    }

    /**
     * @param remoteAddress the client address as the container reports it
     *                      ({@code ServletRequest.getRemoteAddr()})
     * @return whether that address is loopback or inside a configured range; {@code false} for
     *         anything that is not an IP address literal
     */
    public boolean allows(String remoteAddress) {
        InetAddress peer = parseLiteral(remoteAddress);
        if (peer == null) {
            return false;
        }
        if (peer.isLoopbackAddress()) {
            return true;
        }
        byte[] address = peer.getAddress();
        for (Range range : ranges) {
            if (range.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The client address as it may appear in a log line.
     *
     * <p>{@code getRemoteAddr()} is normally an address literal, but behind a RemoteIpValve it is
     * whatever the trusted proxy forwarded in {@code X-Forwarded-For}, and Tomcat does not check
     * that it is an address: spaces and words pass through, enough to make one log line read as
     * two. So every character an address literal cannot contain (anything but ASCII letters and
     * digits, {@code . : % [ ] - _}) becomes {@code ?}, and the text is cut to
     * {@value #MAX_LOGGED_ADDRESS} characters.</p>
     *
     * @param remoteAddress the client address as the container reports it; may be {@code null}
     * @return the address unchanged if it is a plain literal, otherwise its neutralised form
     */
    public static String forLog(String remoteAddress) {
        if (remoteAddress == null) {
            return "(none)";
        }
        int length = Math.min(remoteAddress.length(), MAX_LOGGED_ADDRESS);
        StringBuilder loggable = new StringBuilder(length + 3);
        for (int i = 0; i < length; i++) {
            char c = remoteAddress.charAt(i);
            boolean literalChar = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || ".:%[]-_".indexOf(c) >= 0;
            loggable.append(literalChar ? c : '?');
        }
        if (remoteAddress.length() > MAX_LOGGED_ADDRESS) {
            loggable.append("...");
        }
        return loggable.toString();
    }

    /** The effective list, as operators should see it in the startup log. */
    @Override
    public String toString() {
        StringJoiner joiner = new StringJoiner(", ");
        joiner.add("loopback");
        for (Range range : ranges) {
            joiner.add(range.text());
        }
        return joiner.toString();
    }

    /**
     * Parses an IPv4 or IPv6 address literal without ever resolving a name.
     *
     * <p>{@link InetAddress#getByName} falls back to DNS for anything it does not read as a
     * literal, including out-of-range dotted quads such as {@code 999.1.1.1}. IPv4 is therefore
     * parsed here. IPv6 is handed to the JDK only when it contains a colon, holds nothing but hex
     * digits, colons and dots, and starts with a hex digit or a colon: the JDK parses such text as
     * a literal or throws, and never looks it up. (It would resolve text starting with anything
     * else, such as {@code .:}, as a host name.) An IPv4-mapped IPv6 address comes back as the
     * IPv4 address it carries, so IPv4 ranges cover it.</p>
     *
     * @return the address, or {@code null} if {@code text} is not an address literal
     */
    static InetAddress parseLiteral(String text) {
        String literal = literalText(text);
        if (literal == null) {
            return null;
        }
        try {
            if (literal.indexOf(':') >= 0) {
                for (int i = 0; i < literal.length(); i++) {
                    char c = literal.charAt(i);
                    if (!isHexDigit(c) && c != ':' && c != '.') {
                        return null;
                    }
                }
                // Mirrors the JDK's own test for "try this as a literal": anything else goes to DNS.
                char first = literal.charAt(0);
                if (!isHexDigit(first) && first != ':') {
                    return null;
                }
                return InetAddress.getByName(literal);
            }
            Matcher quad = DOTTED_QUAD.matcher(literal);
            if (!quad.matches()) {
                return null;
            }
            byte[] octets = new byte[4];
            for (int i = 0; i < 4; i++) {
                int octet = Integer.parseInt(quad.group(i + 1));
                if (octet > 255) {
                    return null;
                }
                octets[i] = (byte) octet;
            }
            return InetAddress.getByAddress(octets);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /**
     * The address part of {@code text}: trimmed, without surrounding brackets or a {@code %zone}
     * suffix. Both {@link #parseLiteral} and the IPv4-mapped prefix rule read this, never the raw
     * text, so a colon inside a zone cannot make an IPv4 entry look like IPv6.
     *
     * @return the address text, or {@code null} if nothing is left or a zone follows text with no
     *         colon (a zone belongs to an IPv6 address only)
     */
    private static String literalText(String text) {
        if (text == null) {
            return null;
        }
        String literal = text.trim();
        if (literal.length() > 2 && literal.startsWith("[") && literal.endsWith("]")) {
            literal = literal.substring(1, literal.length() - 1);
        }
        int zone = literal.indexOf('%');
        if (zone >= 0) {
            literal = literal.substring(0, zone);
            if (literal.indexOf(':') < 0) {
                return null;
            }
        }
        return literal.isEmpty() ? null : literal;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    /** One configured entry: a network address and how many leading bits of it must match. */
    private record Range(String text, byte[] network, int prefixLength) {

        static Range parse(String entry) {
            int slash = entry.indexOf('/');
            String addressText = slash < 0 ? entry : entry.substring(0, slash);
            InetAddress address = parseLiteral(addressText);
            if (address == null) {
                return null;
            }
            byte[] network = address.getAddress();
            int prefixLength = network.length * 8;
            if (slash >= 0) {
                String bits = entry.substring(slash + 1);
                if (!bits.matches("\\d{1,3}")) {
                    return null;
                }
                int written = Integer.parseInt(bits);
                if (network.length == 4 && literalText(addressText).indexOf(':') >= 0) {
                    // An IPv4-mapped IPv6 literal (::ffff:a.b.c.d) parses to the IPv4 address it
                    // carries, but its prefix was written in IPv6 bits: /96 to /128 cover the mapped
                    // block and become /0 to /32. A shorter prefix reaches past ::ffff:0:0/96 into
                    // other IPv6 space, so the entry is refused rather than read as an IPv4 prefix.
                    if (written < 96 || written > 128) {
                        return null;
                    }
                    written -= 96;
                }
                if (written > prefixLength) {
                    return null;
                }
                prefixLength = written;
            }
            return new Range(entry, network, prefixLength);
        }

        boolean contains(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            int wholeBytes = prefixLength / 8;
            for (int i = 0; i < wholeBytes; i++) {
                if (address[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) {
                return true;
            }
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            return (address[wholeBytes] & mask) == (network[wholeBytes] & mask);
        }
    }
}
