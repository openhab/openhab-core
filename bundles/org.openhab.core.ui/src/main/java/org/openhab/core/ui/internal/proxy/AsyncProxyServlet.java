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

import java.io.IOException;
import java.io.Serial;
import java.util.Collections;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.Response;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This version of the proxy servlet uses asynchronous I/O and request processing, and is based on Jetty's proxy
 * servlets. It depends on Servlet API 3.0 or later.
 *
 * @author John Cocula - Initial contribution
 */
public class AsyncProxyServlet extends org.eclipse.jetty.ee10.proxy.AsyncProxyServlet {

    @Serial
    private static final long serialVersionUID = -4716754591953017795L;

    /**
     * The only request headers of the client that are passed on to the proxied server: the ones that describe the
     * wanted content. All others, in particular the credentials and cookies the client sends to openHAB, stay here.
     */
    private static final Set<String> FORWARDED_REQUEST_HEADERS = Set.of("accept", "accept-encoding", "accept-language",
            "cache-control", "if-match", "if-modified-since", "if-none-match", "if-range", "if-unmodified-since",
            "pragma", "range", "user-agent");

    private final Logger logger = LoggerFactory.getLogger(AsyncProxyServlet.class);

    private final ProxyServletService service;

    AsyncProxyServlet(ProxyServletService service) {
        this.service = service;
    }

    @Override
    public String getServletInfo() {
        return "Proxy (async)";
    }

    /**
     * Only fetch the content: any other method is refused before the target is looked up, so that no request body is
     * read, and before anything is sent to the proxied server.
     */
    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String method = request.getMethod();
        if (!HttpMethod.GET.is(method) && !HttpMethod.HEAD.is(method)) {
            response.setHeader(HttpHeader.ALLOW.asString(), "GET, HEAD");
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        super.service(request, response);
    }

    /**
     * A GET or HEAD with a body is passed on without it.
     */
    @Override
    protected boolean hasContent(HttpServletRequest clientRequest) {
        return false;
    }

    /**
     * Override <code>newHttpClient</code> so we can proxy to HTTPS URIs, do not keep unused destinations forever and
     * limit the size of the response headers.
     */
    @Override
    protected HttpClient newHttpClient() {
        HttpClient httpClient = new HttpClient();
        httpClient.setSslContextFactory(new SslContextFactory.Client());
        httpClient.setDestinationIdleTimeout(ProxyServletService.DESTINATION_IDLE_TIMEOUT);
        httpClient.setMaxResponseHeadersSize(ProxyServletService.MAX_RESPONSE_HEADERS_SIZE);
        return httpClient;
    }

    @Override
    protected void sendProxyRequest(HttpServletRequest clientRequest, HttpServletResponse proxyResponse,
            Request proxyRequest) {
        if (service.proxyingVideoWidget(clientRequest)) {
            // We disable the timeout for video
            proxyRequest.timeout(0, TimeUnit.MILLISECONDS);
        }

        // Jetty's proxy registers no AsyncListener, so a client-side failure (e.g. the browser cancelling the HTTP/2
        // stream of an MJPEG video) is not acted upon: the upstream request keeps streaming until the next write
        // fails, and Jetty then logs "onError not handled due to invalid requestState". Aborting the upstream request
        // here terminates both sides immediately.
        clientRequest.getAsyncContext().addListener(new AsyncListener() {
            @Override
            public void onError(AsyncEvent event) {
                proxyRequest.abort(event.getThrowable());
            }

            @Override
            public void onComplete(AsyncEvent event) {
            }

            @Override
            public void onTimeout(AsyncEvent event) {
            }

            @Override
            public void onStartAsync(AsyncEvent event) {
            }
        });

        // Jetty does not call the AsyncListener if the client fails while a write callback is still running, but it
        // calls the failure listener of the underlying request in that case as well. Aborting twice has no effect.
        ServletContextRequest.getServletContextRequest(clientRequest).addFailureListener(proxyRequest::abort);

        super.sendProxyRequest(clientRequest, proxyResponse, proxyRequest);
    }

    /**
     * Copy only the headers in {@link #FORWARDED_REQUEST_HEADERS} and add a Basic Authentication header if user and
     * password are specified in the URI.
     */
    @Override
    protected void copyRequestHeaders(HttpServletRequest clientRequest, Request proxyRequest) {
        proxyRequest.headers(headers -> {
            headers.clear();
            for (String name : Collections.list(clientRequest.getHeaderNames())) {
                if (FORWARDED_REQUEST_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                    for (String value : Collections.list(clientRequest.getHeaders(name))) {
                        headers.add(name, value);
                    }
                }
            }
        });

        service.maybeAppendAuthHeader(service.uriFromRequest(clientRequest), proxyRequest);
    }

    /**
     * Add no Via and Forwarded headers, which would tell the proxied server the addresses of openHAB and of the
     * client.
     */
    @Override
    protected void addProxyHeaders(HttpServletRequest clientRequest, Request proxyRequest) {
    }

    /**
     * Pass on the status and the headers that describe the content, but no redirect or request for credentials, and
     * keep the browser from treating the content as a page of openHAB. Videos are never cached, whatever the proxied
     * server says.
     */
    @Override
    protected void onServerResponseHeaders(HttpServletRequest clientRequest, HttpServletResponse proxyResponse,
            Response serverResponse) {
        if (service.isRelayedStatus(serverResponse.getStatus())) {
            super.onServerResponseHeaders(clientRequest, proxyResponse, serverResponse);
        } else {
            logger.debug("Proxied server {} answered {}, passing on 502 instead", serverResponse.getRequest().getHost(),
                    serverResponse.getStatus());
            proxyResponse.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
            // nothing of the response is passed on, so the body is not awaited: a device could send it forever
            serverResponse.abort(new IOException("Status " + serverResponse.getStatus() + " is not passed on"));
        }
        if (service.proxyingVideoWidget(clientRequest)) {
            // We request the browser to not cache the video
            proxyResponse.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
            proxyResponse.setHeader("Pragma", "no-cache");
            proxyResponse.setHeader("Expires", "0");
        }
        service.addContentProtectionHeaders(proxyResponse);
    }

    /**
     * Answer 502 for a response that {@link #onServerResponseHeaders} aborted because its status is not passed on.
     * Jetty would send the status of the proxied server instead if the client sent "Expect: 100-continue".
     */
    @Override
    protected void onProxyResponseFailure(HttpServletRequest clientRequest, HttpServletResponse proxyResponse,
            Response serverResponse, Throwable failure) {
        if (serverResponse != null && !service.isRelayedStatus(serverResponse.getStatus())) {
            sendProxyResponseError(clientRequest, proxyResponse, HttpServletResponse.SC_BAD_GATEWAY);
        } else {
            super.onProxyResponseFailure(clientRequest, proxyResponse, serverResponse, failure);
        }
    }

    @Override
    protected String filterServerResponseHeader(HttpServletRequest clientRequest, Response serverResponse,
            String headerName, String headerValue) {
        return service.isRelayedResponseHeader(headerName) ? headerValue : null;
    }

    /**
     * Drop any body of a response whose status is not passed on that arrives before the response is aborted.
     */
    @Override
    protected void onResponseContent(HttpServletRequest request, HttpServletResponse response, Response proxyResponse,
            byte[] buffer, int offset, int length, Callback callback) {
        if (service.isRelayedStatus(proxyResponse.getStatus())) {
            super.onResponseContent(request, response, proxyResponse, buffer, offset, length, callback);
        } else {
            callback.succeeded();
        }
    }

    @Override
    protected String rewriteTarget(HttpServletRequest request) {
        return Objects.toString(service.uriFromRequest(request), null);
    }

    @Override
    protected void onProxyRewriteFailed(HttpServletRequest request, HttpServletResponse response) {
        service.sendError(request, response);
    }
}
