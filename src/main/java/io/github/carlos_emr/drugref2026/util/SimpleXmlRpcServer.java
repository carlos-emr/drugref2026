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

import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.Vector;

import org.apache.logging.log4j.Logger;

/**
 * Minimal XML-RPC 1.0 server that dispatches method calls to a handler object
 * via reflection. Replaces the removed {@code org.apache.xmlrpc.XmlRpcServer}.
 *
 * <p>Only the methods named in the server's two lists are callable. Method names in
 * the XML-RPC request are matched to Java method names on the handler; parameter
 * types are matched by count and the handler method is invoked via reflection.
 * A public handler method that is not listed answers exactly like one that does not
 * exist, so the lists, not Java visibility, define the remote surface: reflection over
 * every public method had also exposed {@code Object}'s methods and any helper that
 * happened to be public.</p>
 *
 * <p>The caller decides how much of the request it will read; this class never reads
 * a stream itself (see {@code DrugrefService}, which bounds the body).</p>
 */
public class SimpleXmlRpcServer {

    private static final Logger logger = MiscUtils.getLogger();

    /**
     * Fault code answered when a listed administrative method is called by a caller
     * not cleared to administer. Non-zero on purpose: CARLOS reads fault code 0 as
     * "no result" and logs a non-zero code as an error, which is what this is.
     */
    public static final int FAULT_NOT_PERMITTED = 403;

    private final Object handler;
    private final Set<String> readOnlyMethods;
    private final Set<String> administrativeMethods;

    /**
     * Creates a server that dispatches XML-RPC calls to the given handler object.
     *
     * @param handler               the object whose methods serve as XML-RPC endpoints
     * @param readOnlyMethods       names callable by every caller the endpoint admits
     * @param administrativeMethods names callable only when {@link #execute} is told the
     *                              caller may administer
     * @throws IllegalArgumentException if a name appears in both lists
     */
    public SimpleXmlRpcServer(Object handler, Set<String> readOnlyMethods, Set<String> administrativeMethods) {
        Set<String> overlap = new HashSet<>(readOnlyMethods);
        overlap.retainAll(administrativeMethods);
        if (!overlap.isEmpty()) {
            throw new IllegalArgumentException("methods listed as both read-only and administrative: " + overlap);
        }
        this.handler = handler;
        this.readOnlyMethods = Set.copyOf(readOnlyMethods);
        this.administrativeMethods = Set.copyOf(administrativeMethods);
    }

    /**
     * Parses an XML-RPC request, invokes the named method on the handler if the caller
     * may call it, and writes the XML-RPC response (a fault on any failure).
     *
     * @param request       the complete request body, already read and size-checked
     * @param out           the response output stream
     * @param mayAdminister whether the caller may invoke the administrative methods
     * @param caller        the caller's address for log lines, already made safe to log
     *                      ({@link RemoteAddressAllowlist#forLog}); logged as given
     */
    public void execute(byte[] request, OutputStream out, boolean mayAdminister, String caller) {
        String responseXml;
        try {
            String requestXml = new String(request, StandardCharsets.UTF_8);
            Object[] parsed = XmlRpcUtils.parseRequest(requestXml);
            String methodName = (String) parsed[0];
            @SuppressWarnings("unchecked")
            Vector<Object> params = (Vector<Object>) parsed[1];

            logger.debug("XML-RPC call: " + methodName + " with " + params.size() + " params");

            if (administrativeMethods.contains(methodName)) {
                if (!mayAdminister) {
                    // methodName is one of the listed administrative names here, never request text.
                    logger.warn("DrugRef: refused administrative XML-RPC call '" + methodName + "' from "
                            + caller + ": not loopback, or not in both drugref.adminAllowedRemoteAddresses"
                            + " and drugref.allowedRemoteAddresses");
                    throw new XmlRpcFaultException(FAULT_NOT_PERMITTED, "'" + methodName
                            + "' may only be called from loopback or from an address in both"
                            + " drugref.adminAllowedRemoteAddresses and drugref.allowedRemoteAddresses");
                }
            } else if (!readOnlyMethods.contains(methodName)) {
                throw new XmlRpcFaultException(0, "No method '" + methodName + "' with "
                        + params.size() + " parameter(s) is available");
            }

            Object result = invokeMethod(methodName, params);
            responseXml = XmlRpcUtils.buildResponse(result);
        } catch (XmlRpcFaultException e) {
            responseXml = XmlRpcUtils.buildFaultResponse(e.code, e.getMessage());
        } catch (Exception e) {
            logger.error("XML-RPC execution error", e);
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getName();
            responseXml = XmlRpcUtils.buildFaultResponse(0, message);
        }

        try {
            byte[] bytes = responseXml.getBytes(StandardCharsets.UTF_8);
            out.write(bytes);
            out.flush();
        } catch (Exception e) {
            logger.error("Failed to write XML-RPC response", e);
        }
    }

    /**
     * Invokes the named method on the handler object via reflection.
     * Matches by method name and parameter count, then attempts type coercion
     * for common XML-RPC to Java type mismatches (e.g., Integer to int, String to int).
     */
    private Object invokeMethod(String methodName, Vector<Object> params) throws Exception {
        Method[] methods = handler.getClass().getMethods();

        for (Method method : methods) {
            if (!method.getName().equals(methodName)) continue;
            Class<?>[] paramTypes = method.getParameterTypes();
            if (paramTypes.length != params.size()) continue;

            Object[] args = new Object[paramTypes.length];
            boolean match = true;
            for (int i = 0; i < paramTypes.length; i++) {
                args[i] = coerce(params.get(i), paramTypes[i]);
                if (args[i] == null && paramTypes[i].isPrimitive()) {
                    match = false;
                    break;
                }
            }

            if (match) {
                try {
                    Object result = method.invoke(handler, args);
                    return result;
                } catch (java.lang.reflect.InvocationTargetException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof Exception ex) throw ex;
                    throw e;
                }
            }
        }

        throw new XmlRpcFaultException(0, "No method '" + methodName + "' with "
                + params.size() + " parameter(s) is available");
    }

    /**
     * Coerces an XML-RPC value to the expected Java parameter type.
     * Handles common conversions like Integer to int/long, String to int, etc.
     */
    private Object coerce(Object value, Class<?> targetType) {
        if (value == null) return null;

        // Direct assignability
        if (targetType.isInstance(value)) return value;

        // Primitive type handling
        if (targetType == int.class || targetType == Integer.class) {
            if (value instanceof Integer i) return i;
            if (value instanceof String s) return Integer.parseInt(s);
        }
        if (targetType == long.class || targetType == Long.class) {
            if (value instanceof Integer i) return (long) i;
            if (value instanceof String s) return Long.parseLong(s);
        }
        if (targetType == boolean.class || targetType == Boolean.class) {
            if (value instanceof Boolean b) return b;
            if (value instanceof String s) return Boolean.parseBoolean(s);
        }
        if (targetType == double.class || targetType == Double.class) {
            if (value instanceof Double d) return d;
            if (value instanceof Integer i) return (double) i;
            if (value instanceof String s) return Double.parseDouble(s);
        }
        if (targetType == String.class) {
            return value.toString();
        }

        // Vector/Hashtable pass through (XML-RPC arrays/structs)
        if (targetType == Vector.class && value instanceof Vector) return value;
        if (targetType == java.util.Hashtable.class && value instanceof java.util.Hashtable) return value;

        return value;
    }
}
