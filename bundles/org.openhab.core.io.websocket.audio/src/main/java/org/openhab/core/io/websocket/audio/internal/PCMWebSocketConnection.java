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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSource;
import org.osgi.framework.ServiceRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@link PCMWebSocketConnection} represents a WebSocket connection used to transmit PCM audio.
 * <p>
 * The websocket uses the text protocol for send commands represented by {@link WebSocketCommand} and the binary
 * protocol to transmit the audio data.
 * <p>
 * The websocket supports only one line for the {@link PCMWebSocketAudioSource} (the audio is shared on the server),
 * the data transmission is instructed by the server (START_LISTENING and STOP_LISTENING commands).
 * <p>
 * The server sends DIALOG_IDLE each time the dialog finishes an interaction, so the client knows when no reply is
 * coming.
 * <p>
 * The websocket supports multiple lines for the {@link PCMWebSocketAudioSink} (to accomplish that, the outgoing data
 * chucks are prefixed with a 6 byte header to transmit the identity and format specification, check
 * {@link PCMWebSocketAudioSink.PCMWebSocketOutputStream})
 *
 * @author Miguel Álvarez Díez - Initial contribution
 */
@WebSocket
@NonNullByDefault
@SuppressWarnings("unused")
public class PCMWebSocketConnection {
    /**
     * Close code telling the client that a newer connection with its id replaced this one, so it should not reconnect.
     */
    public static final int CLOSE_REPLACED = 4000;

    private final Logger logger = LoggerFactory.getLogger(PCMWebSocketConnection.class);
    protected final Map<String, ServiceRegistration<?>> audioComponentRegistrations = new ConcurrentHashMap<>();
    private volatile @Nullable Session session;
    private final PCMWebSocketAdapter wsAdapter;
    private final ScheduledExecutorService executor;
    private @Nullable ScheduledFuture<?> scheduledDisconnection;

    private boolean initialized = false;
    private @Nullable Runnable dialogTrigger = null;

    private final ObjectMapper jsonMapper = JsonMapper.builder().configureForJackson2().build();
    private volatile String id = "";
    private volatile @Nullable PCMWebSocketAudioSource audioSource = null;
    // identifies the registered components, so an abort of components already unregistered is ignored
    private volatile @Nullable Object registration = null;
    private volatile boolean replaced = false;

    public PCMWebSocketConnection(PCMWebSocketAdapter wsAdapter, ScheduledExecutorService executor) {
        this.wsAdapter = wsAdapter;
        this.executor = executor;
    }

    public void sendAudio(byte[] id, byte[] b) {
        try {
            var session = getSession();
            if (session != null) {
                // concat stream identifier and send
                ByteBuffer buff = ByteBuffer.wrap(new byte[id.length + b.length]);
                buff.put(id);
                buff.put(b);
                session.sendBinary(ByteBuffer.wrap(buff.array()), Callback.NOOP);
            }
        } catch (IllegalStateException ignored) {
            logger.warn("Unable to send audio buffer");
        }
    }

    public void setListening(boolean listening) {
        sendClientCommand(new WebSocketCommand(listening ? WebSocketCommand.OutputCommands.START_LISTENING
                : WebSocketCommand.OutputCommands.STOP_LISTENING));
    }

    private void sendDialogIdle() {
        sendClientCommand(new WebSocketCommand(WebSocketCommand.OutputCommands.DIALOG_IDLE));
    }

    public void disconnect() {
        var session = getSession();
        if (session != null) {
            session.close();
        }
    }

    /**
     * Unregisters the audio components and closes the connection, without waiting for the client to close it.
     * The client is told not to reconnect, as a newer connection replaced this one.
     */
    public void closeReplaced() {
        replaced = true;
        unregisterSpeakerComponents();
        var session = getSession();
        if (session != null) {
            session.close(CLOSE_REPLACED, "Replaced by a newer connection", Callback.NOOP);
        }
    }

    @OnWebSocketOpen
    public void onWebSocketOpen(@Nullable Session sess) {
        if (sess == null) {
            // never
            return;
        }
        this.session = sess;
        logger.debug("New client connected.");
        scheduledDisconnection = executor.schedule(() -> sess.close(), 5, TimeUnit.SECONDS);
    }

    private <T extends WebSocketCommand> void sendClientCommand(T msg) {
        var session = getSession();
        if (session != null) {
            try {
                session.sendText(jsonMapper.writeValueAsString(msg), Callback.NOOP);
            } catch (JacksonException e) {
                logger.warn("JacksonException writing JSON message", e);
            }
        }
    }

    @OnWebSocketMessage
    public void onWebSocketBinary(ByteBuffer payload, Callback callback) {
        logger.trace("Received binary data of length {}", payload.remaining());
        PCMWebSocketAudioSource audioSource = this.audioSource;
        if (audioSource == null) {
            callback.succeed();
            return;
        }
        byte[] bytes = new byte[payload.remaining()];
        payload.get(bytes);
        // the payload is not used after copying it, so release Jetty's frame buffer right away
        callback.succeed();
        PCMWebSocketStreamIdUtil.AudioPacketData streamData;
        try {
            streamData = PCMWebSocketStreamIdUtil.parseAudioPacket(bytes);
        } catch (IOException e) {
            logger.warn("Exception processing binary message: {}", e.getMessage());
            return;
        }
        audioSource.writeToStreams(streamData.id(), streamData.sampleRate(), streamData.bitDepth(),
                streamData.channels(), streamData.audioData());
    }

    @OnWebSocketMessage
    public void onWebSocketText(@Nullable String message) {
        try {
            JsonNode rootMessageNode = jsonMapper.readTree(message);
            if (rootMessageNode.has("cmd")) {
                String cmd = rootMessageNode.get("cmd").asString().trim().toUpperCase();
                try {
                    logger.debug("Handling msg '{}'", cmd);
                    var messageType = WebSocketCommand.InputCommands.valueOf(cmd);
                    switch (messageType) {
                        case INITIALIZE -> {
                            JsonNode argsNode = rootMessageNode.get("args");
                            var clientOptions = jsonMapper.treeToValue(argsNode, ConnectionOptions.class);
                            var scheduledDisconnection = this.scheduledDisconnection;
                            if (scheduledDisconnection != null) {
                                scheduledDisconnection.cancel(true);
                            }
                            // One connection at a time, so a connection with the same id can't register between
                            // replacing the previous one and registering this one
                            synchronized (wsAdapter) {
                                // a newer connection replaced this one while it waited
                                if (replaced) {
                                    return;
                                }
                                // a repeated INITIALIZE replaces this connection's own components
                                unregisterSpeakerComponents();
                                // the new id only now, so a connection with the old id still finds this one
                                id = clientOptions.id;
                                wsAdapter.onSpeakerConnected(this);
                                registerSpeakerComponents(id, clientOptions);
                            }
                            sendClientCommand(new WebSocketCommand(WebSocketCommand.OutputCommands.INITIALIZED));
                        }
                        case ON_SPOT -> onRemoteSpot();
                    }
                } catch (JacksonException | IOException | IllegalStateException e) {
                    logger.warn("Error handling command '{}' with message: {}. Disconnecting client", cmd,
                            e.getMessage());
                    disconnect();
                }
            }
        } catch (JacksonException e) {
            logger.warn("Exception parsing JSON message.", e);
            logger.warn("Disconnecting client.");
            disconnect();
        }
    }

    @OnWebSocketError
    public void onWebSocketError(@Nullable Throwable cause) {
        logger.debug("WebSocket Error", cause);
    }

    @OnWebSocketClose
    public void onWebSocketClose(int statusCode, @Nullable String reason) {
        this.session = null;
        logger.debug("Session closed with code {}: {}", statusCode, reason);
        wsAdapter.onClientDisconnected(this);
        unregisterSpeakerComponents();
    }

    public void setSinkVolume(int value) {
        if (initialized) {
            sendClientCommand(
                    new WebSocketCommand(WebSocketCommand.OutputCommands.SINK_VOLUME, Map.of("value", value)));
        }
    }

    public void setSourceVolume(int value) {
        if (initialized) {
            sendClientCommand(
                    new WebSocketCommand(WebSocketCommand.OutputCommands.SOURCE_VOLUME, Map.of("value", value)));
        }
    }

    public @Nullable Session getSession() {
        return this.session;
    }

    public boolean isConnected() {
        Session sess = this.session;
        return sess != null && sess.isOpen();
    }

    private synchronized void registerSpeakerComponents(String id, ConnectionOptions clientOptions) throws IOException {
        if (id.isBlank()) {
            throw new IOException("Unable to register audio components");
        }
        String label = "PCM Audio WebSocket (" + id + ")";
        logger.debug("Registering dialog components for '{}'", id);
        this.initialized = true;
        var registration = this.registration = new Object();
        // unregistering the components aborts their dialog, which must not close the connection
        Runnable onAbort = () -> {
            if (registration.equals(this.registration)) {
                disconnect();
            }
        };
        // register source
        var audioSource = this.audioSource = new PCMWebSocketAudioSource(getSourceId(id), label, this);
        logger.debug("Registering audio source {}", audioSource.getId());
        audioComponentRegistrations.put(audioSource.getId(),
                wsAdapter.bundleContext.registerService(AudioSource.class.getName(), audioSource, new Hashtable<>()));
        // register sink
        var audioSink = new PCMWebSocketAudioSink(getSinkId(id), label, this, clientOptions.forceSampleRate,
                clientOptions.forceBitDepth, clientOptions.forceChannels);
        logger.debug("Registering audio sink {}", audioSink.getId());
        audioComponentRegistrations.put(audioSink.getId(),
                wsAdapter.bundleContext.registerService(AudioSink.class.getName(), audioSink, new Hashtable<>()));
        // init dialog
        if (clientOptions.startDialog) {
            var dialogProvider = this.wsAdapter.audioDialogProvider;
            if (dialogProvider == null) {
                throw new IOException("Voice functionality is not ready");
            }
            String locationItem = !clientOptions.locationItem.isBlank() ? clientOptions.locationItem : null;
            String listeningItem = !clientOptions.listeningItem.isBlank() ? clientOptions.listeningItem : null;
            if (clientOptions.keywordSpotting) {
                dialogTrigger = null;
                if (!dialogProvider.startKeywordSpottingDialog(audioSink, audioSource, locationItem, listeningItem,
                        onAbort, this::sendDialogIdle)) {
                    throw new IOException("Unable to start the keyword spotting dialog");
                }
            } else {
                dialogTrigger = dialogProvider.startDialog(audioSink, audioSource, locationItem, listeningItem, onAbort,
                        this::sendDialogIdle);
            }
        } else {
            dialogTrigger = null;
        }
    }

    private synchronized void unregisterSpeakerComponents() {
        registration = null;
        initialized = false;
        dialogTrigger = null;
        var audioSource = this.audioSource;
        this.audioSource = null;
        if (audioSource != null) {
            try {
                audioSource.close();
            } catch (Exception ignored) {
            }
        }
        // only this connection's components, as a newer connection may have registered the same ids
        audioComponentRegistrations.keySet().forEach(componentId -> {
            ServiceRegistration<?> registration = audioComponentRegistrations.remove(componentId);
            if (registration != null) {
                logger.debug("Unregistering audio component {}", componentId);
                registration.unregister();
            }
        });
    }

    private void onRemoteSpot() {
        var dialogTrigger = this.dialogTrigger;
        if (dialogTrigger != null) {
            dialogTrigger.run();
        }
    }

    private String getSinkId(String id) {
        return "pcm::" + id + "::sink";
    }

    private String getSourceId(String id) {
        return "pcm::" + id + "::source";
    }

    public String getId() {
        return id;
    }

    private static class WebSocketCommand {
        public String cmd = "";
        public Map<String, Object> args;

        public WebSocketCommand(OutputCommands cmd) {
            this(cmd, new HashMap<>());
        }

        public WebSocketCommand(OutputCommands cmd, Map<String, Object> args) {
            this.cmd = cmd.name();
            this.args = args;
        }

        public enum OutputCommands {
            INITIALIZED,
            START_LISTENING,
            STOP_LISTENING,
            DIALOG_IDLE,
            SINK_VOLUME,
            SOURCE_VOLUME,
        }

        public enum InputCommands {
            INITIALIZE,
            ON_SPOT,
        }
    }

    /**
     * The {@link ConnectionOptions} represents the options provided by the ws client.
     */
    public static class ConnectionOptions {
        /**
         * Identifier to concatenate to related services (dialog, source and sick)
         */
        public String id = "";
        /**
         * Force sink audio sample rate (resample in server)
         */
        public @Nullable Integer forceSampleRate;
        /**
         * Force sink audio bit depth (resample in server)
         */
        public @Nullable Integer forceBitDepth;
        /**
         * Force sink audio channels (resample in server)
         */
        public @Nullable Integer forceChannels;
        /**
         * Start a dialog processor using the registered audio components
         */
        public boolean startDialog = false;
        /**
         * Trigger the dialog with the default keyword spotter instead of ON_SPOT commands
         */
        public boolean keywordSpotting = false;
        /**
         * Listening item for the dialog
         */
        public String listeningItem = "";
        /**
         * Location item for the dialog
         */
        public String locationItem = "";

        public ConnectionOptions() {
        }
    }
}
