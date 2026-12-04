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
package io.github.carlos_emr.drugref2026;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.catalina.Valve;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.ContextConfig;
import org.apache.catalina.valves.RemoteCIDRValve;
import org.apache.tomcat.util.digester.Digester;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.w3c.dom.Element;

/**
 * The WAR's own context descriptor, read by Tomcat's own context digester.
 *
 * <p>Its address valve once declared {@code allow="${drugref.allowedRemoteAddresses:127.0.0.1/32,::1/128}"}.
 * Tomcat's placeholder default separator is {@code :-}, not {@code :}, so Tomcat looked up a property
 * named after the whole expression, found none and passed the text through unresolved. The valve then
 * rejected the list as unparseable, was left with no allowed range at all, and refused every caller,
 * loopback included, while the {@code -D} override its comment advertised could never take effect.
 * An XML check cannot see that; only Tomcat's own parser can, so that is what these tests use.
 */
@DisplayName("META-INF/context.xml")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ContextDescriptorTest {

    private static final File DESCRIPTOR = new File("src/main/webapp/META-INF/context.xml");
    private static final String ALLOWED = "drugref.allowedRemoteAddresses";

    /** Exposes the digester Tomcat builds for context descriptors. */
    private static final class DescriptorDigester extends ContextConfig {
        Digester digester() {
            return createContextDigester();
        }
    }

    private static RemoteCIDRValve parsedValve() throws Exception {
        StandardContext context = new StandardContext();
        Digester digester = new DescriptorDigester().digester();
        digester.push(context);
        digester.parse(DESCRIPTOR);
        List<Valve> valves = Arrays.asList(context.getPipeline().getValves());
        return valves.stream()
                .filter(RemoteCIDRValve.class::isInstance)
                .map(RemoteCIDRValve.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no RemoteCIDRValve in " + DESCRIPTOR));
    }

    @Test
    @DisplayName("should admit loopback callers and nobody else when no addresses are configured")
    void shouldAllowOnlyLoopback_whenNoAddressesConfigured() throws Exception {
        System.clearProperty(ALLOWED);

        RemoteCIDRValve valve = parsedValve();

        // Tomcat reports the IPv6 loopback in its long form.
        assertThat(valve.isAllowed("127.0.0.1")).isTrue();
        assertThat(valve.isAllowed("0:0:0:0:0:0:0:1")).isTrue();
        assertThat(valve.isAllowed("10.0.0.5")).isFalse();
        assertThat(valve.isAllowed("192.168.1.20")).isFalse();
    }

    @Test
    @DisplayName("should add the addresses an operator sets in drugref.allowedRemoteAddresses to loopback")
    void shouldAddConfiguredAddresses_whenSystemPropertyIsSet() throws Exception {
        String previous = System.getProperty(ALLOWED);
        try {
            System.setProperty(ALLOWED, "10.0.0.0/8,fd00::/8");

            RemoteCIDRValve valve = parsedValve();

            assertThat(valve.isAllowed("10.1.2.3")).isTrue();
            assertThat(valve.isAllowed("fd00:0:0:0:0:0:0:5")).isTrue();
            // The property adds to loopback rather than replacing it, as it does for the
            // servlet's own gate: one setting means the same thing at both gates.
            assertThat(valve.isAllowed("127.0.0.1")).isTrue();
            assertThat(valve.isAllowed("192.168.1.20")).isFalse();
        } finally {
            if (previous == null) {
                System.clearProperty(ALLOWED);
            } else {
                System.setProperty(ALLOWED, previous);
            }
        }
    }

    @Test
    @DisplayName("should leave the context path to Tomcat, which ignores it outside server.xml")
    void shouldNotDeclarePath_forWarDescriptor() throws Exception {
        // Tomcat derives a deployed WAR's path from its file name (or the external descriptor's
        // name) and silently drops a path attribute here, so declaring one only misleads.
        Element context = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(DESCRIPTOR).getDocumentElement();

        assertThat(context.getTagName()).isEqualTo("Context");
        assertThat(context.hasAttribute("path")).isFalse();
    }
}
