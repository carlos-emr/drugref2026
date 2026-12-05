/* Copyright (c) 2026 CARLOS EMR Project Contributors. SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.carlos_emr.drugref2026;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Hashtable;
import java.util.Vector;

import jakarta.persistence.NonUniqueResultException;
import jakarta.persistence.PersistenceException;

import io.github.carlos_emr.drugref2026.ca.dpd.TablesDao;
import io.github.carlos_emr.drugref2026.util.XmlRpcFaultException;
import io.github.carlos_emr.drugref2026.util.XmlRpcUtils;
import org.apache.catalina.Context;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class DinXmlRpcTest {
    @TempDir
    Path serverBase;

    @Test
    void sendsAnEmptyArrayForAnUnknownDin() throws Exception {
        assertThat(lookup(null)).isEqualTo(new Vector<>());
    }

    @ParameterizedTest
    @MethodSource("catalogueFailures")
    void sendsANonzeroFaultWhenTheCatalogueCannotAnswer(RuntimeException failure) {
        assertThatThrownBy(() -> lookup(failure))
                .isInstanceOfSatisfying(XmlRpcFaultException.class, fault -> {
                    assertThat(fault.code).isNotZero();
                    assertThat(fault.getMessage()).isEqualTo("DrugRef DIN lookup failed");
                });
    }

    static RuntimeException[] catalogueFailures() {
        return new RuntimeException[]{new NonUniqueResultException("fixture duplicate"),
                new PersistenceException("fixture database failure")};
    }

    private Object lookup(RuntimeException failure) throws Exception {
        return lookupEzetrol(new TablesDao() {
            @Override
            public Vector<Hashtable<String, Object>> getDrugByDIN(String din) {
                assertThat(din).isEqualTo("02247521");
                if (failure != null) {
                    throw failure;
                }
                return new Vector<>();
            }
        }, serverBase);
    }

    /** Queries the supplied catalogue through the production servlet over loopback HTTP. */
    public static synchronized Object lookupEzetrol(TablesDao dao, Path serverBase) throws Exception {
        String body = """
                <methodCall>
                  <methodName>get_drug_by_DIN</methodName>
                  <params>
                    <param><value><string>02247521</string></value></param>
                    <param><value><boolean>1</boolean></value></param>
                  </params>
                </methodCall>
                """;
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(serverBase.toString());
        tomcat.setPort(0);
        Connector connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");

        Context context = tomcat.addContext("/drugref2", serverBase.toString());
        Tomcat.addServlet(context, "DrugrefService", new DrugrefService());
        context.addServletMappingDecoded("/DrugrefService", "DrugrefService");

        FixtureCatalogue.active = dao;
        try {
            tomcat.start();
            URI endpoint = URI.create("http://127.0.0.1:" + connector.getLocalPort() + "/drugref2/DrugrefService");
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "text/xml")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            try (HttpClient client = HttpClient.newHttpClient()) {
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                        contentType -> assertThat(contentType).startsWith("text/xml"));
                return XmlRpcUtils.parseResponse(response.body());
            }
        } finally {
            try {
                tomcat.stop();
            } finally {
                FixtureCatalogue.active = null;
                tomcat.destroy();
            }
        }
    }

    /** Test Spring uses this bean to pass each request to its own catalogue fixture. */
    public static final class FixtureCatalogue extends TablesDao {
        private static volatile TablesDao active;

        @Override
        public Vector<Hashtable<String, Object>> getDrugByDIN(String din) {
            TablesDao fixture = active;
            if (fixture == null) {
                throw new IllegalStateException("No DIN fixture for the current request");
            }
            return fixture.getDrugByDIN(din);
        }
    }
}
