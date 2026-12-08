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

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.MessageProducer;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.json.ConcurrentMessageProcessor;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.xtext.ide.server.LanguageServerImpl;
import org.openhab.core.common.NamedThreadFactory;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.inject.Guice;
import com.google.inject.Injector;

/**
 * A service component exposing a Language Server via sockets.
 *
 * @author Simon Kaufmann - Initial contribution
 * @author Dan Cunningham - Turn off by default and limit what clients can use
 */
@Component(immediate = true, service = ModelServer.class, configurationPid = ModelServer.CONFIGURATION_PID, //
        property = Constants.SERVICE_PID + "=org.openhab.lsp")
@ConfigurableService(category = "system", label = "Language Server (LSP)", description_uri = ModelServer.CONFIG_URI)
@NonNullByDefault
public class ModelServer {

    public static final String CONFIGURATION_PID = "org.openhab.lsp";
    protected static final String CONFIG_URI = "system:lsp";

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_PORT = "port";
    private static final String KEY_ADDRESS = "address";
    private static final int DEFAULT_PORT = 5007;

    // Clients are not authenticated, so they get a small limit until they have sent initialize.
    static final int MAX_MESSAGE_SIZE_BEFORE_INITIALIZE = 64 * 1024;
    // A larger message could only open a document that goes over the limit for the text of open documents.
    static final int MAX_MESSAGE_SIZE = 2 * 1024 * 1024;
    private static final Duration ACCEPT_RETRY_DELAY = Duration.ofSeconds(1);
    private static final Duration LISTENER_STOP_TIMEOUT = Duration.ofSeconds(5);
    // Long enough for the first build of a large config folder on a small machine.
    private static final Duration REQUEST_STOP_TIMEOUT = Duration.ofMinutes(5);
    private static final int DEFAULT_MAX_CLIENTS = 4;
    private static final String CONTENT_LENGTH_HEADER = "Content-Length";
    private static final String CONTENT_TYPE_HEADER = "Content-Type";

    private final Logger logger = LoggerFactory.getLogger(ModelServer.class);

    private final ExecutorService pool = ThreadPoolManager.getPool("lsp");
    private final ScheduledExecutorService scheduler = ThreadPoolManager
            .getScheduledPool(ThreadPoolManager.THREAD_POOL_NAME_COMMON);
    private final ThreadFactory readerThreadFactory = new NamedThreadFactory("lsp-client", true);
    private final Set<Socket> clients = new HashSet<>();
    private final RegistryProvider registryProvider;
    private final ClientLimits limits;

    private @Nullable ServerSocket serverSocket;
    private @Nullable Future<?> listener;

    @Activate
    public ModelServer(final @Reference ScriptServiceUtil scriptServiceUtil,
            final @Reference ScriptEngine scriptEngine) {
        this(scriptServiceUtil, scriptEngine, ClientLimits.DEFAULT);
    }

    ModelServer(ScriptServiceUtil scriptServiceUtil, ScriptEngine scriptEngine, ClientLimits limits) {
        this.registryProvider = new RegistryProvider(scriptServiceUtil, scriptEngine);
        this.limits = limits;
    }

    @Activate
    public void activate(Map<String, Object> config) {
        if (!ConfigParser.valueAsOrElse(config.get(KEY_ENABLED), Boolean.class, false)) {
            logger.info("Language Server Protocol (LSP) service is disabled. Turn it on in its settings to edit "
                    + "configuration files in an editor such as VS Code.");
            return;
        }
        int port = DEFAULT_PORT;
        try {
            port = config.containsKey(KEY_PORT) ? Integer.parseInt(config.get(KEY_PORT).toString()) : DEFAULT_PORT;
        } catch (NumberFormatException e) {
            logger.warn("Couldn't parse '{}', using default port '{}' for the Language Server instead",
                    config.get(KEY_PORT), DEFAULT_PORT);
        }
        Object configuredAddress = config.get(KEY_ADDRESS);
        String address = configuredAddress == null ? "" : configuredAddress.toString().trim();

        try {
            // An empty address means all network interfaces, which getByName would take as the loopback address.
            ServerSocket serverSocket = new ServerSocket(port, 0,
                    address.isEmpty() ? null : InetAddress.getByName(address));
            this.serverSocket = serverSocket;
            listener = pool.submit(() -> listen(serverSocket));
            InetAddress boundAddress = serverSocket.getInetAddress();
            logger.info("Started Language Server Protocol (LSP) service on {}:{}",
                    boundAddress instanceof Inet6Address ? "[" + boundAddress.getHostAddress() + "]"
                            : boundAddress.getHostAddress(),
                    serverSocket.getLocalPort());
            if (maxClients() == 0) {
                logger.warn("The Language Server cannot accept clients, as its thread pool has only one thread. "
                        + "Set org.openhab.threadpool:lsp to 2 or more.");
            }
        } catch (IOException e) {
            logger.error("Error starting the Language Server on {}:{}: {}", address.isEmpty() ? "0.0.0.0" : address,
                    port, e.getMessage());
        }
    }

    @Deactivate
    public void deactivate() {
        ServerSocket serverSocket = this.serverSocket;
        if (serverSocket != null) {
            closeQuietly(serverSocket);
        }
        List<Socket> connectedClients;
        synchronized (clients) {
            connectedClients = List.copyOf(clients);
        }
        connectedClients.forEach(this::closeQuietly);
        Future<?> listener = this.listener;
        if (listener != null) {
            try {
                // Closing the socket frees the port only after listen() has left accept(), and a changed
                // configuration binds the port again right away.
                listener.get(LISTENER_STOP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException e) {
                logger.warn("The Language Server stopped listening with an error", e.getCause());
            } catch (TimeoutException e) {
                logger.debug("The Language Server did not stop listening within {}", LISTENER_STOP_TIMEOUT);
            }
        }
    }

    @Nullable
    InetSocketAddress getLocalAddress() {
        ServerSocket serverSocket = this.serverSocket;
        return serverSocket == null ? null : (InetSocketAddress) serverSocket.getLocalSocketAddress();
    }

    private void listen(ServerSocket serverSocket) {
        while (!serverSocket.isClosed()) {
            logger.debug("Going to wait for a client to connect");
            try {
                Socket client = serverSocket.accept();
                if (addClient(serverSocket, client)) {
                    // Scheduled here, so a client that waits in the queue of the pool cannot keep its place.
                    ScheduledFuture<?> headerDeadline = scheduler.schedule(() -> closeSilentClient(client),
                            limits.handshakeTimeout().toMillis(), TimeUnit.MILLISECONDS);
                    pool.execute(() -> handleConnection(client, headerDeadline));
                } else {
                    logger.debug("Closing connection of LSP client {}, too many clients are connected",
                            client.getRemoteSocketAddress());
                    closeQuietly(client);
                }
            } catch (IOException e) {
                if (!serverSocket.isClosed()) {
                    logger.error("Error accepting client connection: {}", e.getMessage());
                    try {
                        // A lasting accept error, such as running out of file handles, would otherwise flood the log.
                        Thread.sleep(ACCEPT_RETRY_DELAY.toMillis());
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private boolean addClient(ServerSocket serverSocket, Socket client) {
        synchronized (clients) {
            return !serverSocket.isClosed() && clients.size() < maxClients() && clients.add(client);
        }
    }

    private void removeClient(Socket client) {
        synchronized (clients) {
            clients.remove(client);
        }
    }

    int maxClients() {
        return pool instanceof ThreadPoolExecutor executor ? maxClients(executor.getMaximumPoolSize())
                : DEFAULT_MAX_CLIENTS;
    }

    /**
     * Returns the number of clients a pool of the given size can serve. Each client holds a thread of the pool while
     * it is connected, and listen() holds one more.
     */
    static int maxClients(int poolSize) {
        return Math.max(0, poolSize - 1);
    }

    private void closeSilentClient(Socket client) {
        logger.debug("Closing connection of LSP client {} as it did not send a message in time",
                client.getRemoteSocketAddress());
        closeQuietly(client);
        removeClient(client);
    }

    private void handleConnection(Socket client, Future<?> headerDeadline) {
        SocketAddress clientAddress = client.getRemoteSocketAddress();
        logger.debug("Client {} connected", clientAddress);
        try (client) {
            client.setKeepAlive(true);
            BufferedInputStream input = new BufferedInputStream(client.getInputStream());
            if (startsWithLspHeader(input)) {
                // The setup in serve() can take seconds on a small machine, so it does not count as the client's time.
                headerDeadline.cancel(false);
                serve(client, input);
            } else {
                logger.debug("Closing connection of LSP client {} as it did not send an LSP header", clientAddress);
            }
        } catch (IOException e) {
            logger.debug("Error communicating with LSP client {}: {}", clientAddress, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            headerDeadline.cancel(false);
            removeClient(client);
        }
        logger.debug("Client {} disconnected", clientAddress);
    }

    private void serve(Socket client, InputStream clientInput) throws IOException, InterruptedException {
        ClientSession session = new ClientSession(limits, client.getRemoteSocketAddress(), client);
        ClientHandshake handshake = new ClientHandshake(scheduler, limits.handshakeTimeout(),
                () -> session.disconnect("it did not complete the handshake in time"));
        MessageLimitingInputStream input = new MessageLimitingInputStream(clientInput,
                MAX_MESSAGE_SIZE_BEFORE_INITIALIZE);
        WatchedOutputStream output = new WatchedOutputStream(client.getOutputStream());
        Injector injector = Guice.createInjector(new RuntimeServerModule(registryProvider, session));
        ExecutorService reader = Executors.newSingleThreadExecutor(readerThreadFactory);
        long checkInterval = Math.max(1, limits.writeTimeout().toMillis() / 4);
        ScheduledFuture<?> writeWatchdog = scheduler.scheduleWithFixedDelay(() -> {
            if (output.isBlockedLongerThan(limits.writeTimeout())) {
                session.disconnect("it does not read the responses");
            }
        }, checkInterval, checkInterval, TimeUnit.MILLISECONDS);
        try {
            LanguageServerImpl languageServer = injector.getInstance(LanguageServerImpl.class);
            Launcher<LanguageClient> launcher = new ClientLauncherBuilder(input, session)
                    .setLocalService(languageServer).setRemoteInterface(LanguageClient.class).setInput(input)
                    .setOutput(output).setExecutorService(reader).setExceptionHandler(ModelServer::toResponseError)
                    .wrapMessages(consumer -> trackHandshake(consumer, input, handshake, session)).create();
            languageServer.connect(launcher.getRemoteProxy());
            handshake.start();
            launcher.startListening().get();
        } catch (ExecutionException e) {
            logger.error("Error running the Language Server", e);
        } finally {
            handshake.stop();
            writeWatchdog.cancel(false);
            // Shutting down the request manager answers the cancelled requests, which would block on a client that
            // does not read.
            closeQuietly(client);
            ReleasingRequestManager requestManager = injector.getInstance(ReleasingRequestManager.class);
            requestManager.shutdown();
            reader.shutdownNow();
            // The client keeps its place until its builds are done, so reconnecting cannot run more builds at once.
            if (!requestManager.awaitTermination(REQUEST_STOP_TIMEOUT)) {
                logger.debug("Requests of LSP client {} are still running after {}", client.getRemoteSocketAddress(),
                        REQUEST_STOP_TIMEOUT);
            }
        }
        if (input.isLimitExceeded()) {
            logger.debug("Closed the connection of LSP client {} as it sent a message larger than {} bytes",
                    client.getRemoteSocketAddress(), input.getMaxMessageSize());
        }
    }

    private static MessageConsumer trackHandshake(MessageConsumer consumer, MessageLimitingInputStream input,
            ClientHandshake handshake, ClientSession session) {
        // LSP4J wraps outgoing messages too, and only the remote endpoint receives incoming ones.
        if (!(consumer instanceof RemoteEndpoint)) {
            return message -> {
                handshake.sending(message);
                consumer.consume(message);
            };
        }
        return message -> {
            if (!handshake.accept(message)) {
                session.disconnect("it sent a message before completing the handshake");
                return;
            }
            if (message instanceof RequestMessage request
                    && ClientHandshake.INITIALIZE_METHOD.equals(request.getMethod())) {
                input.setMaxMessageSize(MAX_MESSAGE_SIZE);
            }
            consumer.consume(message);
        };
    }

    /**
     * Checks that a client starts with an LSP header, so a browser cannot post an LSP message in an HTTP request.
     */
    private static boolean startsWithLspHeader(BufferedInputStream input) throws IOException {
        input.mark(CONTENT_LENGTH_HEADER.length());
        String start = new String(input.readNBytes(CONTENT_LENGTH_HEADER.length()), StandardCharsets.US_ASCII);
        input.reset();
        return start.startsWith(CONTENT_LENGTH_HEADER) || start.startsWith(CONTENT_TYPE_HEADER);
    }

    /**
     * Hides the stack trace of unexpected errors from clients, since it can contain the text of config files.
     */
    static ResponseError toResponseError(Throwable throwable) {
        ResponseError error = RemoteEndpoint.DEFAULT_EXCEPTION_HANDLER.apply(throwable);
        if (error.getCode() == ResponseErrorCode.InternalError.getValue()) {
            error.setData(null);
        }
        return error;
    }

    private void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException e) {
            logger.debug("Error closing LSP connection: {}", e.getMessage());
        }
    }

    /**
     * Launcher builder that reads the messages of a client with a {@link LimitedMessageProducer}.
     */
    private static class ClientLauncherBuilder extends LSPLauncher.Builder<LanguageClient> {

        private final MessageLimitingInputStream limitedInput;
        private final ClientSession session;
        private @Nullable MessageJsonHandler jsonHandler;

        ClientLauncherBuilder(MessageLimitingInputStream limitedInput, ClientSession session) {
            this.limitedInput = limitedInput;
            this.session = session;
        }

        @Override
        protected MessageJsonHandler createJsonHandler() {
            MessageJsonHandler handler = super.createJsonHandler();
            jsonHandler = handler;
            return handler;
        }

        @Override
        protected ConcurrentMessageProcessor createMessageProcessor(@NonNullByDefault({}) MessageProducer reader,
                @NonNullByDefault({}) MessageConsumer messageConsumer,
                @NonNullByDefault({}) LanguageClient remoteProxy) {
            return super.createMessageProcessor(
                    new LimitedMessageProducer(limitedInput, Objects.requireNonNull(jsonHandler), session),
                    messageConsumer, remoteProxy);
        }
    }
}
