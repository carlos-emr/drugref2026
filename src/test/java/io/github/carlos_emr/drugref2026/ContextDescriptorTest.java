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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.catalina.Context;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.ContextConfig;
import org.apache.catalina.valves.RequestFilterValve;
import org.apache.tomcat.util.digester.Digester;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The WAR's own context descriptor, read by Tomcat's own context digester, and the web
 * application it describes.
 *
 * <p>DrugrefService is the WAR's access control: it applies the address lists from a system
 * property or {@code drugref2.properties}, the optional shared secret and the GET answer. An
 * address valve in this descriptor ran before it and saw none of that, so it refused callers the
 * servlet would admit. The descriptor therefore declares no address valve, which is safe only
 * while the servlet is the one thing the WAR serves; the last test here holds that line.</p>
 */
@DisplayName("META-INF/context.xml")
class ContextDescriptorTest {

    private static final File WEBAPP = new File("src/main/webapp");
    private static final File DESCRIPTOR = new File(WEBAPP, "META-INF/context.xml");

    /** Exposes the digester Tomcat builds for context descriptors. */
    private static final class DescriptorDigester extends ContextConfig {
        Digester digester() {
            return createContextDigester();
        }
    }

    /**
     * Applies the WAR's descriptor to {@code context} exactly as Tomcat's context digester does
     * when it deploys the WAR without an external descriptor.
     */
    static void applyWarDescriptor(Context context) throws Exception {
        Digester digester = new DescriptorDigester().digester();
        digester.push(context);
        digester.parse(DESCRIPTOR);
    }

    @Test
    @DisplayName("should declare no address valve, so the servlet's own gate decides every request")
    void shouldDeclareNoAddressValve_forWarDescriptor() throws Exception {
        StandardContext context = new StandardContext();

        applyWarDescriptor(context);

        // RemoteCIDRValve, RemoteAddrValve and RemoteHostValve all extend RequestFilterValve.
        assertThat(context.getPipeline().getValves())
                .noneMatch(RequestFilterValve.class::isInstance);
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

    @Test
    @DisplayName("should serve nothing but DrugrefService, the one resource whose gate is the servlet")
    void shouldExposeOnlyDrugrefService_forWholeWar() throws Exception {
        // Without a valve, a servlet, filter, JSP or static page added to this WAR would be open
        // to every address. Adding one must come with its own gate (or a valve) and a change here.
        Element webApp = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new File(WEBAPP, "WEB-INF/web.xml")).getDocumentElement();

        // metadata-complete: Tomcat then deploys nothing from @WebServlet, @WebFilter or
        // @WebListener annotations or a library's web-fragment.xml, so web.xml is the whole list.
        assertThat(webApp.getAttribute("metadata-complete")).isEqualTo("true");
        assertThat(texts(webApp, "servlet-class"))
                .containsExactly(DrugrefService.class.getName());
        assertThat(texts(webApp, "url-pattern")).containsExactly("/DrugrefService");
        assertThat(webApp.getElementsByTagName("filter").getLength()).isZero();
        assertThat(webApp.getElementsByTagName("jsp-file").getLength()).isZero();
        assertThat(webApp.getElementsByTagName("welcome-file").getLength()).isZero();
        assertThat(servedFiles()).isEmpty();
    }

    private static List<String> texts(Element root, String tag) {
        NodeList nodes = root.getElementsByTagName(tag);
        return IntStream.range(0, nodes.getLength())
                .mapToObj(i -> nodes.item(i).getTextContent().trim())
                .toList();
    }

    /** Files Tomcat's default servlet would serve: everything outside WEB-INF and META-INF. */
    private static List<Path> servedFiles() throws IOException {
        Path root = WEBAPP.toPath();
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(root::relativize)
                    .filter(file -> !file.startsWith("WEB-INF") && !file.startsWith("META-INF"))
                    .toList();
        }
    }
}
