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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Hashtable;
import java.util.Map;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.catalina.Context;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.carlos_emr.drugref2026.util.LogCapture;
import io.github.carlos_emr.drugref2026.util.SimpleXmlRpcServer;
import io.github.carlos_emr.drugref2026.util.XmlRpcFaultException;
import io.github.carlos_emr.drugref2026.util.XmlRpcUtils;

/**
 * The XML-RPC endpoint as deployed: DrugrefService in a real Tomcat, reached over HTTP.
 *
 * <p>A {@link RemoteIpValve} trusting loopback sits in front, as on the CARLOS Debian host, so a
 * test presents a non-loopback client by sending {@code X-Forwarded-For}: the servlet then sees
 * that address in {@code getRemoteAddr()}, exactly as it sees a real remote peer. Behind it the
 * context carries whatever the WAR's {@code META-INF/context.xml} declares. The handler is a
 * stub; the real one needs the drug database.</p>
 */
@DisplayName("DrugrefService")
class DrugrefServiceTest {

    /** The documented request cap: far above any request CARLOS builds. */
    private static final int CAP = 256 * 1024;
    private static final String ALLOWED = "drugref.allowedRemoteAddresses";
    private static final String ADMIN_ALLOWED = "drugref.adminAllowedRemoteAddresses";
    private static final String REMOTE_PEER = "203.0.113.7";
    private static final String SECRET = "drugref.sharedSecret";
    private static final String SECRET_HEADER = "X-DrugRef-Secret";
    /** A fresh value each run, so no secret-shaped literal sits in the source. */
    private static final String GOOD_SECRET = "FAKE-" + java.util.UUID.randomUUID();

    /** Stands in for the Drugref handler; public so reflection can call it. */
    public static class Handler {
        final AtomicInteger lookups = new AtomicInteger();
        final AtomicInteger rebuilds = new AtomicInteger();

        public String identify() {
            return "stub drugref";
        }

        public Vector<String> list_search_element3(String search) {
            lookups.incrementAndGet();
            Vector<String> found = new Vector<>();
            found.add(search.trim());
            return found;
        }

        public String updateDB() {
            rebuilds.incrementAndGet();
            return "running";
        }

        public Hashtable<String, Object> getUpdateStatus() {
            Hashtable<String, Object> status = new Hashtable<>();
            status.put("state", "IDLE");
            return status;
        }
    }

    /** The production servlet with its two seams pointed at the stub and a fixed configuration. */
    private static final class TestableService extends DrugrefService {
        private final transient Object handler;
        private final transient Map<String, String> settings;

        TestableService(Object handler, Map<String, String> settings) {
            this.handler = handler;
            this.settings = settings;
        }

        @Override
        Object createHandler() {
            return handler;
        }

        @Override
        String setting(String name) {
            return settings.get(name);
        }

        @Override
        String fileSetting(String name) {
            return settings.get(name);
        }
    }

    @TempDir
    Path baseDir;

    private final Handler handler = new Handler();
    private final HttpClient http = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private Tomcat tomcat;
    private URI endpoint;

    private void start(Map<String, String> settings) throws Exception {
        tomcat = new Tomcat();
        tomcat.setBaseDir(baseDir.toString());
        tomcat.setPort(0);
        Connector connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");

        Context context = tomcat.addContext("/drugref2", baseDir.toAbsolutePath().toString());
        RemoteIpValve forwarded = new RemoteIpValve();
        forwarded.setRemoteIpHeader("X-Forwarded-For");
        forwarded.setInternalProxies("127\\.0\\.0\\.1");
        context.getPipeline().addValve(forwarded);
        // Then whatever the WAR's own META-INF/context.xml declares, as Tomcat applies it when no
        // external descriptor replaces it: these tests are the WAR as shipped, not the servlet alone.
        ContextDescriptorTest.applyWarDescriptor(context);
        Tomcat.addServlet(context, "DrugrefService", new TestableService(handler, settings));
        context.addServletMappingDecoded("/DrugrefService", "DrugrefService");

        tomcat.start();
        endpoint = URI.create("http://127.0.0.1:" + connector.getLocalPort() + "/drugref2/DrugrefService");
    }

    @AfterEach
    void stop() throws Exception {
        if (tomcat != null) {
            tomcat.stop();
            tomcat.destroy();
        }
    }

    private static String methodCall(String method, String... stringParams) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?><methodCall><methodName>")
                .append(method).append("</methodName><params>");
        for (String param : stringParams) {
            xml.append("<param><value><string>").append(param).append("</string></value></param>");
        }
        return xml.append("</params></methodCall>").toString();
    }

    private HttpResponse<String> post(String body, String forwardedFor) throws Exception {
        return post(body, forwardedFor, null);
    }

    private HttpResponse<String> post(String body, String forwardedFor, String secret) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "text/xml")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        if (secret != null) {
            request.header(SECRET_HEADER, secret);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("should answer a loopback caller with no configuration at all")
    void shouldAnswerXmlRpc_whenCallerIsLoopback() throws Exception {
        start(Map.of());

        HttpResponse<String> response = post(methodCall("identify"), null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(XmlRpcUtils.parseResponse(response.body())).isEqualTo("stub drugref");
    }

    @Test
    @DisplayName("should refuse with 403, before dispatch, a caller that is neither loopback nor listed")
    void shouldRefuseWithForbidden_whenCallerIsNotLoopbackOrListed() throws Exception {
        start(Map.of());

        HttpResponse<String> response = post(methodCall("list_search_element3", "ASA"), REMOTE_PEER);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(handler.lookups).hasValue(0);
    }

    @Test
    @DisplayName("should answer a caller inside drugref.allowedRemoteAddresses")
    void shouldAnswerXmlRpc_whenCallerIsInConfiguredAllowlist() throws Exception {
        start(Map.of(ALLOWED, "203.0.113.0/24"));

        HttpResponse<String> response = post(methodCall("list_search_element3", "ASA"), REMOTE_PEER);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(XmlRpcUtils.parseResponse(response.body())).isEqualTo(new Vector<>(java.util.List.of("ASA")));
        assertThat(handler.lookups).hasValue(1);
    }

    @Test
    @DisplayName("should refuse the rebuild and its status to a listed caller that is not an administrator")
    void shouldRefuseUpdateDb_whenCallerIsListedButNotAdministrator() throws Exception {
        start(Map.of(ALLOWED, "203.0.113.0/24"));

        for (String method : new String[]{"updateDB", "getUpdateStatus"}) {
            HttpResponse<String> response = post(methodCall(method), REMOTE_PEER);

            assertThat(response.statusCode()).isEqualTo(200);
            assertThatThrownBy(() -> XmlRpcUtils.parseResponse(response.body()))
                    .isInstanceOfSatisfying(XmlRpcFaultException.class,
                            fault -> assertThat(fault.code).isEqualTo(SimpleXmlRpcServer.FAULT_NOT_PERMITTED));
        }
        assertThat(handler.rebuilds).hasValue(0);
    }

    @Test
    @DisplayName("should name the refused caller when it logs an administrative call it would not run")
    void shouldLogCallerAddress_whenRefusingAdministrativeCall() throws Exception {
        start(Map.of(ALLOWED, "203.0.113.0/24"));

        try (LogCapture log = LogCapture.of(SimpleXmlRpcServer.class)) {
            post(methodCall("updateDB"), REMOTE_PEER);

            assertThat(log.messages())
                    .anySatisfy(line -> assertThat(line).startsWith("WARN").contains("'updateDB'").contains(REMOTE_PEER));
        }
        assertThat(handler.rebuilds).hasValue(0);
    }

    @Test
    @DisplayName("should not let a forwarded address write free text into the refusal log")
    void shouldNeutraliseForgedAddress_whenLoggingRefusal() throws Exception {
        // Behind a trusted proxy, RemoteIpValve hands getRemoteAddr() whatever X-Forwarded-For
        // carried, unvalidated: here a value dressed up to read as a second log statement.
        start(Map.of());
        String forged = "203.0.113.9 INFO DrugRef: admitted";

        try (LogCapture log = LogCapture.of(DrugrefService.class)) {
            assertThat(post(methodCall("identify"), forged).statusCode()).isEqualTo(403);

            assertThat(log.messages())
                    .anySatisfy(line -> assertThat(line).startsWith("WARN").contains("203.0.113.9?INFO?DrugRef:?admitted"))
                    .noneSatisfy(line -> assertThat(line).contains(forged));
        }
    }

    @Test
    @DisplayName("should start the rebuild for a loopback caller, which is how CARLOS calls it")
    void shouldStartUpdateDb_whenCallerIsLoopback() throws Exception {
        start(Map.of(ALLOWED, "203.0.113.0/24"));

        HttpResponse<String> response = post(methodCall("updateDB"), null);

        assertThat(XmlRpcUtils.parseResponse(response.body())).isEqualTo("running");
        assertThat(handler.rebuilds).hasValue(1);
    }

    @Test
    @DisplayName("should start the rebuild for a caller in drugref.adminAllowedRemoteAddresses")
    void shouldStartUpdateDb_whenCallerIsInAdministratorAllowlist() throws Exception {
        start(Map.of(ALLOWED, "203.0.113.0/24", ADMIN_ALLOWED, REMOTE_PEER));

        HttpResponse<String> response = post(methodCall("updateDB"), REMOTE_PEER);

        assertThat(XmlRpcUtils.parseResponse(response.body())).isEqualTo("running");
        assertThat(handler.rebuilds).hasValue(1);
    }

    @Test
    @DisplayName("should still require drugref.allowedRemoteAddresses of an administrator address")
    void shouldRefuseWithForbidden_whenCallerIsOnlyInAdministratorAllowlist() throws Exception {
        start(Map.of(ADMIN_ALLOWED, REMOTE_PEER));

        HttpResponse<String> response = post(methodCall("updateDB"), REMOTE_PEER);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(handler.rebuilds).hasValue(0);
    }

    @Test
    @DisplayName("should answer a caller at any address that presents the configured shared secret")
    void shouldAnswerXmlRpc_whenRemoteCallerPresentsSharedSecret() throws Exception {
        start(Map.of(SECRET, GOOD_SECRET));

        HttpResponse<String> response = post(methodCall("list_search_element3", "ASA"), REMOTE_PEER, GOOD_SECRET);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(handler.lookups).hasValue(1);
    }

    @Test
    @DisplayName("should refuse with 403 a remote caller presenting a wrong or empty secret")
    void shouldRefuseWithForbidden_whenSharedSecretIsWrong() throws Exception {
        start(Map.of(SECRET, GOOD_SECRET));

        for (String presented : new String[]{GOOD_SECRET + "x", GOOD_SECRET.substring(1), ""}) {
            assertThat(post(methodCall("list_search_element3", "ASA"), REMOTE_PEER, presented).statusCode())
                    .isEqualTo(403);
        }
        assertThat(handler.lookups).hasValue(0);
    }

    @Test
    @DisplayName("should not let the shared secret start the rebuild: that stays loopback or administrator-listed")
    void shouldRefuseUpdateDb_whenRemoteCallerHasOnlySharedSecret() throws Exception {
        start(Map.of(SECRET, GOOD_SECRET));

        HttpResponse<String> response = post(methodCall("updateDB"), REMOTE_PEER, GOOD_SECRET);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThatThrownBy(() -> XmlRpcUtils.parseResponse(response.body()))
                .isInstanceOfSatisfying(XmlRpcFaultException.class,
                        fault -> assertThat(fault.code).isEqualTo(SimpleXmlRpcServer.FAULT_NOT_PERMITTED));
        assertThat(handler.rebuilds).hasValue(0);
    }

    @Test
    @DisplayName("should not let the shared secret stand in for drugref.allowedRemoteAddresses of an administrator address")
    void shouldRefuseUpdateDb_whenSecretCallerIsOnlyInAdministratorAllowlist() throws Exception {
        // The address is administrator-listed but not an allowed caller, so only the secret got it
        // past the caller gate. An administrator address must also be an allowed caller, and the
        // secret grants read-only methods only: the secret plus the admin list is still not enough.
        start(Map.of(ADMIN_ALLOWED, REMOTE_PEER, SECRET, GOOD_SECRET));

        for (String method : new String[]{"updateDB", "getUpdateStatus"}) {
            HttpResponse<String> response = post(methodCall(method), REMOTE_PEER, GOOD_SECRET);

            assertThat(response.statusCode()).isEqualTo(200);
            assertThatThrownBy(() -> XmlRpcUtils.parseResponse(response.body()))
                    .isInstanceOfSatisfying(XmlRpcFaultException.class,
                            fault -> assertThat(fault.code).isEqualTo(SimpleXmlRpcServer.FAULT_NOT_PERMITTED));
        }
        assertThat(handler.rebuilds).hasValue(0);

        // The secret still admits that caller to the read-only lookups.
        HttpResponse<String> lookup = post(methodCall("list_search_element3", "ASA"), REMOTE_PEER, GOOD_SECRET);
        assertThat(lookup.statusCode()).isEqualTo(200);
        assertThat(handler.lookups).hasValue(1);
    }

    @Test
    @DisplayName("should disable a configured secret shorter than 32 characters rather than accept it")
    void shouldRefuseWithForbidden_whenConfiguredSecretIsTooShort() throws Exception {
        start(Map.of(SECRET, "letmein"));

        HttpResponse<String> response = post(methodCall("list_search_element3", "ASA"), REMOTE_PEER, "letmein");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(handler.lookups).hasValue(0);
    }

    @Test
    @DisplayName("should answer 413 without dispatching when the declared length exceeds the cap")
    void shouldRejectWithContentTooLarge_whenContentLengthExceedsCap() throws Exception {
        start(Map.of());
        String request = methodCall("list_search_element3", "A".repeat(CAP));

        HttpResponse<String> response = post(request, null);

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(handler.lookups).hasValue(0);
    }

    @Test
    @DisplayName("should answer 413 without dispatching when a chunked body runs past the cap")
    void shouldRejectWithContentTooLarge_whenChunkedBodyExceedsCap() throws Exception {
        start(Map.of());
        byte[] request = methodCall("list_search_element3", "A".repeat(CAP)).getBytes(StandardCharsets.UTF_8);

        // No length up front: the body arrives chunked and only reading it reveals its size.
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "text/xml")
                        .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(request)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(handler.lookups).hasValue(0);
    }

    @Test
    @DisplayName("should accept a request of exactly the cap")
    void shouldAnswerXmlRpc_whenBodyIsExactlyTheCap() throws Exception {
        start(Map.of());
        String call = methodCall("list_search_element3", "ASA");
        // Whitespace after the root element is legal XML, so this pads to the byte.
        String request = call + " ".repeat(CAP - call.getBytes(StandardCharsets.UTF_8).length);

        HttpResponse<String> response = post(request, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(handler.lookups).hasValue(1);
    }

    @Test
    @DisplayName("should keep answering GET with 405 from any address, which health checks rely on")
    void shouldAnswerGetWithMethodNotAllowed_forHealthProbesFromAnyAddress() throws Exception {
        // The CARLOS devcontainer CI probes GET from the container network's gateway and reads
        // 405 as "deployed"; a GET reaches no handler method, so the gate has nothing to guard.
        start(Map.of());

        HttpResponse<String> response = http.send(HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(20))
                        .header("X-Forwarded-For", REMOTE_PEER)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(405);
    }
}
