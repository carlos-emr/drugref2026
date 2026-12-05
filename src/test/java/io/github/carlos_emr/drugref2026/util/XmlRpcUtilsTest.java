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

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Date;
import java.util.Hashtable;
import java.util.TimeZone;
import java.util.Vector;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ResourceLock("default-time-zone")
class XmlRpcUtilsTest {
    @ParameterizedTest
    @ValueSource(strings = {"UTC", "America/Vancouver", "Pacific/Kiritimati"})
    void sqlDatePreservesDatabaseCalendarDate(String zone) throws Exception {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone));
            java.sql.Date date = java.sql.Date.valueOf("2018-07-24");
            String xml = XmlRpcUtils.buildResponse(date);
            assertThat(xml).contains("<dateTime.iso8601>20180724T00:00:00</dateTime.iso8601>");
            assertThat(XmlRpcUtils.parseResponse(xml)).isEqualTo(new Date(date.getTime()));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void ordinaryDateAndTimestampKeepLocalTimeAndSecondPrecision() throws Exception {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Vancouver"));
            Instant instant = Instant.parse("2026-01-01T02:03:04Z");
            for (Date date : new Date[]{Date.from(instant), Timestamp.from(instant.plusMillis(567))}) {
                String xml = XmlRpcUtils.buildResponse(date);
                assertThat(xml).contains("<dateTime.iso8601>20251231T18:03:04</dateTime.iso8601>");
                assertThat(XmlRpcUtils.parseResponse(xml)).isEqualTo(Date.from(instant));
            }
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void sqlTimeDoesNotCallUnsupportedToInstant() {
        assertThat(XmlRpcUtils.buildResponse(java.sql.Time.valueOf("12:34:56")))
                .contains("T12:34:56</dateTime.iso8601>");
    }

    @Test
    void inactiveDateInsideNestedArrayAndStructRoundTrips() throws Exception {
        Vector<Object> dates = new Vector<>();
        java.sql.Date date = java.sql.Date.valueOf("2018-07-24");
        dates.add(date);
        dates.add(null);
        Hashtable<String, Object> result = new Hashtable<>();
        result.put("inactive", dates);
        Object parsed = XmlRpcUtils.parseResponse(XmlRpcUtils.buildResponse(result));
        assertThat(parsed).isInstanceOf(Hashtable.class);
        Vector<?> actual = (Vector<?>) ((Hashtable<?, ?>) parsed).get("inactive");
        assertThat(actual.get(0)).isEqualTo(new Date(date.getTime()));
        assertThat(actual.get(1)).isEqualTo("");
    }

    @Test
    void valueNestedToTheDepthLimitParses() throws Exception {
        Object[] parsed = XmlRpcUtils.parseRequest(requestWithValueNested(XmlRpcUtils.MAX_VALUE_DEPTH));

        Object value = ((Vector<?>) parsed[1]).get(0);
        for (int level = 1; level < XmlRpcUtils.MAX_VALUE_DEPTH; level++) {
            assertThat(value).isInstanceOf(Vector.class);
            value = ((Vector<?>) value).get(0);
        }
        assertThat(value).isEqualTo("leaf");
    }

    @Test
    void deepestValueTheParserAdmitsByDefaultDecodes() throws Exception {
        // methodCall, params and param take three element levels, and each value level three
        // more (value, array, data), so the JDK's default jdk.xml.maxElementDepth of 100 admits an
        // untyped value at the 33rd level and nothing deeper. The decoder must take all of it.
        String request = "<?xml version=\"1.0\"?><methodCall><methodName>identify</methodName><params><param>"
                + "<value><array><data>".repeat(32) + "<value>leaf</value>" + "</data></array></value>".repeat(32)
                + "</param></params></methodCall>";

        Object value = ((Vector<?>) XmlRpcUtils.parseRequest(request)[1]).get(0);
        for (int level = 1; level < 33; level++) {
            value = ((Vector<?>) value).get(0);
        }
        assertThat(value).isEqualTo("leaf");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10_000})
    void valueNestedPastTheDepthLimitIsAFault(int levelsPastTheLimit) throws Exception {
        // The JDK's default jdk.xml.maxElementDepth (100) refuses such a request while parsing,
        // but an operator's jaxp.properties or -Djdk.xml.maxElementDepth=0 lifts it. Building the
        // tree directly shows the decoder keeps its own budget whatever the parser allows.
        Document doc = XmlRpcUtils.createSafeDocumentBuilderFactory().newDocumentBuilder().newDocument();
        Element value = valueElementNested(doc, XmlRpcUtils.MAX_VALUE_DEPTH + levelsPastTheLimit);

        assertThatThrownBy(() -> XmlRpcUtils.parseValue(value))
                .isInstanceOf(XmlRpcFaultException.class)
                .hasMessageContaining("nested more than " + XmlRpcUtils.MAX_VALUE_DEPTH);
    }

    private static Element valueElementNested(Document doc, int depth) {
        Element outermost = doc.createElement("value");
        Element value = outermost;
        for (int level = 1; level < depth; level++) {
            Element data = doc.createElement("data");
            value.appendChild(doc.createElement("array")).appendChild(data);
            value = (Element) data.appendChild(doc.createElement("value"));
        }
        value.appendChild(doc.createElement("string")).appendChild(doc.createTextNode("leaf"));
        return outermost;
    }

    private static String requestWithValueNested(int depth) {
        return "<?xml version=\"1.0\"?><methodCall><methodName>identify</methodName><params><param>"
                + valueNested(depth) + "</param></params></methodCall>";
    }

    /**
     * An untyped string at the bottom of {@code depth - 1} arrays: {@code depth} value elements in
     * all, the shallowest XML that nests values that deep.
     */
    static String valueNested(int depth) {
        StringBuilder xml = new StringBuilder();
        for (int level = 1; level < depth; level++) {
            xml.append("<value><array><data>");
        }
        xml.append("<value>leaf</value>");
        for (int level = 1; level < depth; level++) {
            xml.append("</data></array></value>");
        }
        return xml.toString();
    }
}
