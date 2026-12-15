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
package org.openhab.core.io.websocket.audio.internal;

import static java.nio.ByteBuffer.wrap;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeRequest;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeResponse;
import org.eclipse.jetty.websocket.api.Callback;
import org.openhab.core.audio.AudioDialogProvider;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.io.websocket.WebSocketAdapter;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.ws.rs.core.SecurityContext;

/**
 * The {@link PCMWebSocketAdapter} creates instances of {@link PCMWebSocketConnection} to handle PCM audio streams.
 *
 * @author Miguel Álvarez Díez - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { PCMWebSocketAdapter.class, WebSocketAdapter.class })
public class PCMWebSocketAdapter implements WebSocketAdapter {
    public static final String ADAPTER_ID = "audio-pcm";
    private static final String COMPRESSION_EXTENSION = "permessage-deflate";

    private final Logger logger = LoggerFactory.getLogger(PCMWebSocketAdapter.class);
    private final ScheduledExecutorService executor = ThreadPoolManager.getScheduledPool("audio-pcm-websocket");
    protected final BundleContext bundleContext;
    protected final AudioManager audioManager;
    protected final AudioDialogProvider audioDialogProvider;
    private final ScheduledFuture<?> pingTask;
    private final Set<PCMWebSocketConnection> webSocketConnections = Collections.synchronizedSet(new HashSet<>());

    @Activate
    public PCMWebSocketAdapter(BundleContext bundleContext, final @Reference AudioManager audioManager,
            final @Reference AudioDialogProvider audioDialogProvider) {
        this.bundleContext = bundleContext;
        this.audioManager = audioManager;
        this.audioDialogProvider = audioDialogProvider;
        this.pingTask = executor.scheduleWithFixedDelay(this::pingHandlers, 10, 5, TimeUnit.SECONDS);
    }

    protected void onSpeakerConnected(PCMWebSocketConnection speaker) {
        PCMWebSocketConnection previous;
        synchronized (webSocketConnections) {
            previous = webSocketConnections.stream().filter(
                    connection -> !connection.equals(speaker) && connection.getId().equalsIgnoreCase(speaker.getId()))
                    .findAny().orElse(null);
            if (previous != null) {
                webSocketConnections.remove(previous);
            }
            webSocketConnections.add(speaker);
            logger.debug("connected speakers {}", webSocketConnections.size());
        }
        // A client that reconnects, such as a reloaded page, replaces its old connection, which may not have closed
        if (previous != null && !previous.equals(speaker)) {
            logger.debug("speaker '{}' reconnected, closing its previous connection", speaker.getId());
            previous.closeReplaced();
        }
    }

    protected void onClientDisconnected(PCMWebSocketConnection connection) {
        logger.debug("speaker disconnected '{}'", connection.getId());
        synchronized (webSocketConnections) {
            webSocketConnections.remove(connection);
            logger.debug("connected speakers {}", webSocketConnections.size());
        }
    }

    public @Nullable PCMWebSocketConnection getSpeakerConnection(String id) {
        synchronized (webSocketConnections) {
            return webSocketConnections.stream()
                    .filter(speakerConnection -> speakerConnection.getId().equalsIgnoreCase(id)).findAny().orElse(null);
        }
    }

    @Override
    public String getId() {
        return ADAPTER_ID;
    }

    @Override
    public @Nullable Object createWebSocket(JettyServerUpgradeRequest servletUpgradeRequest,
            JettyServerUpgradeResponse servletUpgradeResponse, SecurityContext securityContext) {
        logger.debug("creating connection");
        // Removes compression which can cause audio streams to fail
        servletUpgradeResponse.setExtensions(servletUpgradeResponse.getExtensions().stream()
                .filter(extension -> !COMPRESSION_EXTENSION.equals(extension.getName())).toList());
        return new PCMWebSocketConnection(this, executor);
    }

    @Deactivate
    @SuppressWarnings("unused")
    public synchronized void deactivate() {
        logger.debug("stopping connection check");
        pingTask.cancel(true);
        disconnectAll();
    }

    private void pingHandlers() {
        ArrayList<PCMWebSocketConnection> handlers = new ArrayList<>(webSocketConnections);
        for (var handler : handlers) {
            if (handler != null) {
                var session = handler.getSession();
                if (session != null) {
                    // Sending is asynchronous since Jetty 12, so the failure is reported to the callback instead of
                    // being thrown.
                    session.sendPing(wrap("oh".getBytes(StandardCharsets.UTF_8)), Callback.from(() -> {
                    }, error -> {
                        logger.debug("Ping failed, disconnecting speaker '{}'", handler.getId());
                        session.close();
                    }));
                }
            }

        }
    }

    private void disconnectAll() {
        logger.debug("Disconnecting {} clients...", webSocketConnections.size());
        ArrayList<PCMWebSocketConnection> connections = new ArrayList<>(webSocketConnections);
        for (var connection : connections) {
            onClientDisconnected(connection);
            connection.disconnect();
        }
    }
}
