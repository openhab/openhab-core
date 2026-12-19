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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow.Subscription;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Hardened HTTP client for fetching static UPnP device descriptors and SCPD documents.
 *
 * <p>
 * Enforces:
 * <ul>
 * <li>same-host restriction (SSRF protection, rejecting foreign hosts, userinfo, non-HTTP(S) schemes, and opaque
 * URIs),</li>
 * <li>no HTTP redirects ({@link HttpClient.Redirect#NEVER}),</li>
 * <li>bounded connect timeout, total request deadline, and bounded response payload size,</li>
 * <li>charset-aware decoding with BOM and trailing NUL stripping.</li>
 * </ul>
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
public final class StaticUpnpHttpClient implements AutoCloseable {

    private static final int MAX_LOG_LENGTH = 128;
    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    private final HttpClient httpClient;
    private final int readTimeoutMillis;
    private final int maxBytes;

    public StaticUpnpHttpClient(StaticUpnpConfig config, @Nullable Executor executor) {
        this(config.connectTimeout, config.readTimeout, config.maxDescriptorSize, executor);
    }

    public StaticUpnpHttpClient(int connectTimeoutMillis, int readTimeoutMillis, int maxBytes,
            @Nullable Executor executor) {
        HttpClient.Builder builder = HttpClient.newBuilder() //
                .followRedirects(HttpClient.Redirect.NEVER) //
                .connectTimeout(Duration.ofMillis(connectTimeoutMillis));
        if (executor != null) {
            builder.executor(executor);
        }
        this.httpClient = builder.build();
        this.readTimeoutMillis = readTimeoutMillis;
        this.maxBytes = maxBytes;
    }

    /**
     * Fetches an XML document from {@code uri}, verifying it stays on {@code expectedHost}.
     *
     * @throws IOException on network, timeout, redirect, size, status, or host-policy violation
     */
    public String fetchXml(URI uri, String expectedHost) throws IOException {
        if (!isAllowedTargetUri(uri, expectedHost) || uri.getHost() == null) {
            throw new IOException("Refusing request outside configured host '" + sanitizeForLog(expectedHost) + "': "
                    + sanitizeForLog(uri.toString()));
        }

        HttpRequest request = HttpRequest.newBuilder(uri) //
                .GET() //
                .timeout(Duration.ofMillis(readTimeoutMillis)) //
                .header("Accept", "text/xml, application/xml") //
                .build();

        HttpResponse.BodyHandler<byte[]> bodyHandler = responseInfo -> responseInfo.statusCode() == 200
                ? new BoundedByteArraySubscriber(maxBytes)
                : BodySubscribers.replacing(new byte[0]);

        CompletableFuture<HttpResponse<byte[]>> future = httpClient.sendAsync(request, bodyHandler);
        final HttpResponse<byte[]> response;
        try {
            response = future.get(readTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IOException("HTTP request exceeded total timeout of " + readTimeoutMillis + " ms for "
                    + sanitizeForLog(uri.toString()), e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("HTTP request failed for " + sanitizeForLog(uri.toString()), cause);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("HTTP request interrupted for " + sanitizeForLog(uri.toString()), e);
        }

        int status = response.statusCode();
        if (status != 200) {
            String suffix = (status >= 300 && status < 400) ? " (redirects are refused)" : "";
            throw new IOException("HTTP " + status + suffix + " from " + sanitizeForLog(uri.toString()));
        }
        Charset charset = parseCharset(response.headers().firstValue("Content-Type"));
        return cleanXml(new String(response.body(), charset));
    }

    @NonNullByDefault({})
    private static final class BoundedByteArraySubscriber implements BodySubscriber<byte[]> {
        private final int maxBytes;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private @Nullable Subscription subscription;
        private int total;

        BoundedByteArraySubscriber(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(@Nullable Subscription subscription) {
            this.subscription = subscription;
            if (subscription != null) {
                subscription.request(Long.MAX_VALUE);
            }
        }

        @Override
        public void onNext(@Nullable List<ByteBuffer> items) {
            if (result.isDone() || items == null) {
                return;
            }
            for (ByteBuffer buf : items) {
                int remaining = buf.remaining();
                if (remaining > maxBytes - total) {
                    Subscription sub = this.subscription;
                    if (sub != null) {
                        sub.cancel();
                    }
                    result.completeExceptionally(
                            new IOException("Response body exceeds maximum size of " + maxBytes + " bytes"));
                    return;
                }
                byte[] chunk = new byte[remaining];
                buf.get(chunk);
                out.write(chunk, 0, remaining);
                total += remaining;
            }
        }

        @Override
        public void onError(@Nullable Throwable throwable) {
            result.completeExceptionally(throwable != null ? throwable : new IOException("HTTP response error"));
        }

        @Override
        public void onComplete() {
            result.complete(out.toByteArray());
        }
    }

    static boolean isAllowedScheme(@Nullable String scheme) {
        return scheme != null && ALLOWED_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT));
    }

    /**
     * Checks whether {@code candidate} is safe to follow for a device configured on {@code allowedHost}: either absent,
     * a path-relative reference with no scheme/authority, or an HTTP(S) URI without userinfo or fragment whose host
     * matches {@code allowedHost}.
     */
    static boolean isAllowedTargetUri(@Nullable URI candidate, @Nullable String allowedHost) {
        if (candidate == null) {
            return true;
        }
        if (candidate.getRawUserInfo() != null || candidate.getRawFragment() != null) {
            return false;
        }
        String scheme = candidate.getScheme();
        String host = candidate.getHost();
        if (host == null) {
            // Only allow plain relative paths without scheme (rejects opaque URIs) or authority (rejects '//host/...')
            return scheme == null && candidate.getRawAuthority() == null && !candidate.toString().startsWith("//");
        }
        if (!isAllowedScheme(scheme)) {
            return false;
        }
        return allowedHost != null && host.equalsIgnoreCase(allowedHost);
    }

    static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (isControlChar(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isControlChar(char c) {
        return c < 0x20 || c == 0x7F;
    }

    /**
     * Strips control characters and caps length to prevent log injection (CWE-117).
     */
    public static String sanitizeForLog(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_LOG_LENGTH));
        for (int i = 0; i < raw.length() && sb.length() < MAX_LOG_LENGTH; i++) {
            char c = raw.charAt(i);
            sb.append(isControlChar(c) ? ' ' : c);
        }
        if (raw.length() > MAX_LOG_LENGTH) {
            sb.append("...");
        }
        return sb.toString();
    }

    static Charset parseCharset(Optional<String> contentType) {
        if (contentType.isEmpty()) {
            return StandardCharsets.UTF_8;
        }
        String value = contentType.get();
        for (String part : value.split(";")) {
            String trimmed = part.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                String name = trimmed.substring("charset=".length()).trim();
                if (name.startsWith("\"") && name.endsWith("\"") && name.length() >= 2) {
                    name = name.substring(1, name.length() - 1);
                }
                try {
                    return Charset.forName(name);
                } catch (IllegalArgumentException e) {
                    return StandardCharsets.UTF_8;
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    static String cleanXml(String xml) {
        String result = xml;
        if (!result.isEmpty() && result.charAt(0) == '\uFEFF') {
            result = result.substring(1);
        }
        int end = result.length();
        while (end > 0 && result.charAt(end - 1) == '\0') {
            end--;
        }
        return end == result.length() ? result : result.substring(0, end);
    }

    @Override
    public void close() {
        httpClient.shutdownNow();
    }
}
