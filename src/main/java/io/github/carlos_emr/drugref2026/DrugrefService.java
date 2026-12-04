/*
 * Copyright (c) 2026 CARLOS EMR Project Contributors. All Rights Reserved.
 *
 * Originally: Copyright (c) 2001-2002. Department of Family Medicine, McMaster University. All Rights Reserved.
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

import java.io.IOException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.Logger;

import io.github.carlos_emr.drugref2026.util.DrugrefProperties;
import io.github.carlos_emr.drugref2026.util.MiscUtils;
import io.github.carlos_emr.drugref2026.util.RemoteAddressAllowlist;
import io.github.carlos_emr.drugref2026.util.SimpleXmlRpcServer;

/**
 * HTTP servlet that serves as the XML-RPC endpoint for the drugref2026 service.
 *
 * <p>This servlet receives XML-RPC POST requests from EMR clients (e.g., OSCAR/CARLOS),
 * deserializes them, dispatches method calls to the {@link Drugref} handler class via
 * {@link SimpleXmlRpcServer}, and returns the XML-RPC response.
 *
 * <p>Configured in {@code web.xml} and mapped to the drugref service URL. Only the
 * HTTP POST method is supported, as XML-RPC is a POST-only protocol.
 *
 * <p><b>Access control.</b> XML-RPC carries no credentials, so the servlet gates every POST
 * itself rather than trusting a context descriptor to have been deployed correctly:
 * <ol>
 *   <li>The caller's address ({@code getRemoteAddr()}) must be loopback or inside
 *       {@value #ALLOWED_REMOTE_ADDRESSES}; anything else gets HTTP 403 before the body is read.
 *       CARLOS calls DrugRef over loopback in both shipped deployments (Debian: same Tomcat;
 *       carlos-podman: same pod network namespace), so neither needs configuration.</li>
 *   <li>The body may not exceed {@link #MAX_REQUEST_BYTES}; a longer one gets HTTP 413, checked
 *       against the declared length first and then by reading at most one byte past the cap.</li>
 *   <li>Only the methods in {@link DrugrefRemoteMethods} are callable, and the administrative
 *       ones ({@code updateDB}, {@code getUpdateStatus}) only from loopback or
 *       {@value #ADMIN_ALLOWED_REMOTE_ADDRESSES}.</li>
 * </ol>
 * GET is not gated: it reaches no handler method and answers 405, which the CARLOS
 * deployment checks read as "deployed".
 *
 * <p>Both address settings are read once, at servlet initialisation, from the JVM system
 * property of that name or else the entry of that name in {@code drugref2.properties}. The
 * system property also feeds the address valve in {@code META-INF/context.xml}, so one
 * {@code -D} setting widens both gates alike.
 *
 * @author jaygallagher
 */
public class DrugrefService extends HttpServlet {

    private static final long serialVersionUID = 1L;

    /**
     * Setting listing the extra client addresses (IP literals or CIDR ranges, comma-separated)
     * allowed to call the read-only methods. Loopback is always allowed.
     */
    public static final String ALLOWED_REMOTE_ADDRESSES = "drugref.allowedRemoteAddresses";

    /**
     * Setting listing the extra client addresses allowed to call the administrative methods.
     * Loopback is always allowed. An address listed here must also be admitted by
     * {@value #ALLOWED_REMOTE_ADDRESSES}.
     */
    public static final String ADMIN_ALLOWED_REMOTE_ADDRESSES = "drugref.adminAllowedRemoteAddresses";

    /**
     * Largest request body accepted, in bytes. CARLOS's largest calls carry a patient's
     * medication list as DINs or ATC codes, a few kilobytes at most; the cap bounds the memory
     * one request can make the service buffer and parse.
     */
    static final int MAX_REQUEST_BYTES = 256 * 1024;

    private static final Logger logger = MiscUtils.getLogger();

    /** The XML-RPC server that deserializes requests and invokes methods on the Drugref handler. */
    private transient SimpleXmlRpcServer xmlrpc;
    private transient RemoteAddressAllowlist callers;
    private transient RemoteAddressAllowlist administrators;

    /**
     * Builds the address gates and the XML-RPC server backed by a new {@link Drugref}
     * instance. Called once by the servlet container, after the StartUp listener has loaded
     * {@code drugref2.properties}.
     *
     * @throws ServletException if initialization fails
     */
    @Override
    public void init() throws ServletException {
        callers = RemoteAddressAllowlist.loopbackAnd(setting(ALLOWED_REMOTE_ADDRESSES));
        administrators = RemoteAddressAllowlist.loopbackAnd(setting(ADMIN_ALLOWED_REMOTE_ADDRESSES));
        logger.info("DrugRef: XML-RPC callers allowed from: " + callers
                + "; administrative calls (updateDB, getUpdateStatus) from: " + administrators);
        xmlrpc = new SimpleXmlRpcServer(createHandler(), DrugrefRemoteMethods.READ_ONLY,
                DrugrefRemoteMethods.ADMINISTRATIVE);
    }

    /** The XML-RPC handler. A seam for tests, which have no drug database behind {@link Drugref}. */
    Object createHandler() {
        return new Drugref();
    }

    /**
     * Reads a setting: the JVM system property of that name, else the {@code drugref2.properties}
     * entry. A seam for tests.
     */
    String setting(String name) {
        String value = System.getProperty(name);
        return value != null ? value : DrugrefProperties.getInstance().getProperty(name);
    }

    /**
     * Handles the HTTP POST method: applies the address gate and the size cap, then delegates
     * to the XML-RPC server.
     *
     * @param request servlet request containing the XML-RPC payload
     * @param response servlet response where the XML-RPC result is written
     * @throws ServletException if a servlet-specific error occurs
     * @throws IOException if an I/O error occurs during request/response processing
     */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String peer = request.getRemoteAddr();
        if (!callers.allows(peer)) {
            logger.warn("DrugRef: refused an XML-RPC request from " + peer + ": not loopback and not in "
                    + ALLOWED_REMOTE_ADDRESSES);
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        // The declared length is checked first so an honest oversized request is refused
        // unread; readNBytes then bounds a chunked (or lying) body by reading one byte past
        // the cap at most.
        if (request.getContentLengthLong() > MAX_REQUEST_BYTES) {
            refuseOversized(response, peer);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_REQUEST_BYTES + 1);
        if (body.length > MAX_REQUEST_BYTES) {
            refuseOversized(response, peer);
            return;
        }

        response.setContentType("text/xml");
        xmlrpc.execute(body, response.getOutputStream(), administrators.allows(peer));
    }

    private static void refuseOversized(HttpServletResponse response, String peer) throws IOException {
        logger.warn("DrugRef: refused an XML-RPC request from " + peer + ": body larger than "
                + MAX_REQUEST_BYTES + " bytes");
        response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
    }
}
