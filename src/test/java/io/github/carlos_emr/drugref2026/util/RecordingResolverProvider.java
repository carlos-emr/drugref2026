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
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;

/**
 * The test JVM's name resolver (registered in {@code META-INF/services}): records every host name
 * the JDK is asked to resolve, so a test can prove a parser never resolved anything.
 *
 * <p>It answers names that can only come from a test itself (a leading {@code .}, a {@code :},
 * or the reserved {@code .invalid} suffix) with {@link UnknownHostException} at once, so a parser
 * that wrongly resolves one fails the test without touching the network. Everything else goes to
 * the JDK's own resolver.</p>
 *
 * @since 2026-12-04
 */
public final class RecordingResolverProvider extends InetAddressResolverProvider {

    private static final Queue<String> LOOKUPS = new ConcurrentLinkedQueue<>();

    /** Names this thread looks up while {@link #lookupsDuring} runs its action; null otherwise. */
    private static final ThreadLocal<List<String>> RECORDING = new ThreadLocal<>();

    /** Every host name looked up in this JVM so far, in order. */
    public static List<String> lookups() {
        return List.copyOf(LOOKUPS);
    }

    /**
     * The host names this thread asked the resolver for while {@code action} ran, in order.
     *
     * <p>Assert on this rather than on {@link #lookups()}: the JVM-wide list also holds names
     * that earlier tests resolved, such as {@code localhost} for an HTTP client, so it would fail
     * a parser that resolved nothing. Only the calling thread is recorded, because the JDK
     * resolves on the thread that asked.</p>
     */
    public static List<String> lookupsDuring(Runnable action) {
        List<String> seen = new ArrayList<>();
        RECORDING.set(seen);
        try {
            action.run();
        } finally {
            RECORDING.remove();
        }
        return List.copyOf(seen);
    }

    /**
     * Fails unless this provider is the JVM's resolver, so a "never resolved" assertion cannot
     * pass merely because nothing was recording.
     */
    public static void assertInstalled() {
        String probe = "resolver-probe-" + System.nanoTime() + ".invalid";
        try {
            InetAddress.getByName(probe);
        } catch (UnknownHostException expected) {
            // The answer this provider gives; what matters is whether it saw the name.
        }
        if (!LOOKUPS.contains(probe)) {
            throw new AssertionError("RecordingResolverProvider is not the JVM's resolver: check"
                    + " META-INF/services/java.net.spi.InetAddressResolverProvider in the test resources");
        }
    }

    @Override
    public InetAddressResolver get(Configuration configuration) {
        InetAddressResolver builtin = configuration.builtinResolver();
        return new InetAddressResolver() {
            @Override
            public Stream<InetAddress> lookupByName(String host, LookupPolicy lookupPolicy)
                    throws UnknownHostException {
                LOOKUPS.add(host);
                List<String> recording = RECORDING.get();
                if (recording != null) {
                    recording.add(host);
                }
                if (host.startsWith(".") || host.indexOf(':') >= 0 || host.endsWith(".invalid")) {
                    throw new UnknownHostException(host);
                }
                return builtin.lookupByName(host, lookupPolicy);
            }

            @Override
            public String lookupByAddress(byte[] address) throws UnknownHostException {
                return builtin.lookupByAddress(address);
            }
        };
    }

    @Override
    public String name() {
        return "drugref-test-recording-resolver";
    }
}
