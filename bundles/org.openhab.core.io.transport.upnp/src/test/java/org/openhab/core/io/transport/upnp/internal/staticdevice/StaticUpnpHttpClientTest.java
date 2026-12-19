/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.io.transport.upnp.internal.staticdevice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sun.net.httpserver.HttpServer;

/**
 * Unit tests for {@link StaticUpnpHttpClient} security policies, timeouts, and sanitization.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
class StaticUpnpHttpClientTest {

    private @NonNullByDefault({}) HttpServer server;
    private String baseUrl = "";

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void isAllowedTargetUriEnforcesStrictSameHostPolicy() {
        assertTrue(StaticUpnpHttpClient.isAllowedTargetUri(null, "192.0.2.10"));
        assertTrue(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("/xml/scpd.xml"), "192.0.2.10"));
        assertTrue(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("http://192.0.2.10:1400/xml/scpd.xml"),
                "192.0.2.10"));
        assertTrue(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("https://Speaker.Local/a"), "speaker.local"));

        // Rejected cases
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("http://198.51.100.5/a"), "192.0.2.10"));
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("//evil.example/a"), "192.0.2.10"));
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("http://user@192.0.2.10/a"), "192.0.2.10"));
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("ftp://192.0.2.10/a"), "192.0.2.10"));
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("file:/etc/passwd"), "192.0.2.10"));
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("http:evil.example"), "192.0.2.10"));
        assertFalse(StaticUpnpHttpClient.isAllowedTargetUri(URI.create("http://192.0.2.10/a#frag"), "192.0.2.10"));
    }

    @Test
    void sanitizeForLogStripsControlCharsAndTruncates() {
        assertEquals("UDN  FAKE LOG", StaticUpnpHttpClient.sanitizeForLog("UDN\r\nFAKE\tLOG"));
        String longValue = "A".repeat(200);
        String sanitized = StaticUpnpHttpClient.sanitizeForLog(longValue);
        assertEquals(131, sanitized.length());
        assertTrue(sanitized.endsWith("..."));
    }

    @Test
    void cleanXmlStripsBomAndTrailingNuls() {
        assertEquals("<root/>", StaticUpnpHttpClient.cleanXml("\uFEFF<root/>\0\0"));
    }

    @Test
    void refusesRedirectsAndOversizedBodies() {
        server.createContext("/redir", exchange -> {
            exchange.getResponseHeaders().add("Location", baseUrl + "/ok");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/big", exchange -> {
            byte[] payload = "x".repeat(4096).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });

        try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(1000, 1000, 1024, null)) {
            IOException redirectEx = assertThrows(IOException.class,
                    () -> client.fetchXml(URI.create(baseUrl + "/redir"), "127.0.0.1"));
            String redirectMsg = redirectEx.getMessage();
            assertTrue(redirectMsg != null && redirectMsg.contains("redirect"));

            IOException sizeEx = assertThrows(IOException.class,
                    () -> client.fetchXml(URI.create(baseUrl + "/big"), "127.0.0.1"));
            String sizeMsg = sizeEx.getMessage();
            assertTrue(sizeMsg != null && sizeMsg.contains("maximum size"));
        }
    }

    @Test
    @Timeout(5)
    void enforcesTotalDeadlineAgainstSlowDripResponses() {
        server.createContext("/slow", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < 10; i++) {
                    out.write('a');
                    out.flush();
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(1000, 300, 65_536, null)) {
            assertThrows(IOException.class, () -> client.fetchXml(URI.create(baseUrl + "/slow"), "127.0.0.1"));
        }
    }

    @Test
    @Timeout(5)
    void enforcesTotalDeadlineAgainstZeroByteStallAfterHeaders() {
        server.createContext("/stall", exchange -> {
            exchange.sendResponseHeaders(200, 100);
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });

        try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(1000, 300, 65_536, null)) {
            assertThrows(IOException.class, () -> client.fetchXml(URI.create(baseUrl + "/stall"), "127.0.0.1"));
        }
    }
}
