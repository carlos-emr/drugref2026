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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Method exposure in the XML-RPC dispatcher: only listed methods are callable, and listed
 * administrative methods only for a caller the endpoint has cleared to administer.
 */
@DisplayName("SimpleXmlRpcServer")
class SimpleXmlRpcServerTest {

    /** Stands in for the Drugref handler; public so reflection can call it. */
    public static class Handler {
        public final AtomicInteger rebuilds = new AtomicInteger();
        public final AtomicInteger helperCalls = new AtomicInteger();

        public String identify() {
            return "stub drugref";
        }

        public String updateDB() {
            rebuilds.incrementAndGet();
            return "running";
        }

        public int unlistedHelper(String din) {
            helperCalls.incrementAndGet();
            return 42;
        }
    }

    /** The caller address execute() is given; it only ever reaches log lines. */
    private static final String CALLER = "192.0.2.10";

    private final Handler handler = new Handler();
    private final SimpleXmlRpcServer server =
            new SimpleXmlRpcServer(handler, Set.of("identify"), Set.of("updateDB"));

    private Object call(String method, boolean mayAdminister, String... stringParams) throws Exception {
        StringBuilder request = new StringBuilder("<?xml version=\"1.0\"?><methodCall><methodName>")
                .append(method).append("</methodName><params>");
        for (String param : stringParams) {
            request.append("<param><value><string>").append(param).append("</string></value></param>");
        }
        request.append("</params></methodCall>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        server.execute(request.toString().getBytes(StandardCharsets.UTF_8), out, mayAdminister, CALLER);
        return XmlRpcUtils.parseResponse(out.toString(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("should fault without invoking anything when a parameter is nested thousands of levels deep")
    void shouldFaultWithoutInvoking_whenAParameterIsNestedThousandsOfLevelsDeep() throws Exception {
        // About 430 KB: the servlet's wire limit refuses it first, but execute() must not depend
        // on that. Whichever refuses it (the parser's depth limit or the decoder's), the caller
        // gets a fault and the administrative method never runs.
        String request = "<?xml version=\"1.0\"?><methodCall><methodName>updateDB</methodName><params><param>"
                + XmlRpcUtilsTest.valueNested(10_000) + "</param></params></methodCall>";
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        server.execute(request.getBytes(StandardCharsets.UTF_8), out, true, CALLER);

        assertThatThrownBy(() -> XmlRpcUtils.parseResponse(out.toString(StandardCharsets.UTF_8)))
                .isInstanceOf(XmlRpcFaultException.class);
        assertThat(handler.rebuilds).hasValue(0);
    }

    @Test
    @DisplayName("should invoke a listed read-only method for any admitted caller")
    void shouldInvokeReadOnlyMethod_whenListed() throws Exception {
        assertThat(call("identify", false)).isEqualTo("stub drugref");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unlistedHelper", "getClass", "hashCode", "toString", "wait", "notify", "noSuchMethod"})
    @DisplayName("should answer an unlisted public method exactly like a method that does not exist")
    void shouldFaultAsUnknownMethod_whenPublicMethodIsNotListed(String method) {
        String[] params = "unlistedHelper".equals(method) ? new String[]{"02241985"} : new String[0];

        // Fault code 0 is what an unknown method has always answered, and CARLOS reads it as
        // "no result": unchanged for the methods CARLOS names that DrugRef never had.
        assertThatThrownBy(() -> call(method, true, params))
                .isInstanceOfSatisfying(XmlRpcFaultException.class, fault -> assertThat(fault.code).isZero())
                .hasMessageContaining("No method '" + method + "'");
        assertThat(handler.helperCalls).hasValue(0);
    }

    @Test
    @DisplayName("should refuse an administrative method to a caller not cleared to administer, naming it in the log")
    void shouldRefuseAdministrativeMethod_whenCallerMayNotAdminister() {
        try (LogCapture log = LogCapture.of(SimpleXmlRpcServer.class)) {
            assertThatThrownBy(() -> call("updateDB", false))
                    .isInstanceOfSatisfying(XmlRpcFaultException.class,
                            fault -> assertThat(fault.code).isEqualTo(SimpleXmlRpcServer.FAULT_NOT_PERMITTED))
                    .hasMessageContaining("updateDB");

            assertThat(log.messages()).anySatisfy(line -> assertThat(line)
                    .startsWith("WARN").contains("'updateDB'").contains("from " + CALLER));
        }
        assertThat(handler.rebuilds).hasValue(0);
    }

    @Test
    @DisplayName("should invoke an administrative method for a caller cleared to administer")
    void shouldInvokeAdministrativeMethod_whenCallerMayAdminister() throws Exception {
        assertThat(call("updateDB", true)).isEqualTo("running");
        assertThat(handler.rebuilds).hasValue(1);
    }

    @Test
    @DisplayName("should refuse to list one method as both read-only and administrative")
    void shouldRejectOverlappingLists_atConstruction() {
        assertThatThrownBy(() -> new SimpleXmlRpcServer(handler, Set.of("updateDB"), Set.of("updateDB")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("updateDB");
    }
}
