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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.Response;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpURI;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.http.MetaData;
import org.eclipse.jetty.http2.ErrorCode;
import org.eclipse.jetty.http2.api.Session;
import org.eclipse.jetty.http2.api.Stream;
import org.eclipse.jetty.http2.client.HTTP2Client;
import org.eclipse.jetty.http2.frames.HeadersFrame;
import org.eclipse.jetty.http2.frames.ResetFrame;
import org.eclipse.jetty.http2.server.HTTP2CServerConnectionFactory;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Tests for the {@link AsyncProxyServlet} class running in an embedded Jetty server.
 *
 * @author Holger Friedrich - Initial contribution
 */
@NonNullByDefault
public class AsyncProxyServletTest {

    // larger than the proxy response buffer, so that the response is committed and data reaches the client
    private static final int CHUNK_SIZE = 48 * 1024;

    private final CountDownLatch backendRelease = new CountDownLatch(1);
    private final CountDownLatch proxyResponseFailed = new CountDownLatch(1);
    private final CountDownLatch chunkWrittenByProxy = new CountDownLatch(1);
    private final CountDownLatch clientFailureNotified = new CountDownLatch(1);
    private final CompletableFuture<Boolean> clientFailedDuringWriteCallback = new CompletableFuture<>();
    private final AtomicInteger bytesWrittenByProxy = new AtomicInteger();

    private volatile boolean holdWriteCallback;

    private @Nullable Server backend;
    private @Nullable Server proxy;
    private @Nullable HTTP2Client client;

    /** Sends one chunk of a never-ending stream, then stays idle until the test is torn down. */
    private class IdleStreamServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(@Nullable HttpServletRequest req, @Nullable HttpServletResponse resp) throws IOException {
            if (resp == null) {
                return;
            }
            resp.setContentType("multipart/x-mixed-replace; boundary=frame");
            resp.getOutputStream().write(new byte[CHUNK_SIZE]);
            resp.getOutputStream().flush();
            try {
                backendRelease.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void awaitClientFailure() {
        if (holdWriteCallback) {
            try {
                clientFailedDuringWriteCallback.complete(clientFailureNotified.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                clientFailedDuringWriteCallback.complete(false);
                Thread.currentThread().interrupt();
            }
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        Server backend = new Server(0);
        ServletContextHandler backendContext = new ServletContextHandler("/");
        backendContext.addServlet(new ServletHolder(new IdleStreamServlet()), "/stream");
        backend.setHandler(backendContext);
        backend.start();
        this.backend = backend;
        int backendPort = ((ServerConnector) backend.getConnectors()[0]).getLocalPort();

        ProxyServletService service = mock(ProxyServletService.class);
        when(service.uriFromRequest(any())).thenReturn(URI.create("http://127.0.0.1:" + backendPort + "/stream"));
        when(service.proxyingVideoWidget(any())).thenReturn(true);
        when(service.isRelayedStatus(anyInt())).thenReturn(true);
        when(service.isRelayedResponseHeader(any())).thenReturn(true);

        Server proxy = new Server();
        HttpConfiguration config = new HttpConfiguration();
        proxy.addConnector(new ServerConnector(proxy, new HTTP2CServerConnectionFactory(config)));
        ServletContextHandler proxyContext = new ServletContextHandler("/");
        ServletHolder holder = new ServletHolder(new AsyncProxyServlet(service) {
            private static final long serialVersionUID = 1L;

            @Override
            @NonNullByDefault({})
            protected StreamWriter newWriteListener(HttpServletRequest request, Response proxyResponse) {
                // registered last, so it is called after Jetty and the proxy have been notified
                ServletContextRequest.getServletContextRequest(request)
                        .addFailureListener(failure -> clientFailureNotified.countDown());
                return new StreamWriter(request, proxyResponse) {
                    private int length;

                    @Override
                    protected void data(byte[] bytes, int offset, int length, Callback callback) {
                        this.length = length;
                        super.data(bytes, offset, length, callback);
                    }

                    @Override
                    protected void complete() {
                        if (bytesWrittenByProxy.addAndGet(length) >= CHUNK_SIZE) {
                            chunkWrittenByProxy.countDown();
                            awaitClientFailure();
                        }
                        super.complete();
                    }
                };
            }

            @Override
            @NonNullByDefault({})
            protected void onProxyResponseFailure(HttpServletRequest clientRequest, HttpServletResponse proxyResponse,
                    Response serverResponse, Throwable failure) {
                proxyResponseFailed.countDown();
                super.onProxyResponseFailure(clientRequest, proxyResponse, serverResponse, failure);
            }
        });
        holder.setAsyncSupported(true);
        proxyContext.addServlet(holder, "/proxy");
        proxy.setHandler(proxyContext);
        proxy.start();
        this.proxy = proxy;

        HTTP2Client client = new HTTP2Client();
        client.start();
        this.client = client;
    }

    @AfterEach
    public void tearDown() throws Exception {
        backendRelease.countDown();
        HTTP2Client client = this.client;
        if (client != null) {
            client.stop();
        }
        Server proxy = this.proxy;
        if (proxy != null) {
            proxy.stop();
        }
        Server backend = this.backend;
        if (backend != null) {
            backend.stop();
        }
    }

    @Test
    @Timeout(30)
    public void clientStreamResetAbortsUpstreamRequest() throws Exception {
        assertClientStreamResetAbortsUpstreamRequest();
    }

    @Test
    @Timeout(30)
    public void clientStreamResetDuringWriteCallbackAbortsUpstreamRequest() throws Exception {
        holdWriteCallback = true;
        assertClientStreamResetAbortsUpstreamRequest();
        assertTrue(clientFailedDuringWriteCallback.get(10, TimeUnit.SECONDS),
                "client failure was not notified while the write callback was running");
    }

    private void assertClientStreamResetAbortsUpstreamRequest() throws Exception {
        HTTP2Client client = this.client;
        Server proxy = this.proxy;
        if (client == null || proxy == null) {
            throw new IllegalStateException("setUp() failed");
        }
        int proxyPort = ((ServerConnector) proxy.getConnectors()[0]).getLocalPort();
        Session session = client.connect(new InetSocketAddress("127.0.0.1", proxyPort), new Session.Listener() {
        }).get(10, TimeUnit.SECONDS);

        CountDownLatch dataReceived = new CountDownLatch(1);
        MetaData.Request request = new MetaData.Request("GET",
                HttpURI.from("http://127.0.0.1:" + proxyPort + "/proxy?sitemap=test&widgetId=0"), HttpVersion.HTTP_2,
                HttpFields.EMPTY);
        Stream stream = session.newStream(new HeadersFrame(request, null, true), new Stream.Listener() {
            @Override
            public void onDataAvailable(@Nullable Stream s) {
                if (s == null) {
                    return;
                }
                Stream.Data data = s.readData();
                if (data != null) {
                    data.release();
                    dataReceived.countDown();
                }
                s.demand();
            }
        }).get(10, TimeUnit.SECONDS);
        assertTrue(dataReceived.await(10, TimeUnit.SECONDS), "no data received through the proxy");
        // a write still pending when the stream is reset would fail and end the request without the fix as well
        assertTrue(chunkWrittenByProxy.await(10, TimeUnit.SECONDS), "chunk not written by the proxy");

        // browsers cancel the stream like this when an MJPEG stream is closed or replaced
        stream.reset(new ResetFrame(stream.getId(), ErrorCode.CANCEL_STREAM_ERROR.code), Callback.NOOP);

        // the backend stays idle, so the upstream request only ends if the proxy aborts it on the client failure
        assertTrue(proxyResponseFailed.await(10, TimeUnit.SECONDS),
                "upstream request was not aborted after the client reset the stream");
    }
}
