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
package org.openhab.core.audio;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.test.TestPortUtil;
import org.slf4j.LoggerFactory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link URLAudioStream}. All servers listen on 127.0.0.1.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class URLAudioStreamTest {

    private static final byte[] AUDIO = { 1, 2, 3, 4, 5, 6, 7, 8 };
    // Long enough for a server on this host to answer, short enough for tests that wait for a timeout.
    private static final int TIMEOUT_MILLIS = 2_000;
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(20);

    private @TempDir @NonNullByDefault({}) Path tempDir;

    private final Map<String, Route> routes = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<RawServer> rawServers = new ArrayList<>();
    private final @NonNullByDefault({}) ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(URLAudioStream.class);
    private final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private @NonNullByDefault({}) HttpServer server;
    private int port;
    private @NonNullByDefault({}) String baseUrl;

    @FunctionalInterface
    private interface Route {
        void handle(HttpExchange exchange) throws IOException;
    }

    @BeforeEach
    public void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                requests.add(path);
                Route route = routes.get(path);
                if (route == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    route.handle(exchange);
                }
            }
        });
        server.setExecutor(serverThreads);
        server.start();
        port = server.getAddress().getPort();
        baseUrl = "http://127.0.0.1:" + port;
        routes.put("/stream.mp3", audio());

        logAppender.start();
        logger.setLevel(Level.TRACE);
        logger.addAppender(logAppender);
    }

    @AfterEach
    public void tearDown() {
        logger.detachAppender(logAppender);
        logger.setLevel(null);
        rawServers.forEach(RawServer::close);
        server.stop(0);
        serverThreads.shutdownNow();
    }

    @Test
    public void httpStreamIsRead() throws Exception {
        for (String url : List.of(baseUrl + "/stream.mp3", "HTTP://127.0.0.1:" + port + "/stream.mp3")) {
            try (URLAudioStream stream = new URLAudioStream(url)) {
                assertEquals(url, stream.getURL());
                assertArrayEquals(AUDIO, stream.readAllBytes());
            }
        }
    }

    @Test
    public void playlistEntriesOnOtherHostsAreOpened() throws Exception {
        String entry = "http://localhost:" + port + "/stream.mp3";
        routes.put("/radio.m3u", text("#EXTM3U\n\n#EXTINF:-1,Radio\n" + entry + "\n"));
        routes.put("/radio.pls", text("[playlist]\nNumberOfEntries=1\nFile1=" + entry + "\nTitle1=Radio\n"));

        for (String playlist : List.of("/radio.m3u", "/radio.pls")) {
            try (URLAudioStream stream = new URLAudioStream(baseUrl + playlist)) {
                assertEquals(entry, stream.getURL(), playlist);
                assertArrayEquals(AUDIO, stream.readAllBytes(), playlist);
            }
        }
    }

    @Test
    public void filesAndOtherSchemesAreRefused() throws Exception {
        Path file = Files.writeString(tempDir.resolve("secret.mp3"), "secret");
        Path playlist = Files.writeString(tempDir.resolve("radio.m3u"), baseUrl + "/stream.mp3\n");

        // Java opens file://localhost/... as a local file, and connects http://:port/... to localhost.
        for (String url : List.of(file.toUri().toString(), tempDir.toUri().toString(), playlist.toUri().toString(),
                "FILE:" + file.toUri().getPath(), "file://localhost" + file.toUri().getPath(),
                "jar:" + file.toUri() + "!/entry", "ftp://127.0.0.1/stream.mp3", "jar:" + baseUrl + "/stream.mp3!/",
                file.toString(), "stream.mp3", "http:///stream.mp3", "http://:" + port + "/stream.mp3",
                "http://127.0.0.1:65536/stream.mp3")) {
            assertThrows(AudioException.class, () -> new URLAudioStream(url), url);
        }
        assertEquals(List.of(), requests);
    }

    @Test
    public void playlistEntriesWithOtherSchemesAreRefused() throws Exception {
        String fileEntry = Files.writeString(tempDir.resolve("secret.mp3"), "secret").toUri().toString();
        routes.put("/file.m3u", text("#EXTM3U\n" + fileEntry + "\n"));
        routes.put("/file.pls", text("[playlist]\nFile1=" + fileEntry + "\n"));
        routes.put("/jar.m3u", text("jar:" + baseUrl + "/stream.mp3!/\n"));

        for (String playlist : List.of("/file.m3u", "/file.pls", "/jar.m3u")) {
            assertThrows(AudioException.class, () -> new URLAudioStream(baseUrl + playlist), playlist);
        }
        assertFalse(requests.contains("/stream.mp3"));
    }

    @Test
    public void copyChecksItsPlaylistEntry() throws Exception {
        // The web audio sink opens a copy for each browser. The copy reads an entry that ends with .m3u as a playlist,
        // so the entries of that playlist are checked too.
        String fileEntry = Files.writeString(tempDir.resolve("secret.mp3"), "secret").toUri().toString();
        AtomicInteger liveRequests = new AtomicInteger();
        routes.put("/station.m3u", text(baseUrl + "/live.m3u\n"));
        routes.put("/live.m3u", exchange -> {
            if (liveRequests.incrementAndGet() == 1) {
                audio().handle(exchange);
            } else {
                text(fileEntry + "\n").handle(exchange);
            }
        });

        try (URLAudioStream stream = new URLAudioStream(baseUrl + "/station.m3u")) {
            assertArrayEquals(AUDIO, stream.readAllBytes());
            assertThrows(AudioException.class, stream::getClonedStream);
        }
    }

    @Test
    public void redirectToAFileIsNotFollowed() throws Exception {
        // Java only follows a redirect that keeps the protocol, so it never opens the file.
        Path file = Files.writeString(tempDir.resolve("secret.mp3"), "secret");

        for (int status : List.of(301, 302, 303, 307, 308)) {
            routes.put("/to-file.mp3", redirect(status, file.toUri()));
            try (URLAudioStream stream = new URLAudioStream(baseUrl + "/to-file.mp3")) {
                assertFalse(new String(stream.readAllBytes(), StandardCharsets.UTF_8).contains("secret"), "" + status);
            }
        }
    }

    @Test
    public void oversizedPlaylistIsRefused() {
        routes.put("/big.m3u", text("#" + "A".repeat(1024 * 1024) + "\n" + baseUrl + "/stream.mp3\n"));

        assertThrows(AudioException.class, () -> new URLAudioStream(baseUrl + "/big.m3u"));
        assertFalse(requests.contains("/stream.mp3"));
        assertTrue(loggedText().contains("larger than"), loggedText());
    }

    @Test
    public void slowPlaylistIsAbandoned() throws Exception {
        RawServer slowServer = rawServer((socket, connection) -> {
            readRequestHead(socket);
            OutputStream out = socket.getOutputStream();
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/x-mpegurl\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            while (true) {
                out.write('#');
                out.flush();
                Thread.sleep(TIMEOUT_MILLIS / 5);
            }
        });

        assertTimeoutPreemptively(TEST_TIMEOUT, () -> assertThrows(AudioException.class,
                () -> new URLAudioStream(slowServer.url("/radio.m3u"), TIMEOUT_MILLIS)));
        assertTrue(loggedText().contains("took too long"), loggedText());
    }

    @Test
    public void silentServerDoesNotBlock() throws Exception {
        // The connection is accepted into the backlog, but nobody answers the request.
        try (ServerSocket silentServer = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            String url = "http://127.0.0.1:" + silentServer.getLocalPort();
            for (String path : List.of("/live.mp3", "/radio.m3u", "/radio.pls")) {
                assertTimeoutPreemptively(TEST_TIMEOUT,
                        () -> assertThrows(AudioException.class, () -> new URLAudioStream(url + path, TIMEOUT_MILLIS)),
                        path);
            }
        }
    }

    @Test
    public void shoutCastStreamIsRead() throws Exception {
        byte[] icyHead = "ICY 200 OK\r\nicy-name: Radio\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        RawServer shoutCast = rawServer((socket, connection) -> {
            readRequestHead(socket);
            socket.getOutputStream().write(icyHead);
            socket.getOutputStream().write(AUDIO);
        });

        try (URLAudioStream stream = new URLAudioStream(shoutCast.url("/"))) {
            byte[] expected = new byte[icyHead.length + AUDIO.length];
            System.arraycopy(icyHead, 0, expected, 0, icyHead.length);
            System.arraycopy(AUDIO, 0, expected, icyHead.length, AUDIO.length);
            assertArrayEquals(expected, stream.readNBytes(expected.length));
        }
        assertEquals(2, shoutCast.connections.get());
    }

    @Test
    public void silentShoutCastStreamDoesNotBlock() throws Exception {
        RawServer shoutCast = rawServer((socket, connection) -> {
            readRequestHead(socket);
            if (connection == 1) {
                socket.getOutputStream().write("ICY 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            } else {
                socket.getInputStream().read();
            }
        });

        try (URLAudioStream stream = new URLAudioStream(shoutCast.url("/"))) {
            assertTimeoutPreemptively(TEST_TIMEOUT, () -> assertThrows(SocketTimeoutException.class, stream::read));
        }
    }

    @Test
    public void readReturnsWhatHasArrived() throws Exception {
        RawServer partialServer = rawServer((socket, connection) -> {
            readRequestHead(socket);
            OutputStream out = socket.getOutputStream();
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.write(AUDIO);
            out.flush();
            socket.getInputStream().read();
        });

        try (URLAudioStream stream = new URLAudioStream(partialServer.url("/live.mp3"), 60_000)) {
            byte[] buffer = new byte[1024];
            int read = assertTimeoutPreemptively(TEST_TIMEOUT, () -> stream.read(buffer));
            assertTrue(read > 0 && read <= AUDIO.length);
            assertEquals(AUDIO[0], buffer[0]);
        }
    }

    @Test
    public void closeEndsTheConnection() throws Exception {
        CountDownLatch clientGone = new CountDownLatch(1);
        RawServer endlessServer = rawServer((socket, connection) -> {
            readRequestHead(socket);
            OutputStream out = socket.getOutputStream();
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            try {
                while (true) {
                    out.write(new byte[1024]);
                    out.flush();
                    Thread.sleep(10);
                }
            } catch (IOException e) {
                clientGone.countDown();
            }
        });

        URLAudioStream stream = new URLAudioStream(endlessServer.url("/live.mp3"));
        stream.readNBytes(1024);
        stream.close();
        assertTrue(clientGone.await(10, TimeUnit.SECONDS));
    }

    @Test
    public void credentialsAreNotLogged() throws Exception {
        routes.put("/unavailable.mp3", status(503));
        routes.put("/file.m3u", text("file:///etc/hosts?token=secret4\n"));
        routes.put("/redirect.mp3",
                redirect(302, "http://user:secret5@127.0.0.1:" + port + "/unavailable.mp3?key=secret5"));
        routes.put("/secret8/unavailable.mp3", status(503));
        String withCredentials = "http://user:secret1@127.0.0.1:" + port;
        int closedPort = TestPortUtil.findFreePort();

        for (String url : List.of(withCredentials + "/unavailable.mp3?api_key=secret2",
                withCredentials + "/a b.mp3?api_key=secret3", baseUrl + "/file.m3u", baseUrl + "/redirect.mp3",
                baseUrl + "/secret8/unavailable.mp3",
                "http://user:secret6@127.0.0.1:" + closedPort + "/live.mp3?api_key=secret6")) {
            AudioException e = assertThrows(AudioException.class, () -> new URLAudioStream(url), url);
            assertFalse(String.valueOf(e.getMessage()).contains("secret"));
        }

        String loggedText = loggedText();
        assertFalse(loggedText.contains("secret"), loggedText);
        assertTrue(loggedText.contains("http://127.0.0.1:" + port + "/..."), loggedText);
        assertTrue(loggedText.contains("HTTP status 503"), loggedText);

        String url = withCredentials + "/stream.mp3?api_key=secret7";
        try (URLAudioStream stream = new URLAudioStream(url)) {
            assertEquals(url, stream.getURL());
            assertEquals("http://127.0.0.1:" + port + "/...", stream.toString());
        }
    }

    private String loggedText() {
        StringBuilder text = new StringBuilder();
        for (ILoggingEvent event : logAppender.list) {
            text.append(event.getFormattedMessage()).append('\n');
            for (IThrowableProxy throwable = event.getThrowableProxy(); throwable != null; throwable = throwable
                    .getCause()) {
                text.append(throwable.getClassName()).append(": ").append(throwable.getMessage()).append('\n');
            }
        }
        return text.toString();
    }

    private static Route audio() {
        return exchange -> send(exchange, "audio/mpeg", AUDIO);
    }

    private static Route text(String text) {
        return exchange -> send(exchange, "text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private static Route redirect(int status, Object location) {
        return exchange -> {
            exchange.getResponseHeaders().set("Location", location.toString());
            exchange.sendResponseHeaders(status, -1);
        };
    }

    private static Route status(int status) {
        return exchange -> exchange.sendResponseHeaders(status, -1);
    }

    private static void readRequestHead(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        int matched = 0;
        while (matched < 4) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("Request ended early");
            }
            matched = b == "\r\n\r\n".charAt(matched) ? matched + 1 : (b == '\r' ? 1 : 0);
        }
    }

    private RawServer rawServer(SocketHandler handler) throws IOException {
        RawServer rawServer = new RawServer(handler);
        rawServers.add(rawServer);
        return rawServer;
    }

    @FunctionalInterface
    private interface SocketHandler {
        void handle(Socket socket, int connection) throws IOException, InterruptedException;
    }

    /**
     * A server that hands every connection to a handler, for answers that the HTTP test server cannot give.
     */
    private static class RawServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();
        final AtomicInteger connections = new AtomicInteger();

        RawServer(SocketHandler handler) throws IOException {
            serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            Thread acceptor = new Thread(() -> {
                while (!serverSocket.isClosed()) {
                    try {
                        Socket socket = serverSocket.accept();
                        sockets.add(socket);
                        int connection = connections.incrementAndGet();
                        Thread worker = new Thread(() -> {
                            try (socket) {
                                handler.handle(socket, connection);
                            } catch (IOException | InterruptedException e) {
                                // The client went away or the test ended.
                            }
                        });
                        worker.setDaemon(true);
                        worker.start();
                    } catch (IOException e) {
                        return;
                    }
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + serverSocket.getLocalPort() + path;
        }

        @Override
        public void close() {
            try {
                serverSocket.close();
            } catch (IOException e) {
                // Nothing left to do.
            }
            for (Socket socket : sockets) {
                try {
                    socket.close();
                } catch (IOException e) {
                    // Nothing left to do.
                }
            }
        }
    }
}
