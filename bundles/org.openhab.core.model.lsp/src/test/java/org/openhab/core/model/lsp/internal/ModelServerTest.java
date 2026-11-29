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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.model.core.ModelRepository;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;
import org.openhab.core.thing.ThingRegistry;

/**
 * Tests that the {@link ModelServer} closes the connected clients when it is deactivated.
 *
 * @author Thomas Leber - Initial contribution
 */
@NonNullByDefault
@Timeout(30)
public class ModelServerTest {

    @Test
    public void deactivateClosesConnectedClients() throws Exception {
        ScriptServiceUtil scriptServiceUtil = mock(ScriptServiceUtil.class);
        when(scriptServiceUtil.getItemRegistryInstance()).thenReturn(mock(ItemRegistry.class));
        when(scriptServiceUtil.getThingRegistryInstance()).thenReturn(mock(ThingRegistry.class));
        when(scriptServiceUtil.getModelRepositoryInstance()).thenReturn(mock(ModelRepository.class));

        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }

        ModelServer server = new ModelServer(scriptServiceUtil, mock(ScriptEngine.class));
        server.activate(Map.of("port", port));

        try (Socket client = connect(port)) {
            client.setSoTimeout(10000);
            // the session is running once the server answers a request
            client.getOutputStream().write(request().getBytes());
            client.getOutputStream().flush();
            assertThat(client.getInputStream().read() != -1, is(true));

            server.deactivate();

            assertThat(readUntilClosed(client), is(true));
        } finally {
            // also when the test fails before, deactivating twice is harmless
            server.deactivate();
        }
    }

    private static Socket connect(int port) throws InterruptedException {
        // the server socket is opened asynchronously
        for (int i = 0; i < 100; i++) {
            try {
                return new Socket(InetAddress.getLoopbackAddress(), port);
            } catch (IOException e) {
                Thread.sleep(100);
            }
        }
        throw new AssertionError("Language Server did not start");
    }

    private static String request() {
        String content = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"capabilities\":{}}}";
        return "Content-Length: " + content.length() + "\r\n\r\n" + content;
    }

    private static boolean readUntilClosed(Socket client) {
        try {
            while (client.getInputStream().read() != -1) {
                // skip the rest of the answer
            }
            return true;
        } catch (IOException e) {
            // closed by the server
            return !(e instanceof java.net.SocketTimeoutException);
        }
    }
}
