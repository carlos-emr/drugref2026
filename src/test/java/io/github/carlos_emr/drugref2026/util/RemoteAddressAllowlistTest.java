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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The address rule DrugrefService applies to every XML-RPC caller: loopback always, plus the
 * CIDR ranges an operator lists. Addresses arrive as the container reports them
 * ({@code request.getRemoteAddr()}), so IPv6 comes in Tomcat's long form.
 */
@DisplayName("RemoteAddressAllowlist")
class RemoteAddressAllowlistTest {

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "127.8.9.10", "0:0:0:0:0:0:0:1", "::1", "::ffff:127.0.0.1"})
    @DisplayName("should admit every loopback form when nothing is configured")
    void shouldAllowLoopback_whenNothingConfigured(String peer) {
        assertThat(RemoteAddressAllowlist.loopbackAnd(null).allows(peer)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "172.17.0.3", "192.168.1.20", "203.0.113.7",
            "fe80:0:0:0:0:0:0:1", "fd00:0:0:0:0:0:0:5", "0.0.0.0"})
    @DisplayName("should refuse every other address when nothing is configured")
    void shouldRefuseOtherAddresses_whenNothingConfigured(String peer) {
        assertThat(RemoteAddressAllowlist.loopbackAnd("").allows(peer)).isFalse();
    }

    @Test
    @DisplayName("should admit addresses inside a configured IPv4 range and nothing outside it")
    void shouldAllowAddressesInRange_withIpv4Cidr() {
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd("172.16.0.0/12");

        assertThat(allowlist.allows("172.16.0.1")).isTrue();
        assertThat(allowlist.allows("172.31.255.254")).isTrue();
        assertThat(allowlist.allows("172.32.0.1")).isFalse();
        assertThat(allowlist.allows("172.15.255.255")).isFalse();
        assertThat(allowlist.allows("127.0.0.1")).isTrue();
    }

    @Test
    @DisplayName("should admit addresses inside a configured IPv6 range")
    void shouldAllowAddressesInRange_withIpv6Cidr() {
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd("fd00::/8");

        assertThat(allowlist.allows("fd12:3456:0:0:0:0:0:9")).isTrue();
        assertThat(allowlist.allows("fe80:0:0:0:0:0:0:1")).isFalse();
    }

    @Test
    @DisplayName("should admit IPv4 peers that the container reports as IPv4-mapped IPv6")
    void shouldMatchIpv4Range_forMappedIpv6Peer() {
        assertThat(RemoteAddressAllowlist.loopbackAnd("10.0.0.0/8").allows("::ffff:10.1.2.3")).isTrue();
    }

    @Test
    @DisplayName("should read an IPv4-mapped IPv6 range's prefix in IPv6 bits, as written")
    void shouldMatchMappedRange_whenPrefixIsWrittenInIpv6Bits() {
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd("::ffff:192.0.2.0/120, [::ffff:10.0.0.0]/104");

        assertThat(allowlist.allows("192.0.2.7")).isTrue();
        assertThat(allowlist.allows("::ffff:192.0.2.200")).isTrue();
        assertThat(allowlist.allows("192.0.3.1")).isFalse();
        assertThat(allowlist.allows("10.250.1.2")).isTrue();
        assertThat(allowlist.allows("11.0.0.1")).isFalse();
        assertThat(allowlist).hasToString("loopback, ::ffff:192.0.2.0/120, [::ffff:10.0.0.0]/104");
    }

    @Test
    @DisplayName("should keep an exact IPv4-mapped address and its /128 working as the one IPv4 address")
    void shouldMatchExactMappedAddress_withOrWithoutFullPrefix() {
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd("::ffff:192.0.2.7 ::ffff:198.51.100.9/128");

        assertThat(allowlist.allows("192.0.2.7")).isTrue();
        assertThat(allowlist.allows("198.51.100.9")).isTrue();
        assertThat(allowlist.allows("192.0.2.8")).isFalse();
        assertThat(allowlist.allows("198.51.100.10")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"::ffff:192.0.2.0/24", "::ffff:192.0.2.0/0", "::ffff:192.0.2.0/95", "::ffff:192.0.2.0/129"})
    @DisplayName("should skip an IPv4-mapped range whose prefix is not 96 to 128 rather than guess what it meant")
    void shouldIgnoreMappedRange_whenPrefixIsOutsideMappedBlock(String entry) {
        // Under /96 the IPv6 range reaches past ::ffff:0:0/96 into other IPv6 space; reading the
        // number as an IPv4 prefix instead would silently admit a different range than written.
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd(entry);

        assertThat(allowlist).hasToString("loopback");
        assertThat(allowlist.allows("192.0.2.7")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"192.0.2.7%zone:1/96", "192.0.2.7%eth0", "192.0.2.0%eth0/24", "[192.0.2.7%a:b]/128"})
    @DisplayName("should skip an IPv4 entry that carries a zone, whose colon must not make it read as mapped IPv6")
    void shouldIgnoreEntry_whenIpv4LiteralCarriesZone(String entry) {
        // A zone belongs to IPv6 text only. Read as "192.0.2.7" plus a mapped-IPv6 prefix, the
        // first entry would become 0.0.0.0/0 and admit every IPv4 caller.
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd(entry);

        assertThat(allowlist).hasToString("loopback");
        assertThat(allowlist.allows("198.51.100.1")).isFalse();
        assertThat(allowlist.allows("192.0.2.7")).isFalse();
    }

    @Test
    @DisplayName("should match a bare address exactly and accept commas and spaces between entries")
    void shouldMatchExactAddress_whenEntryHasNoPrefix() {
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd(" 10.0.0.7 , 10.0.0.9  192.0.2.1");

        assertThat(allowlist.allows("10.0.0.7")).isTrue();
        assertThat(allowlist.allows("10.0.0.9")).isTrue();
        assertThat(allowlist.allows("192.0.2.1")).isTrue();
        assertThat(allowlist.allows("10.0.0.8")).isFalse();
    }

    @Test
    @DisplayName("should skip an invalid entry without widening access, and keep the valid ones")
    void shouldIgnoreInvalidEntries_withoutWideningAccess() {
        RemoteAddressAllowlist allowlist = RemoteAddressAllowlist.loopbackAnd(
                "10.0.0.0/33,carlos,999.1.1.1/8,192.168.7.0/24,10.0.0.0/x,/8");

        assertThat(allowlist.allows("192.168.7.40")).isTrue();
        assertThat(allowlist.allows("10.0.0.1")).isFalse();
        assertThat(allowlist.allows("999.1.1.1")).isFalse();
        assertThat(allowlist.allows("127.0.0.1")).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "carlos", "999.1.1.1", "1234", "abc", "10.0.0", "not an address"})
    @DisplayName("should refuse a peer that is not an address literal, without resolving it")
    void shouldRefusePeer_whenNotAnAddressLiteral(String peer) {
        RecordingResolverProvider.assertInstalled();

        // "localhost" resolves to loopback: admitting it would mean a DNS lookup on every request
        // and trusting whatever the resolver says. The container only ever reports literals.
        RemoteAddressAllowlist everyone = RemoteAddressAllowlist.loopbackAnd("0.0.0.0/0");

        List<String> resolved = RecordingResolverProvider.lookupsDuring(
                () -> assertThat(everyone.allows(peer)).isFalse());

        assertThat(resolved).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {".:", ".::1", ".1:2:3:4", "..::", "1.2.3.4:5", "abc::def::1", "fff:"})
    @DisplayName("should never hand the resolver colon-bearing text, as entry or as peer, even when it is no address")
    void shouldNeverResolveName_whenColonTextIsNotAnAddress(String text) {
        // InetAddress.getByName parses text that starts with a hex digit or ':' as a literal and
        // throws if it is none; text starting with anything else it looks up in DNS.
        RecordingResolverProvider.assertInstalled();

        List<String> resolved = RecordingResolverProvider.lookupsDuring(() -> {
            assertThat(RemoteAddressAllowlist.loopbackAnd("0.0.0.0/0, ::/0").allows(text)).isFalse();
            assertThat(RemoteAddressAllowlist.loopbackAnd(text + ", " + text + "/8")).hasToString("loopback");
        });

        assertThat(resolved).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.7", "0:0:0:0:0:0:0:1", "fe80:0:0:0:0:0:0:1%eth0", "[fd00::5]"})
    @DisplayName("should log an address literal exactly as the container reports it")
    void shouldKeepAddress_whenLoggingLiteral(String peer) {
        assertThat(RemoteAddressAllowlist.forLog(peer)).isEqualTo(peer);
    }

    @Test
    @DisplayName("should neutralise every character an address cannot contain before it reaches a log line")
    void shouldReplaceUnsafeCharacters_whenLoggingForwardedText() {
        // A RemoteIpValve passes X-Forwarded-For text through unvalidated.
        assertThat(RemoteAddressAllowlist.forLog("10.0.0.1\r\nWARN forged entry\t\u0000\u00e9"))
                .isEqualTo("10.0.0.1??WARN?forged?entry???");
        assertThat(RemoteAddressAllowlist.forLog(null)).isEqualTo("(none)");
    }

    @Test
    @DisplayName("should cut an over-long forwarded value instead of logging all of it")
    void shouldTruncate_whenLoggingOverLongValue() {
        String logged = RemoteAddressAllowlist.forLog("1".repeat(10_000));

        assertThat(logged).hasSize(64 + 3).endsWith("...");
    }

    @Test
    @DisplayName("should describe the effective list for the startup log")
    void shouldDescribeEffectiveList_forStartupLog() {
        assertThat(RemoteAddressAllowlist.loopbackAnd(null).toString()).isEqualTo("loopback");
        assertThat(RemoteAddressAllowlist.loopbackAnd("10.0.0.0/8, bogus, fd00::/8").toString())
                .isEqualTo("loopback, 10.0.0.0/8, fd00::/8");
    }
}
