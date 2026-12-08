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
package org.openhab.core.model.lsp.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.mock;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.OpenHAB;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * Tests the connection handling of {@link ModelServer} with real sockets.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class ModelServerConnectionTest {

    private static final Duration LONG_TIMEOUT = Duration.ofMinutes(1);
    // For the tests that wait for this time to pass. A client that takes the steps of the handshake right away must
    // not miss it on a busy build server either.
    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(3);
    private static final ClientLimits LONG_LIMITS = new ClientLimits(LONG_TIMEOUT, LONG_TIMEOUT, 32, 1000,
            8 * 1024 * 1024, 500, 16 * 1024 * 1024);
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int OPEN_CHECK_TIMEOUT_MS = 300;
    private static final String CLIENT_ROOT = "file:///home/user/openhab-conf";
    private static final String INITIALIZED = "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}";
    private static final String READER_THREAD_NAME = "OH-lsp-client-";
    private static final String REQUEST_QUEUE_THREAD_NAME = "RequestManager-Queue-";

    private @TempDir @NonNullByDefault({}) Path configFolder;

    private final List<Socket> sockets = new ArrayList<>();
    private @Nullable ModelServer server;
    private @Nullable String previousConfigFolder;

    @BeforeEach
    public void setUp() {
        previousConfigFolder = System.setProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT, configFolder.toString());
    }

    @AfterEach
    public void tearDown() throws IOException {
        for (Socket socket : sockets) {
            socket.close();
        }
        ModelServer server = this.server;
        if (server != null) {
            server.deactivate();
        }
        String previousConfigFolder = this.previousConfigFolder;
        if (previousConfigFolder == null) {
            System.clearProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT);
        } else {
            System.setProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT, previousConfigFolder);
        }
    }

    @Test
    public void doesNotListenByDefault() {
        ModelServer server = createServer(LONG_LIMITS);
        server.activate(Map.of("port", 0));

        assertNull(server.getLocalAddress());
    }

    @Test
    public void listensOnAllInterfacesByDefault() {
        ModelServer server = createServer(LONG_LIMITS);
        server.activate(Map.of("port", 0, "enabled", true));

        InetSocketAddress address = Objects.requireNonNull(server.getLocalAddress());
        assertTrue(address.getAddress().isAnyLocalAddress());
    }

    @Test
    public void listensOnTheConfiguredAddress() throws UnknownHostException {
        ModelServer server = startServer(Map.of("port", 0, "address", "127.0.0.1"), LONG_LIMITS);

        InetSocketAddress address = Objects.requireNonNull(server.getLocalAddress());
        assertEquals(localhost(), address.getAddress());
    }

    @Test
    public void doesNotListenWhenDisabled() {
        for (Object enabled : List.of(false, "false")) {
            ModelServer server = createServer(LONG_LIMITS);
            server.activate(Map.of("port", 0, "enabled", enabled));

            assertNull(server.getLocalAddress());
            server.deactivate();
        }
    }

    @Test
    public void listensWhenEnabledInTheConfigFile() {
        ModelServer server = startServer(Map.of("port", 0, "enabled", "true"), LONG_LIMITS);

        assertNotNull(server.getLocalAddress());
    }

    @Test
    public void limitsClientsToThePoolSizeMinusOne() {
        assertEquals(0, ModelServer.maxClients(1));
        assertEquals(4, ModelServer.maxClients(5));
    }

    @Test
    public void listensAgainOnTheSamePortAfterARestart() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        int port = Objects.requireNonNull(server.getLocalAddress()).getPort();
        for (int i = 0; i < 50; i++) {
            // A client round trip leaves the server waiting for the next client, which is when stopping it did not
            // free the port right away.
            Socket socket = connect(server);
            socket.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            assertClosedByServer(socket);
            server.deactivate();
            server = startServer(Map.of("port", port), LONG_LIMITS);
        }
    }

    @Test
    public void closesClientsThatDoNotSendAnLspHeader() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);

        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"capabilities\":{}}}";
        socket.getOutputStream().write(("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain\r\n"
                + "Content-Length: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));

        assertClosedByServer(socket);
    }

    @Test
    public void closesClientsThatDoNotInitializeInTime() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), new ClientLimits(Duration.ofMillis(200), LONG_TIMEOUT, 32,
                1000, 8 * 1024 * 1024, 500, 16 * 1024 * 1024));
        Socket silentClient = connect(server);
        Socket slowClient = connect(server);

        slowClient.getOutputStream().write("Content-Length: 100\r\n\r\n{".getBytes(StandardCharsets.US_ASCII));

        assertClosedByServer(silentClient);
        assertClosedByServer(slowClient);
    }

    @Test
    public void closesClientsThatDoNotSendInitializedInTime() throws IOException, InterruptedException {
        ModelServer server = startServer(Map.of("port", 0),
                new ClientLimits(HANDSHAKE_TIMEOUT, LONG_TIMEOUT, 32, 1000, 8 * 1024 * 1024, 500, 16 * 1024 * 1024));
        List<Socket> incompleteClients = new ArrayList<>();
        for (int i = 0; i < server.maxClients(); i++) {
            Socket socket = connect(server);
            send(socket, initialize(1, CLIENT_ROOT));
            assertTrue(readResponse(socket, 1).has("result"));
            incompleteClients.add(socket);
        }

        for (Socket socket : incompleteClients) {
            assertClosedByServer(socket);
        }
        Socket socket = Objects.requireNonNull(connectWhenAccepted(server));
        completeHandshake(socket);
        send(socket, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
        assertTrue(readResponse(socket, 2).has("result"));
    }

    @Test
    public void keepsClientsThatInitializeInTime() throws IOException, InterruptedException {
        Files.createDirectories(configFolder.resolve("rules"));
        Files.writeString(configFolder.resolve("rules/test.rules"),
                "rule \"Test\"\nwhen\n    System started\nthen\n    logInfo(\"test\", \"started\")\nend\n");
        // The server calls getItemRegistryInstance while it sets up the first connection, and getActionServiceInstances
        // during the first build. Slowing down the first call of each makes both take longer than the client has for
        // a step of the handshake.
        Set<String> slowMethods = ConcurrentHashMap.newKeySet();
        slowMethods.addAll(List.of("getItemRegistryInstance", "getActionServiceInstances"));
        ScriptServiceUtil slowScriptServiceUtil = mock(ScriptServiceUtil.class, invocation -> {
            if (slowMethods.remove(invocation.getMethod().getName())) {
                Thread.sleep(HANDSHAKE_TIMEOUT.multipliedBy(3).dividedBy(2).toMillis());
            }
            return RETURNS_MOCKS.answer(invocation);
        });
        ModelServer server = new ModelServer(slowScriptServiceUtil, mock(ScriptEngine.class),
                new ClientLimits(HANDSHAKE_TIMEOUT, LONG_TIMEOUT, 32, 1000, 8 * 1024 * 1024, 500, 16 * 1024 * 1024));
        this.server = server;
        server.activate(Map.of("port", 0, "enabled", true, "address", "127.0.0.1"));
        Socket socket = connect(server);
        completeHandshake(socket);

        // The deadline has to pass to show that the handshake cancelled it.
        Thread.sleep(HANDSHAKE_TIMEOUT.plusMillis(500).toMillis());

        send(socket, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
        assertTrue(readResponse(socket, 2).has("result"));
    }

    @Test
    public void closesClientsThatSendOtherMessagesDuringTheHandshake() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);

        Socket beforeInitialize = connect(server);
        send(beforeInitialize, didOpen("a.items", "Switch A"));
        assertClosedByServer(beforeInitialize);

        Socket beforeInitialized = connect(server);
        send(beforeInitialized, initialize(1, CLIENT_ROOT));
        assertTrue(readResponse(beforeInitialized, 1).has("result"));
        send(beforeInitialized, didOpen("a.items", "Switch A"));
        assertClosedByServer(beforeInitialized);

        Socket initializeTwice = connect(server);
        send(initializeTwice, initialize(1, CLIENT_ROOT));
        send(initializeTwice, initialize(2, CLIENT_ROOT));
        assertClosedByServer(initializeTwice);

        Socket shutdownBeforeInitialized = connect(server);
        send(shutdownBeforeInitialized, initialize(1, CLIENT_ROOT));
        assertTrue(readResponse(shutdownBeforeInitialized, 1).has("result"));
        send(shutdownBeforeInitialized, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
        assertTrue(readResponse(shutdownBeforeInitialized, 2).has("result"));
    }

    @Test
    public void closesClientsAboveTheLimit() throws IOException, InterruptedException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        List<Socket> connectedClients = new ArrayList<>();
        for (int i = 0; i < server.maxClients(); i++) {
            connectedClients.add(connect(server));
        }

        assertClosedByServer(connect(server));
        for (Socket client : connectedClients) {
            assertOpen(client);
        }

        connectedClients.getFirst().close();
        assertNotNull(connectWhenAccepted(server));
    }

    @Test
    public void deactivateClosesConnectedClients() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);
        assertOpen(socket);

        server.deactivate();

        assertClosedByServer(socket);
    }

    @Test
    public void acceptsOnlySmallMessagesBeforeInitialize() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);

        Socket smallMessageClient = connect(server);
        send(smallMessageClient, initializeOfSize(ModelServer.MAX_MESSAGE_SIZE_BEFORE_INITIALIZE));
        assertTrue(readResponse(smallMessageClient, 1).has("result"));

        Socket largeMessageClient = connect(server);
        sendIgnoringErrors(largeMessageClient, initializeOfSize(ModelServer.MAX_MESSAGE_SIZE_BEFORE_INITIALIZE + 1));
        assertClosedByServer(largeMessageClient);

        Socket largeHeaderClient = connect(server);
        largeHeaderClient.getOutputStream()
                .write(header(ModelServer.MAX_MESSAGE_SIZE_BEFORE_INITIALIZE).getBytes(StandardCharsets.US_ASCII));
        assertClosedByServer(largeHeaderClient);
    }

    @Test
    public void closesClientsWithTooManyOpenDocuments() throws IOException {
        ModelServer server = startServer(Map.of("port", 0),
                new ClientLimits(LONG_TIMEOUT, LONG_TIMEOUT, 32, 1000, 8 * 1024 * 1024, 2, 1000));
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, didOpen("a.items", "Switch A"));
        send(socket, didOpen("b.items", "Switch B"));
        send(socket, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
        assertTrue(readResponse(socket, 2).has("result"));

        send(socket, didOpen("c.items", "Switch C"));
        assertClosedByServer(socket);
    }

    @Test
    public void closesClientsWithTooMuchOpenText() throws IOException {
        ModelServer server = startServer(Map.of("port", 0),
                new ClientLimits(LONG_TIMEOUT, LONG_TIMEOUT, 32, 1000, 8 * 1024 * 1024, 500, 1000));
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, didOpen("a.items", "Switch A //" + "x".repeat(600)));
        send(socket,
                "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
                        + CLIENT_ROOT + "/items/a.items\",\"version\":2},\"contentChanges\":[{\"range\":{\"start\":"
                        + "{\"line\":0,\"character\":0},\"end\":{\"line\":0,\"character\":0}},\"text\":\""
                        + "x".repeat(500) + "\"}]}}");
        assertClosedByServer(socket);
    }

    @Test
    public void closesClientsWithTooManyChangesAtOnce() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);
        completeHandshake(socket);

        int length = 1024 * 1024;
        send(socket, didOpen("a.items", "x".repeat(length)));
        send(socket, didChange("a.items", 2, (int) (LimitedWorkspaceManager.MAX_COPIED_TEXT / length) + 1));
        assertClosedByServer(socket);
    }

    @Test
    public void acceptsManyChangesToASmallDocument() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, didOpen("a.items", "Switch A"));
        send(socket, didChange("a.items", 2, 2000));
        send(socket, documentSymbol(2, "a.items"));
        assertTrue(readResponse(socket, 2).has("result"));
    }

    @Test
    public void refusesDocumentsOutsideTheConfigFolderAsCancelled(@TempDir Path outsideFolder) throws IOException {
        Path outsideFile = outsideFolder.resolve("secret.items");
        Files.writeString(outsideFile, "Switch Secret \"Secret\"\n");
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);
        completeHandshake(socket);

        String outsideUri = outsideFile.toUri().toString();
        send(socket, documentSymbolOf(2, outsideUri));
        assertCancelled(readResponse(socket, 2));
        send(socket, didOpenOf(outsideUri, "Switch Secret"));
        send(socket, documentSymbolOf(3, outsideUri));
        assertCancelled(readResponse(socket, 3));
        assertOpen(socket);
    }

    @Test
    public void countsDocumentsOpenedWithARequest() throws IOException {
        ModelServer server = startServer(Map.of("port", 0),
                new ClientLimits(LONG_TIMEOUT, LONG_TIMEOUT, 32, 1000, 8 * 1024 * 1024, 1, 1000));
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, didOpen("a.items", "Switch A"));
        send(socket, didOpen("b.items", "Switch B").replace("{\"jsonrpc\":\"2.0\",", "{\"jsonrpc\":\"2.0\",\"id\":2,"));
        assertClosedByServer(socket);
    }

    @Test
    public void countsADocumentOnceWhateverItsUriLooksLike() throws IOException {
        ModelServer server = startServer(Map.of("port", 0),
                new ClientLimits(LONG_TIMEOUT, LONG_TIMEOUT, 32, 1000, 8 * 1024 * 1024, 1, 1000));
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, didOpen("a.items", "Switch A"));
        send(socket, didOpen("%61.items", "Switch A"));
        send(socket, didOpen("./a.items", "Switch A"));
        send(socket, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
        assertTrue(readResponse(socket, 2).has("result"));

        send(socket, didOpen("b.items", "Switch B"));
        assertClosedByServer(socket);
    }

    @Test
    public void closesClientsWithTooManyRequestsInProgress() throws IOException {
        ModelServer server = startServer(Map.of("port", 0),
                new ClientLimits(LONG_TIMEOUT, LONG_TIMEOUT, 2, 1000, 8 * 1024 * 1024, 500, 16 * 1024 * 1024));
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, didOpen("many.items", manyItems()));
        for (int id = 2; id < 22; id++) {
            send(socket, documentSymbol(id, "many.items"));
        }
        assertClosedByServer(socket);
    }

    @Test
    public void closesClientsWithTooManyWorkspaceFolders() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);

        StringBuilder folders = new StringBuilder();
        for (int i = 0; i <= LimitedWorkspaceManager.MAX_WORKSPACE_FOLDERS; i++) {
            folders.append(i == 0 ? "" : ",").append("{\"uri\":\"").append(CLIENT_ROOT).append("/folder").append(i)
                    .append("\",\"name\":\"folder").append(i).append("\"}");
        }
        send(socket,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"processId\":null,"
                        + "\"rootUri\":\"" + CLIENT_ROOT + "\",\"workspaceFolders\":[" + folders
                        + "],\"capabilities\":{\"workspace\":{\"workspaceFolders\":true}}}}");
        assertClosedByServer(socket);
    }

    @Test
    public void closesClientsThatDoNotReadResponses() throws IOException, InterruptedException {
        ModelServer server = startServer(Map.of("port", 0), new ClientLimits(LONG_TIMEOUT, Duration.ofMillis(300), 32,
                1000, 8 * 1024 * 1024, 500, 16 * 1024 * 1024));
        Socket socket = new Socket();
        socket.setReceiveBufferSize(4096);
        socket.connect(new InetSocketAddress(localhost(), Objects.requireNonNull(server.getLocalAddress()).getPort()));
        sockets.add(socket);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        completeHandshake(socket);

        send(socket, didOpen("many.items", manyItems()));
        for (int id = 2; id < 6; id++) {
            send(socket, documentSymbol(id, "many.items"));
        }

        // The responses fill the socket buffers, and the server closes the connection once its write is stuck.
        for (int attempt = 0; attempt < 200; attempt++) {
            try {
                send(socket, "{\"jsonrpc\":\"2.0\",\"method\":\"$/test\"}");
            } catch (IOException e) {
                return;
            }
            Thread.sleep(100);
        }
        fail("The server did not close the connection of a client that does not read");
    }

    @Test
    public void endsTheConnectionOfAClientThatStopsReadingAndCloses() throws IOException, InterruptedException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = new Socket();
        socket.setReceiveBufferSize(4096);
        socket.connect(new InetSocketAddress(localhost(), Objects.requireNonNull(server.getLocalAddress()).getPort()));
        sockets.add(socket);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        completeHandshake(socket);

        // The server blocks in the middle of the large response, and the build of the second document waits for it to
        // publish its diagnostics, so the requests sent after it are still queued when the client closes.
        send(socket, didOpen("many.items", manyItems()));
        send(socket, documentSymbol(2, "many.items"));
        skipMessagesUntilOneLargerThan(socket.getInputStream(), 1024 * 1024);
        send(socket, didOpen("errors.items", manyItems().replace("\n", " %\n")));
        for (int id = 3; id < 7; id++) {
            send(socket, documentSymbol(id, "errors.items"));
        }
        socket.shutdownOutput();

        for (int attempt = 0; attempt < 200
                && (hasThreadNamed(READER_THREAD_NAME) || hasThreadNamed(REQUEST_QUEUE_THREAD_NAME)); attempt++) {
            Thread.sleep(50);
        }
        assertFalse(hasThreadNamed(READER_THREAD_NAME));
        assertFalse(hasThreadNamed(REQUEST_QUEUE_THREAD_NAME));
    }

    @Test
    public void acceptsLargerMessagesAfterInitialize() throws IOException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);
        Socket socket = connect(server);
        completeHandshake(socket);

        send(socket, notification(ModelServer.MAX_MESSAGE_SIZE_BEFORE_INITIALIZE * 2));
        send(socket, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
        assertTrue(readResponse(socket, 2).has("result"));

        sendIgnoringErrors(socket, notification(ModelServer.MAX_MESSAGE_SIZE + 1));
        assertClosedByServer(socket);
    }

    @Test
    public void clientsDoNotShareTheirWorkspaceOrThreads() throws IOException, InterruptedException {
        ModelServer server = startServer(Map.of("port", 0), LONG_LIMITS);

        // A root without a path used to change the path mapping of every other client.
        Socket otherClient = connect(server);
        send(otherClient, initialize(1, "file://"));
        assertCancelled(readResponse(otherClient, 1));

        Socket client = connect(server);
        completeHandshake(client);

        assertTrue(hasThreadNamed(READER_THREAD_NAME));
        assertTrue(hasThreadNamed(REQUEST_QUEUE_THREAD_NAME));
        otherClient.close();
        client.close();
        for (int attempt = 0; attempt < 200
                && (hasThreadNamed(READER_THREAD_NAME) || hasThreadNamed(REQUEST_QUEUE_THREAD_NAME)); attempt++) {
            Thread.sleep(50);
        }
        assertFalse(hasThreadNamed(READER_THREAD_NAME));
        assertFalse(hasThreadNamed(REQUEST_QUEUE_THREAD_NAME));
    }

    private ModelServer createServer(ClientLimits limits) {
        ModelServer server = new ModelServer(mock(ScriptServiceUtil.class, RETURNS_MOCKS), mock(ScriptEngine.class),
                limits);
        this.server = server;
        return server;
    }

    /**
     * Starts a server that is turned on and listens on 127.0.0.1, unless the configuration says otherwise.
     */
    private ModelServer startServer(Map<String, Object> config, ClientLimits limits) {
        Map<String, Object> fullConfig = new HashMap<>(Map.of("enabled", true, "address", "127.0.0.1"));
        fullConfig.putAll(config);
        ModelServer server = createServer(limits);
        server.activate(fullConfig);
        assertNotNull(server.getLocalAddress());
        return server;
    }

    private Socket connect(ModelServer server) throws IOException {
        InetSocketAddress address = Objects.requireNonNull(server.getLocalAddress());
        Socket socket = new Socket(localhost(), address.getPort());
        socket.setSoTimeout(READ_TIMEOUT_MS);
        sockets.add(socket);
        return socket;
    }

    /**
     * Connects clients until one is accepted, since the server notices a closed client only after a moment.
     *
     * @return the accepted client, or {@code null} if none was accepted
     */
    private @Nullable Socket connectWhenAccepted(ModelServer server) throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 50; attempt++) {
            Socket client = connect(server);
            client.setSoTimeout(OPEN_CHECK_TIMEOUT_MS);
            try {
                client.getInputStream().read();
            } catch (SocketTimeoutException e) {
                client.setSoTimeout(READ_TIMEOUT_MS);
                return client;
            } catch (IOException e) {
                // A reset connection was not accepted either.
            }
            Thread.sleep(100);
        }
        return null;
    }

    /**
     * Sends initialize, waits for its result and sends initialized.
     */
    private static void completeHandshake(Socket socket) throws IOException {
        send(socket, initialize(1, CLIENT_ROOT));
        assertTrue(readResponse(socket, 1).has("result"));
        send(socket, INITIALIZED);
    }

    private static String manyItems() {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            items.append("Switch Item").append(i).append('\n');
        }
        return items.toString();
    }

    private static String documentSymbol(int id, String fileName) {
        return documentSymbolOf(id, CLIENT_ROOT + "/items/" + fileName);
    }

    private static String documentSymbolOf(int id, String uri) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"textDocument/documentSymbol\","
                + "\"params\":{\"textDocument\":{\"uri\":\"" + uri + "\"}}}";
    }

    private static String didOpen(String fileName, String text) {
        return didOpenOf(CLIENT_ROOT + "/items/" + fileName, text);
    }

    private static String didOpenOf(String uri, String text) {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\"" + uri
                + "\",\"languageId\":\"openhab\",\"version\":1,\"text\":" + new JsonPrimitive(text) + "}}}";
    }

    /**
     * Creates a didChange that inserts one character at the start of the document for each of the given changes.
     */
    private static String didChange(String fileName, int version, int changes) {
        String change = "{\"range\":{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":0,\"character\":0}},"
                + "\"text\":\"x\"}";
        return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
                + CLIENT_ROOT + "/items/" + fileName + "\",\"version\":" + version + "},\"contentChanges\":["
                + String.join(",", Collections.nCopies(changes, change)) + "]}}";
    }

    private static String initialize(int id, String rootUri) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"initialize\",\"params\":{\"processId\":null,"
                + "\"rootUri\":\"" + rootUri + "\",\"capabilities\":{}}}";
    }

    /**
     * Creates an initialize request with the id 1, whose message including the header has the given size.
     */
    private static String initializeOfSize(int messageSize) {
        return padded(messageSize,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                        + "\"processId\":null,\"rootUri\":\"" + CLIENT_ROOT + "\",\"capabilities\":{},"
                        + "\"initializationOptions\":\"",
                "\"}}");
    }

    /**
     * Creates a notification the server ignores, whose message including the header has the given size.
     */
    private static String notification(int messageSize) {
        return padded(messageSize, "{\"jsonrpc\":\"2.0\",\"method\":\"$/test\",\"params\":\"", "\"}");
    }

    private static String padded(int messageSize, String start, String end) {
        int contentLength = messageSize - header(messageSize).length();
        return start + "x".repeat(contentLength - start.length() - end.length()) + end;
    }

    private static String header(int contentLength) {
        return "Content-Length: " + contentLength + "\r\n\r\n";
    }

    private static void send(Socket socket, String json) throws IOException {
        byte[] content = json.getBytes(StandardCharsets.UTF_8);
        OutputStream out = socket.getOutputStream();
        out.write(header(content.length).getBytes(StandardCharsets.US_ASCII));
        out.write(content);
        out.flush();
    }

    private static void sendIgnoringErrors(Socket socket, String json) {
        try {
            send(socket, json);
        } catch (IOException e) {
            // The server may close the connection before it has read everything.
        }
    }

    private static JsonObject readResponse(Socket socket, int id) throws IOException {
        while (true) {
            JsonObject message = JsonParser.parseString(readMessage(socket.getInputStream())).getAsJsonObject();
            if (!message.has("method") && message.has("id") && message.get("id").getAsInt() == id) {
                return message;
            }
        }
    }

    private static String readMessage(InputStream in) throws IOException {
        return new String(in.readNBytes(readContentLength(in)), StandardCharsets.UTF_8);
    }

    /**
     * Reads messages until the header of one larger than the given size, and leaves its content unread.
     */
    private static void skipMessagesUntilOneLargerThan(InputStream in, int size) throws IOException {
        for (int contentLength = readContentLength(in); contentLength <= size; contentLength = readContentLength(in)) {
            in.readNBytes(contentLength);
        }
    }

    private static int readContentLength(InputStream in) throws IOException {
        int contentLength = -1;
        for (String line = readLine(in); !line.isEmpty(); line = readLine(in)) {
            if (line.startsWith("Content-Length:")) {
                contentLength = Integer.parseInt(line.substring("Content-Length:".length()).trim());
            }
        }
        return contentLength;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int c = in.read(); c != '\n'; c = in.read()) {
            if (c == -1) {
                throw new EOFException();
            }
            if (c != '\r') {
                line.append((char) c);
            }
        }
        return line.toString();
    }

    private static void assertOpen(Socket socket) throws IOException {
        int previousTimeout = socket.getSoTimeout();
        socket.setSoTimeout(OPEN_CHECK_TIMEOUT_MS);
        assertThrows(SocketTimeoutException.class, () -> socket.getInputStream().read());
        socket.setSoTimeout(previousTimeout);
    }

    private static void assertCancelled(JsonObject response) {
        assertFalse(response.has("result"));
        assertEquals(ResponseErrorCode.RequestCancelled.getValue(),
                response.getAsJsonObject("error").get("code").getAsInt());
    }

    private static void assertClosedByServer(Socket socket) {
        try {
            socket.getInputStream().transferTo(OutputStream.nullOutputStream());
        } catch (SocketTimeoutException e) {
            fail("The server did not close the connection");
        } catch (IOException e) {
            // A reset connection is closed too.
        }
    }

    private static boolean hasThreadNamed(String prefix) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && thread.getName().startsWith(prefix));
    }

    private static InetAddress localhost() throws UnknownHostException {
        return InetAddress.getByName("127.0.0.1");
    }
}
