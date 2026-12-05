/* Copyright (c) 2026 CARLOS EMR Project Contributors. SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.carlos_emr.drugref2026;

import java.nio.file.Path;
import java.util.Hashtable;

import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.catalina.valves.RemoteCIDRValve;
import org.apache.tomcat.util.IntrospectionUtils;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import static org.assertj.core.api.Assertions.assertThat;

class ContextDescriptorTest {
    @Test
    void stockTomcatResolvesThePackagedLoopbackDefault() throws Exception {
        RemoteCIDRValve valve = descriptorValve(new Hashtable<>());

        assertThat(valve.isAllowed("127.0.0.1")).isTrue();
        assertThat(valve.isAllowed("::1")).isTrue();
        assertThat(valve.isAllowed("192.0.2.14")).isFalse();
    }

    @Test
    void usesAnExplicitCidrOverrideInsteadOfTheDefault() throws Exception {
        Hashtable<Object, Object> properties = new Hashtable<>();
        properties.put("drugref.allowedRemoteAddresses", "192.0.2.0/24");
        RemoteCIDRValve valve = descriptorValve(properties);

        assertThat(valve.isAllowed("192.0.2.14")).isTrue();
        assertThat(valve.isAllowed("127.0.0.1")).isFalse();
        assertThat(valve.isAllowed("203.0.113.14")).isFalse();
    }

    private static RemoteCIDRValve descriptorValve(Hashtable<Object, Object> properties) throws Exception {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var descriptor = Path.of("src/main/webapp/META-INF/context.xml");
        var document = factory.newDocumentBuilder().parse(descriptor.toFile());
        var element = (Element) document.getElementsByTagName("Valve").item(0);
        assertThat(element.getAttribute("className")).isEqualTo(RemoteCIDRValve.class.getName());

        String allow = IntrospectionUtils.replaceProperties(
                element.getAttribute("allow"), properties, null, ContextDescriptorTest.class.getClassLoader());
        var valve = new RemoteCIDRValve();
        valve.setAllow(allow);
        return valve;
    }
}
