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
package org.openhab.core.ui.internal.proxy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Serial;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.StringRequestContent;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.openhab.core.sitemap.Image;
import org.openhab.core.sitemap.Sitemap;
import org.openhab.core.sitemap.Video;
import org.openhab.core.sitemap.registry.SitemapRegistry;
import org.openhab.core.ui.items.ItemUIRegistry;
import org.ops4j.pax.web.service.http.HttpService;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests what the proxy servlets send to the proxied server and what they pass back to the client, with both servlets
 * and a stand-in for the proxied server running in an embedded Jetty.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ProxyServletRelayTest {

    private static final String SITEMAP_NAME = "home";
    private static final String IMAGE_WIDGET_ID = "0";
    private static final String VIDEO_WIDGET_ID = "1";
    private static final String ASYNC_PATH = "/proxy";
    private static final String BLOCKING_PATH = "/blocking";
    private static final byte[] PICTURE = "picture".getBytes(StandardCharsets.UTF_8);
    private static final String MJPEG_FRAME = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + PICTURE.length
            + "\r\n\r\n" + new String(PICTURE, StandardCharsets.UTF_8) + "\r\n";

    private @Mock @NonNullByDefault({}) ItemUIRegistry itemUIRegistryMock;
    private @Mock @NonNullByDefault({}) HttpService httpServiceMock;
    private @Mock @NonNullByDefault({}) SitemapRegistry sitemapRegistryMock;
    private @Mock @NonNullByDefault({}) AuthFilter authFilterMock;
    private @Mock @NonNullByDefault({}) SecurityContext userContextMock;
    private @Mock @NonNullByDefault({}) Sitemap sitemapMock;
    private @Mock @NonNullByDefault({}) Image imageWidgetMock;
    private @Mock @NonNullByDefault({}) Video videoWidgetMock;

    private final Server server = new Server();
    private final HttpClient client = new HttpClient();
    private final List<UpstreamRequest> upstreamRequests = new CopyOnWriteArrayList<>();
    private final CountDownLatch endlessBodyClosed = new CountDownLatch(1);
    private @NonNullByDefault({}) ServerConnector connector;

    private record UpstreamRequest(String method, HttpFields headers, byte[] body) {
    }

    /**
     * Stands in for the server behind the widget URL: records every request and answers according to the path, with a
     * picture by default.
     */
    @NonNullByDefault({})
    private class UpstreamServlet extends HttpServlet {
        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
            HttpFields.Mutable headers = HttpFields.build();
            for (String name : Collections.list(request.getHeaderNames())) {
                for (String value : Collections.list(request.getHeaders(name))) {
                    headers.add(name, value);
                }
            }
            upstreamRequests.add(new UpstreamRequest(request.getMethod(), headers.asImmutable(),
                    request.getInputStream().readAllBytes()));

            response.addHeader(HttpHeader.SET_COOKIE.asString(), "X-OPENHAB-SESSIONID=device; Path=/; HttpOnly");
            response.setHeader("X-Device", "camera");
            switch (String.valueOf(request.getPathInfo())) {
                case "/page.html" -> {
                    response.setContentType("text/html");
                    response.setHeader("Content-Security-Policy", "script-src *");
                    response.getWriter().write("<html><script>steal()</script></html>");
                }
                case "/redirect" -> {
                    response.setStatus(HttpServletResponse.SC_FOUND);
                    response.setHeader(HttpHeader.LOCATION.asString(),
                            request.getRequestURL().toString().replace("/redirect", "/picture.jpg"));
                    response.getWriter().write("moved");
                }
                case "/login" -> {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setHeader(HttpHeader.WWW_AUTHENTICATE.asString(), "Basic realm=\"openHAB\"");
                    response.getWriter().write("login");
                }
                case "/proxy-login" -> {
                    response.setStatus(HttpServletResponse.SC_PROXY_AUTHENTICATION_REQUIRED);
                    response.setHeader(HttpHeader.PROXY_AUTHENTICATE.asString(), "Basic realm=\"openHAB\"");
                    response.getWriter().write("login");
                }
                case "/not-modified" -> response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
                case "/endless-redirect" -> {
                    response.setStatus(HttpServletResponse.SC_FOUND);
                    response.setHeader(HttpHeader.LOCATION.asString(),
                            request.getRequestURL().toString().replace("/endless-redirect", "/picture.jpg"));
                    try {
                        // ends when the proxy closes the connection, at the latest after 20 seconds
                        for (int i = 0; i < 200; i++) {
                            response.getOutputStream().write("moved".getBytes(StandardCharsets.UTF_8));
                            response.flushBuffer();
                            Thread.sleep(100);
                        }
                    } catch (IOException e) {
                        endlessBodyClosed.countDown();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                case "/stream.mjpg" -> {
                    response.setContentType("multipart/x-mixed-replace; boundary=frame");
                    for (int i = 0; i < 3; i++) {
                        response.getOutputStream().write(MJPEG_FRAME.getBytes(StandardCharsets.UTF_8));
                        response.flushBuffer();
                    }
                }
                default -> {
                    response.setContentType("image/jpeg");
                    response.setHeader(HttpHeader.ETAG.asString(), "\"tag\"");
                    response.setHeader(HttpHeader.CACHE_CONTROL.asString(), "max-age=60");
                    response.setHeader(HttpHeader.VARY.asString(), "Accept-Encoding");
                    response.setContentLength(PICTURE.length);
                    response.getOutputStream().write(PICTURE);
                }
            }
        }
    }

    /**
     * Stands in for a proxied server that answers one request with a status line and response headers of the given
     * size, and counts the bytes it could send before the client closed the connection.
     */
    private static class RawUpstream implements AutoCloseable {
        private final ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        private final AtomicLong written = new AtomicLong();
        private final Thread thread;

        /**
         * @param headerBytes the size of the response headers
         * @param oneLine true to send them as one header line, false as many lines of 100 bytes, which are not too
         *            short, as Jetty logs every header field at debug level and so slows down the test
         * @param complete true to end the headers and send the picture, false to stop sending without ending them
         */
        RawUpstream(int headerBytes, boolean oneLine, boolean complete) throws IOException {
            thread = new Thread(() -> serve(headerBytes, oneLine, complete), "raw-upstream");
            thread.setDaemon(true);
            thread.start();
        }

        private void serve(int headerBytes, boolean oneLine, boolean complete) {
            try (Socket socket = serverSocket.accept()) {
                InputStream in = socket.getInputStream();
                int matched = 0;
                while (matched < 4) {
                    int b = in.read();
                    if (b < 0) {
                        return;
                    }
                    matched = b == "\r\n\r\n".charAt(matched) ? matched + 1 : (b == '\r' ? 1 : 0);
                }
                OutputStream out = socket.getOutputStream();
                write(out, "HTTP/1.1 200 OK\r\n".getBytes(StandardCharsets.US_ASCII));
                if (oneLine) {
                    write(out, "X-Long: ".getBytes(StandardCharsets.US_ASCII));
                }
                byte[] chunk = (oneLine ? "a".repeat(1000) : ("a: " + "b".repeat(95) + "\r\n").repeat(10))
                        .getBytes(StandardCharsets.US_ASCII);
                for (int sent = 0; sent < headerBytes; sent += chunk.length) {
                    write(out, chunk);
                }
                if (complete) {
                    write(out, ((oneLine ? "\r\n" : "") + "Content-Type: image/jpeg\r\nContent-Length: "
                            + PICTURE.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    write(out, PICTURE);
                }
                out.flush();
                in.read();
            } catch (IOException e) {
                // the client closed the connection
            }
        }

        private void write(OutputStream out, byte[] bytes) throws IOException {
            out.write(bytes);
            written.addAndGet(bytes.length);
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        long getWritten() throws InterruptedException {
            thread.join(10000);
            return written.get();
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        when(userContextMock.isUserInRole(Role.USER)).thenReturn(true);
        when(authFilterMock.getSecurityContext(any(HttpServletRequest.class), anyBoolean()))
                .thenReturn(userContextMock);
        ProxyServletService service = new ProxyServletService(httpServiceMock, itemUIRegistryMock, sitemapRegistryMock,
                authFilterMock, Map.of());

        ServletContextHandler context = new ServletContextHandler();
        ServletHolder asyncHolder = new ServletHolder(new AsyncProxyServlet(service));
        asyncHolder.setInitParameter("maxThreads", "8");
        asyncHolder.setAsyncSupported(true);
        context.addServlet(asyncHolder, ASYNC_PATH);
        context.addServlet(new ServletHolder(new BlockingProxyServlet(service)), BLOCKING_PATH);
        context.addServlet(new ServletHolder(new UpstreamServlet()), "/upstream/*");
        server.setHandler(context);
        connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        server.addConnector(connector);
        server.start();
        client.start();

        when(sitemapRegistryMock.get(SITEMAP_NAME)).thenReturn(sitemapMock);
        when(itemUIRegistryMock.getWidget(sitemapMock, IMAGE_WIDGET_ID)).thenReturn(imageWidgetMock);
        when(imageWidgetMock.getItem()).thenReturn(null);
        when(itemUIRegistryMock.getWidget(sitemapMock, VIDEO_WIDGET_ID)).thenReturn(videoWidgetMock);
        when(videoWidgetMock.getItem()).thenReturn(null);
        when(videoWidgetMock.getUrl())
                .thenReturn(String.format("http://127.0.0.1:%d/upstream/picture.jpg", connector.getLocalPort()));
        setWidgetUrl("http://127.0.0.1:%d/upstream/picture.jpg");
    }

    @AfterEach
    public void tearDown() throws Exception {
        client.stop();
        server.stop();
    }

    /**
     * Sets the URL of the image widget; a "%d" in it is replaced by the port of the embedded server.
     */
    private void setWidgetUrl(String url) {
        when(imageWidgetMock.getUrl()).thenReturn(String.format(url, connector.getLocalPort()));
    }

    private URI proxyUri(String path) {
        return proxyUri(path, IMAGE_WIDGET_ID);
    }

    private URI proxyUri(String path, String widgetId) {
        return URI.create("http://127.0.0.1:" + connector.getLocalPort() + path + "?sitemap=" + SITEMAP_NAME
                + "&widgetId=" + widgetId);
    }

    private UpstreamRequest singleUpstreamRequest() {
        assertEquals(1, upstreamRequests.size());
        return upstreamRequests.getFirst();
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void clientCredentialsAreNotForwarded(String path) throws Exception {
        client.newRequest(proxyUri(path)).timeout(10, TimeUnit.SECONDS).send();
        ContentResponse response = client.newRequest(proxyUri(path))
                .headers(headers -> headers.add(HttpHeader.AUTHORIZATION, "Bearer oh.client.secret")
                        .add("X-OPENHAB-TOKEN", "oh.client.secret").add(HttpHeader.COOKIE, "X-OPENHAB-SESSIONID=secret")
                        .add(HttpHeader.REFERER, "http://openhab.local/basicui/app"))
                .timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        assertArrayEquals(PICTURE, response.getContent());
        assertEquals(2, upstreamRequests.size());
        HttpFields upstreamHeaders = upstreamRequests.getLast().headers();
        assertNull(upstreamHeaders.get(HttpHeader.AUTHORIZATION));
        assertNull(upstreamHeaders.get("X-OPENHAB-TOKEN"));
        assertNull(upstreamHeaders.get(HttpHeader.COOKIE));
        assertNull(upstreamHeaders.get(HttpHeader.REFERER));
        assertNull(upstreamHeaders.get(HttpHeader.VIA));
        assertNull(upstreamHeaders.get(HttpHeader.FORWARDED));
        assertNull(upstreamHeaders.get(HttpHeader.X_FORWARDED_FOR));
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void credentialsOfWidgetUrlReplaceThoseOfClient(String path) throws Exception {
        setWidgetUrl("http://camera:secret@127.0.0.1:%d/upstream/picture.jpg");

        client.newRequest(proxyUri(path))
                .headers(headers -> headers.add(HttpHeader.AUTHORIZATION, "Bearer oh.client.secret"))
                .timeout(10, TimeUnit.SECONDS).send();

        assertEquals(
                List.of("Basic "
                        + Base64.getEncoder().encodeToString("camera:secret".getBytes(StandardCharsets.UTF_8))),
                singleUpstreamRequest().headers().getValuesList(HttpHeader.AUTHORIZATION));
    }

    @Test
    public void headersDescribingTheContentAreForwarded() throws Exception {
        client.newRequest(proxyUri(ASYNC_PATH))
                .headers(headers -> headers.put(HttpHeader.ACCEPT, "image/*").put(HttpHeader.RANGE, "bytes=0-3")
                        .put(HttpHeader.IF_NONE_MATCH, "\"tag\"").put(HttpHeader.USER_AGENT, "test client")
                        .put("X-Custom", "custom"))
                .timeout(10, TimeUnit.SECONDS).send();

        HttpFields upstreamHeaders = singleUpstreamRequest().headers();
        assertEquals("image/*", upstreamHeaders.get(HttpHeader.ACCEPT));
        assertEquals("bytes=0-3", upstreamHeaders.get(HttpHeader.RANGE));
        assertEquals("\"tag\"", upstreamHeaders.get(HttpHeader.IF_NONE_MATCH));
        assertEquals("test client", upstreamHeaders.get(HttpHeader.USER_AGENT));
        assertNull(upstreamHeaders.get("X-Custom"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "POST", "PUT", "DELETE", "PATCH", "PROPFIND", "OPTIONS" })
    public void methodsOtherThanGetAndHeadAreRefused(String method) throws Exception {
        ContentResponse response = client.newRequest(proxyUri(ASYNC_PATH)).method(method)
                .body(new StringRequestContent("text/plain", "new picture")).timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_METHOD_NOT_ALLOWED, response.getStatus());
        assertEquals("GET, HEAD", response.getHeaders().get(HttpHeader.ALLOW));
        assertEquals(List.of(), upstreamRequests);
    }

    @ParameterizedTest
    @CsvSource({ "POST, text/plain", "POST, application/x-www-form-urlencoded", "PUT, image/jpeg", "DELETE, ''" })
    public void blockingServletDoesNotRelayOtherMethods(String method, String contentType) throws Exception {
        client.newRequest(proxyUri(BLOCKING_PATH)).method(method).body(new StringRequestContent(contentType, "x=1"))
                .timeout(10, TimeUnit.SECONDS).send();

        assertEquals(List.of(), upstreamRequests);
    }

    @Test
    public void bodyOfGetIsNotForwarded() throws Exception {
        ContentResponse response = client.newRequest(proxyUri(ASYNC_PATH))
                .body(new StringRequestContent("text/plain", "GET /settings HTTP/1.1\r\nX: "))
                .timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        UpstreamRequest upstream = singleUpstreamRequest();
        assertEquals("GET", upstream.method());
        assertEquals(0, upstream.body().length);
        assertNull(upstream.headers().get(HttpHeader.CONTENT_LENGTH));
        assertNull(upstream.headers().get(HttpHeader.CONTENT_TYPE));
        assertNull(upstream.headers().get(HttpHeader.TRANSFER_ENCODING));
    }

    @Test
    public void headIsProxied() throws Exception {
        ContentResponse response = client.newRequest(proxyUri(ASYNC_PATH)).method("HEAD").timeout(10, TimeUnit.SECONDS)
                .send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        assertEquals("HEAD", singleUpstreamRequest().method());
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void headersDescribingThePictureArePassedOn(String path) throws Exception {
        ContentResponse response = client.newRequest(proxyUri(path)).timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        assertArrayEquals(PICTURE, response.getContent());
        assertEquals("image/jpeg", response.getHeaders().get(HttpHeader.CONTENT_TYPE));
        assertEquals("\"tag\"", response.getHeaders().get(HttpHeader.ETAG));
        assertEquals("max-age=60", response.getHeaders().get(HttpHeader.CACHE_CONTROL));
        assertEquals("Accept-Encoding", response.getHeaders().get(HttpHeader.VARY));
        assertNull(response.getHeaders().get(HttpHeader.SET_COOKIE));
        assertNull(response.getHeaders().get("X-Device"));
    }

    @Test
    public void mjpegStreamIsPassedOn() throws Exception {
        setWidgetUrl("http://127.0.0.1:%d/upstream/stream.mjpg");

        ContentResponse response = client.newRequest(proxyUri(ASYNC_PATH)).timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        String contentType = response.getHeaders().get(HttpHeader.CONTENT_TYPE);
        assertTrue(contentType.startsWith("multipart/x-mixed-replace") && contentType.contains("boundary=frame"),
                contentType);
        assertEquals(MJPEG_FRAME.repeat(3), response.getContentAsString());
    }

    @Test
    public void videoIsNotCachedWhateverTheDeviceSays() throws Exception {
        ContentResponse response = client.newRequest(proxyUri(ASYNC_PATH, VIDEO_WIDGET_ID))
                .timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        assertEquals("no-cache, no-store, must-revalidate", response.getHeaders().get(HttpHeader.CACHE_CONTROL));
        assertEquals("no-cache", response.getHeaders().get(HttpHeader.PRAGMA));
        assertEquals("0", response.getHeaders().get(HttpHeader.EXPIRES));
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void pageOfProxiedServerIsSandboxed(String path) throws Exception {
        setWidgetUrl("http://127.0.0.1:%d/upstream/page.html");

        ContentResponse response = client.newRequest(proxyUri(path)).timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_OK, response.getStatus());
        assertEquals(List.of("sandbox"), response.getHeaders().getValuesList("Content-Security-Policy"));
        assertEquals("nosniff", response.getHeaders().get("X-Content-Type-Options"));
        assertNull(response.getHeaders().get(HttpHeader.SET_COOKIE));
    }

    @ParameterizedTest
    @CsvSource({ "/proxy, /redirect", "/proxy, /login", "/proxy, /proxy-login", "/blocking, /redirect",
            "/blocking, /login", "/blocking, /proxy-login" })
    public void redirectsAndRequestsForCredentialsAreNotPassedOn(String path, String upstreamPath) throws Exception {
        setWidgetUrl("http://127.0.0.1:%d/upstream" + upstreamPath);

        ContentResponse response = client.newRequest(proxyUri(path)).timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_BAD_GATEWAY, response.getStatus());
        assertNull(response.getHeaders().get(HttpHeader.LOCATION));
        assertNull(response.getHeaders().get(HttpHeader.WWW_AUTHENTICATE));
        assertNull(response.getHeaders().get(HttpHeader.PROXY_AUTHENTICATE));
        assertNull(response.getHeaders().get(HttpHeader.SET_COOKIE));
        String body = response.getContentAsString();
        assertFalse(body.contains("moved") || body.contains("login"), body);
        // the redirect is not followed either
        assertEquals(1, upstreamRequests.size());
    }

    @Test
    public void notModifiedIsPassedOn() throws Exception {
        setWidgetUrl("http://127.0.0.1:%d/upstream/not-modified");

        ContentResponse response = client.newRequest(proxyUri(ASYNC_PATH))
                .headers(headers -> headers.put(HttpHeader.IF_NONE_MATCH, "\"tag\"")).timeout(10, TimeUnit.SECONDS)
                .send();

        assertEquals(HttpServletResponse.SC_NOT_MODIFIED, response.getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void refusedStatusIsAnsweredWithoutWaitingForTheBody(String path) throws Exception {
        setWidgetUrl("http://127.0.0.1:%d/upstream/endless-redirect");

        ContentResponse response = client.newRequest(proxyUri(path)).timeout(10, TimeUnit.SECONDS).send();

        assertEquals(HttpServletResponse.SC_BAD_GATEWAY, response.getStatus());
        assertNull(response.getHeaders().get(HttpHeader.LOCATION));
        // the proxy closed the connection to the device instead of reading the body to its end
        assertTrue(endlessBodyClosed.await(10, TimeUnit.SECONDS));
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void refusedStatusIsAnsweredWith502AlsoWhenContinueIsExpected(String path) throws Exception {
        setWidgetUrl("http://127.0.0.1:%d/upstream/endless-redirect");

        // sent without the HTTP client, which leaves out "Expect: 100-continue" for a request without content
        URI uri = proxyUri(path);
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(10000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET " + uri.getRawPath() + "?" + uri.getRawQuery() + " HTTP/1.1\r\nHost: " + uri.getHost() + ":"
                    + uri.getPort() + "\r\nExpect: 100-continue\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = in.readLine();
            while (statusLine != null && (statusLine.startsWith("HTTP/1.1 100") || statusLine.isEmpty())) {
                statusLine = in.readLine();
            }
            assertEquals("HTTP/1.1 502", statusLine == null ? null : statusLine.substring(0, 12), statusLine);
        }
        assertTrue(endlessBodyClosed.await(10, TimeUnit.SECONDS));
    }

    @ParameterizedTest
    @CsvSource({ "/proxy, false", "/proxy, true", "/blocking, false", "/blocking, true" })
    public void responseHeadersWithoutEndAreRefused(String path, boolean oneLine) throws Exception {
        int headerBytes = 16 * 1024 * 1024;
        try (RawUpstream upstream = new RawUpstream(headerBytes, oneLine, false)) {
            setWidgetUrl("http://127.0.0.1:" + upstream.getPort() + "/picture.jpg");

            ContentResponse response = client.newRequest(proxyUri(path)).timeout(30, TimeUnit.SECONDS).send();

            assertNotEquals(HttpServletResponse.SC_OK, response.getStatus());
            // the proxy stopped reading long before the server had sent everything
            assertTrue(upstream.getWritten() < headerBytes, String.valueOf(upstream.getWritten()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { ASYNC_PATH, BLOCKING_PATH })
    public void largeResponseHeadersBelowLimitArePassed(String path) throws Exception {
        try (RawUpstream upstream = new RawUpstream(32 * 1024, false, true)) {
            setWidgetUrl("http://127.0.0.1:" + upstream.getPort() + "/picture.jpg");

            ContentResponse response = client.newRequest(proxyUri(path)).timeout(30, TimeUnit.SECONDS).send();

            assertEquals(HttpServletResponse.SC_OK, response.getStatus());
            assertArrayEquals(PICTURE, response.getContent());
        }
    }
}
