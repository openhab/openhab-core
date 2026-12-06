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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.mock;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.OpenHAB;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link ModelServer}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ModelServerTest {

    private static final String CLIENT_ROOT = "file:///home/user/openhab-conf";
    private static final String MARKER = "marker-7d1c0e";
    private static final int READ_TIMEOUT_MS = 60000;

    private @TempDir @NonNullByDefault({}) Path configFolder;
    private @Nullable String previousConfigFolder;

    private final ExecutorService connections = Executors.newCachedThreadPool();
    private final List<Socket> sockets = new ArrayList<>();

    @BeforeEach
    public void setUp() throws IOException {
        previousConfigFolder = System.setProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT, configFolder.toString());
        Path items = Files.createDirectories(configFolder.resolve("items"));
        Files.writeString(items.resolve("test.items"), "Switch TestSwitch // " + MARKER + "\n");
        Files.writeString(items.resolve("test.xmi"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <xmi:XMI xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"/>
                """);
    }

    @AfterEach
    public void tearDown() throws IOException {
        for (Socket socket : sockets) {
            socket.close();
        }
        connections.shutdownNow();
        String previousConfigFolder = this.previousConfigFolder;
        if (previousConfigFolder == null) {
            System.clearProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT);
        } else {
            System.setProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT, previousConfigFolder);
        }
    }

    @Test
    public void unexpectedExceptionsAreNotSentToTheClient() {
        ResponseError error = ModelServer.toResponseError(
                new CompletionException(new IndexOutOfBoundsException("Position [] text was : password=\"secret\"")));

        assertEquals(ResponseErrorCode.InternalError.getValue(), error.getCode());
        assertEquals("Internal error.", error.getMessage());
        assertNull(error.getData());
    }

    @Test
    public void responseErrorsAreSentToTheClient() {
        ResponseError responseError = new ResponseError(ResponseErrorCode.InvalidParams, "message", "data");

        ResponseError error = ModelServer
                .toResponseError(new CompletionException(new ResponseErrorException(responseError)));

        assertEquals(ResponseErrorCode.InvalidParams.getValue(), error.getCode());
        assertEquals("message", error.getMessage());
        assertEquals("data", error.getData());
    }

    @Test
    public void servesOpenhabDslDocuments() throws IOException {
        Socket socket = connectAndInitialize();

        send(socket, request(2, "textDocument/documentSymbol", textDocument("test.items")));

        JsonObject response = readResponse(socket, 2);
        assertTrue(response.has("result"), response::toString);
        assertTrue(response.get("result").toString().contains("TestSwitch"), response::toString);
    }

    @Test
    public void internalErrorsDoNotContainTheDocumentText() throws IOException {
        Socket socket = connectAndInitialize();

        // A position past the end of the file makes Xtext put the whole file text into the exception message.
        send(socket, request(2, "textDocument/hover",
                textDocument("test.items") + ",\"position\":{\"line\":9999,\"character\":0}"));

        JsonObject response = readResponse(socket, 2);
        assertFalse(response.toString().contains(MARKER));
        assertTrue(response.has("error"), response::toString);
        JsonObject error = response.getAsJsonObject("error");
        assertEquals(ResponseErrorCode.InternalError.getValue(), error.get("code").getAsInt());
        assertFalse(error.has("data"));
    }

    @Test
    public void refusesDocumentsOfOtherTypes() throws IOException {
        Socket socket = connectAndInitialize();

        // This uses semanticTokens because it loads the file before checking its type, while documentSymbol just
        // returns an empty list.
        send(socket, request(2, "textDocument/semanticTokens/full", textDocument("test.items")));
        JsonObject supported = readResponse(socket, 2);
        assertTrue(supported.has("result"), supported::toString);

        send(socket, request(3, "textDocument/semanticTokens/full", textDocument("test.xmi")));

        JsonObject response = readResponse(socket, 3);
        assertFalse(response.has("result"), response::toString);
        assertEquals(ResponseErrorCode.InternalError.getValue(),
                response.getAsJsonObject("error").get("code").getAsInt());
    }

    /**
     * Connects a client to a new {@link ModelServer} over a loopback socket and initializes it. The server creates its
     * injector and launcher the same way as it does in openHAB.
     */
    private Socket connectAndInitialize() throws IOException {
        // The rule and script languages bind what ScriptServiceUtil returns, and Guice does not accept null.
        ModelServer server = new ModelServer(mock(ScriptServiceUtil.class, RETURNS_MOCKS), mock(ScriptEngine.class));
        Socket client;
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            client = new Socket(listener.getInetAddress(), listener.getLocalPort());
            sockets.add(client);
            Socket serverSide = listener.accept();
            sockets.add(serverSide);
            connections.execute(() -> {
                // Closing the socket when the server stops makes a broken server fail the test at once, instead of
                // after the read timeout.
                try (Socket socket = serverSide) {
                    server.handleConnection(socket);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        client.setSoTimeout(READ_TIMEOUT_MS);
        send(client, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"processId\":null,"
                + "\"rootUri\":\"" + CLIENT_ROOT + "\",\"capabilities\":{}}}");
        JsonObject response = readResponse(client, 1);
        assertTrue(response.has("result"), response::toString);
        send(client, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
        return client;
    }

    /**
     * Points to a file in the items folder, which has to exist because the client can't tell a refused file from a
     * missing one.
     */
    private String textDocument(String fileName) {
        assertTrue(Files.isRegularFile(configFolder.resolve("items").resolve(fileName)), fileName);
        return "\"textDocument\":{\"uri\":\"" + CLIENT_ROOT + "/items/" + fileName + "\"}";
    }

    private static String request(int id, String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":{" + params + "}}";
    }

    private static void send(Socket socket, String json) throws IOException {
        byte[] content = json.getBytes(StandardCharsets.UTF_8);
        OutputStream out = socket.getOutputStream();
        out.write(("Content-Length: " + content.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(content);
        out.flush();
    }

    /**
     * Reads messages until the response to the given request arrives, skipping notifications such as diagnostics and
     * requests from the server.
     */
    private static JsonObject readResponse(Socket socket, int id) throws IOException {
        while (true) {
            JsonObject message = JsonParser.parseString(readMessage(socket.getInputStream())).getAsJsonObject();
            if (!message.has("method") && message.has("id") && message.get("id").getAsInt() == id) {
                return message;
            }
        }
    }

    private static String readMessage(InputStream in) throws IOException {
        int contentLength = -1;
        for (String line = readLine(in); !line.isEmpty(); line = readLine(in)) {
            if (line.startsWith("Content-Length:")) {
                contentLength = Integer.parseInt(line.substring("Content-Length:".length()).trim());
            }
        }
        return new String(in.readNBytes(contentLength), StandardCharsets.UTF_8);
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
}
