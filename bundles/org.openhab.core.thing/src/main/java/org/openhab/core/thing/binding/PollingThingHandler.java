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
package org.openhab.core.thing.binding;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.i18n.CommunicationException;
import org.openhab.core.i18n.ConfigurationException;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatusInfo;

/**
 * {@link PollingThingHandler} is a base class for handlers that read the state of a device or service at a fixed
 * interval.
 * <p>
 * The base class owns the polling lifecycle: it starts polling in {@link #initialize()}, stops it in
 * {@link #dispose()}, maps failures to the Thing status, retries with an increasing delay after failures and pauses
 * while the bridge is offline. Polls never overlap. A subclass implements {@link #poll()} to fetch the data and
 * {@link #updateChannels(Object)} to publish it.
 * <p>
 * A minimal handler that polls a web service and supports {@code REFRESH}:
 *
 * <pre>{@code
 * public class WeatherHandler extends PollingThingHandler<WeatherData> {
 *
 *     private final Gson gson = new Gson();
 *     private final HttpClient httpClient;
 *
 *     public WeatherHandler(Thing thing, HttpClient httpClient) {
 *         super(thing);
 *         this.httpClient = httpClient;
 *     }
 *
 *     @Override
 *     protected WeatherData poll() throws IOException, TimeoutException, ExecutionException, InterruptedException {
 *         String url = getConfigAs(WeatherConfiguration.class).url;
 *         ContentResponse response = httpClient.newRequest(url).timeout(10, TimeUnit.SECONDS).send();
 *         if (response.getStatus() != HttpStatus.OK_200) {
 *             throw new IOException("Unexpected HTTP status " + response.getStatus());
 *         }
 *         try {
 *             WeatherData data = gson.fromJson(response.getContentAsString(), WeatherData.class);
 *             if (data == null) {
 *                 throw new IOException("Empty response");
 *             }
 *             return data;
 *         } catch (JsonSyntaxException e) {
 *             throw new IOException("Invalid response", e);
 *         }
 *     }
 *
 *     @Override
 *     protected void updateChannels(WeatherData data) {
 *         updateState(CHANNEL_TEMPERATURE, new QuantityType<>(data.temperature(), SIUnits.CELSIUS));
 *     }
 *
 *     @Override
 *     public void handleCommand(ChannelUID channelUID, Command command) {
 *         if (command instanceof RefreshType) {
 *             pollNow();
 *         }
 *     }
 * }
 * }</pre>
 *
 * The Thing type declares an integer configuration parameter {@value #CONFIG_REFRESH_INTERVAL} in seconds, which the
 * default {@link #getRefreshInterval()} reads.
 * <p>
 * Status handling:
 * <ul>
 * <li>{@code UNKNOWN} after initialization, until the first poll has finished, and while the status of the bridge is
 * {@code UNKNOWN}.</li>
 * <li>{@code ONLINE} after each successful poll, when {@link #updateChannels(Object)} has returned.</li>
 * <li>{@code OFFLINE} if {@link #poll()} or {@link #updateChannels(Object)} throws an exception. By default, the
 * detail is {@code COMMUNICATION_ERROR} and polling continues with a delay that starts at the refresh interval and
 * doubles after each consecutive failure, up to the larger of the refresh interval and {@link #getMaxRetryDelay()}. A
 * {@link ConfigurationException} leads to {@code CONFIGURATION_ERROR} and stops polling until the Thing is initialized
 * again. Override {@link #mapFailure(Exception)} to change the status, the delay, or whether polling stops.</li>
 * <li>{@code OFFLINE (CONFIGURATION_ERROR)} if {@link #initializePolling()} or one of the methods that return an
 * interval or a delay throws a {@link ConfigurationException} or returns a value that is not allowed.
 * Polling does not start until the Thing is initialized again, for example after a configuration change.
 * Any other exception thrown by these methods also prevents polling and is passed on to the framework, which sets a
 * Thing that is {@code INITIALIZING} to {@code UNINITIALIZED (HANDLER_INITIALIZING_ERROR)}. If the Thing was already
 * initialized, for example when its configuration is changed, it goes {@code OFFLINE (CONFIGURATION_ERROR)}.</li>
 * <li>{@code OFFLINE (COMMUNICATION_ERROR)} if a poll has not returned after {@link #getMaxPollDuration()}, or if the
 * scheduler does not accept tasks. Both are also logged as a warning.</li>
 * <li>{@code OFFLINE (BRIDGE_OFFLINE)} while the bridge is neither {@code ONLINE} nor {@code UNKNOWN}, or does not
 * exist. Polling resumes when the bridge comes back online. This does not apply after a failure that has stopped
 * polling, whose status remains.</li>
 * </ul>
 * In unit tests with a mocked {@link ThingHandlerCallback}, either let the callback apply status updates to the Thing,
 * or set the Thing {@code INITIALIZING} before calling {@link #initialize()} as the framework does. Results are not
 * published and bridge status changes are ignored once the Thing is {@code UNINITIALIZED} or {@code REMOVED}, because
 * that means it is being disposed or removed; a result that is already being published is not withdrawn.
 * <p>
 * A {@link RuntimeException} other than {@link CommunicationException} and {@link ConfigurationException}, or an
 * {@link Error}, is treated as a defect unless {@link #mapFailure(Exception)} handles it: it is logged as a warning
 * with its stack trace. Further defects are logged only at debug level until the operation has succeeded or the Thing
 * is initialized again. An {@link OutOfMemoryError} thrown while polling is passed on to the scheduler instead and
 * does not change the status; polling continues.
 * <p>
 * The base class sets the Thing status; a subclass should not set it itself. If the device can be reached but
 * reports an error, throw a {@link CommunicationException} from {@link #poll()}.
 * <p>
 * Connections or sessions should be created lazily in {@link #poll()} and closed in {@link #releaseConnection()}, which
 * is called after a failure and when polling stops; the next poll then reconnects.
 * <p>
 * Commands are not handled by this class. To support {@code REFRESH}, call {@link #pollNow()} from
 * {@link #handleCommand(org.openhab.core.thing.ChannelUID, org.openhab.core.types.Command)} rather than publishing
 * cached data, so that all channel updates go through {@link #updateChannels(Object)} and cannot overtake each other.
 * To read the new state back after a command, call {@link #pollAfter(Duration)}. A command that opens a connection
 * must make sure that it does not do so after {@link #dispose()}.
 * <p>
 * The base class synchronizes on the handler while it starts or stops polling and while it updates the Thing status, as
 * {@link BaseThingHandler} does. The polling methods that a subclass implements are called without this lock. Do not
 * hold it while waiting for the device, for example in a {@code synchronized} implementation of {@link #poll()}. An
 * overridden {@code updateStatus()} is called with this lock held and must not take locks of other handlers.
 *
 * @param <T> the type of data returned by a poll
 *
 * @author Christian Schreiner - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public abstract class PollingThingHandler<T> extends BaseThingHandler {

    /** Name of the configuration parameter read by the default {@link #getRefreshInterval()}, in seconds. */
    public static final String CONFIG_REFRESH_INTERVAL = "refreshInterval";

    private final Poller<T> poller;

    /**
     * Creates a handler that polls on the shared Thing handler scheduler.
     *
     * @param thing the Thing to handle
     */
    protected PollingThingHandler(Thing thing) {
        super(thing);
        this.poller = new Poller<>(this, new Delegate(), scheduler);
    }

    /**
     * Creates a handler that polls on the given scheduler. Use this if a poll may block for a long time, so that it
     * does not occupy a thread of the shared Thing handler pool.
     * <p>
     * The handler does not shut the scheduler down. The scheduler must remain usable across {@link #dispose()} and
     * {@link #initialize()}, because the framework re-initializes the same handler instance after a configuration
     * change; do not shut it down in {@link #disposePolling()}. Use a pool of
     * {@link org.openhab.core.common.ThreadPoolManager#getScheduledPool(String)}, which never needs to be shut down.
     *
     * @param thing the Thing to handle
     * @param pollingScheduler the scheduler used for polling
     */
    protected PollingThingHandler(Thing thing, ScheduledExecutorService pollingScheduler) {
        super(thing);
        this.poller = new Poller<>(this, new Delegate(), pollingScheduler);
    }

    /** For tests, which control the time of the monitor for polls that do not return. */
    PollingThingHandler(Thing thing, ScheduledExecutorService pollingScheduler, ScheduledExecutorService monitor) {
        super(thing);
        this.poller = new Poller<>(this, new Delegate(), pollingScheduler, monitor);
    }

    /**
     * Initializes the handler and starts polling. Override {@link #initializePolling()} to read the configuration or
     * to set up resources.
     */
    @Override
    public final void initialize() {
        poller.initialize();
    }

    /**
     * Stops polling and disposes the handler. Override {@link #disposePolling()} to release resources.
     * <p>
     * A poll that is still running is interrupted, and its result is discarded. This method does not wait for it to
     * finish, unless it holds the handler's monitor and ignores the interruption, so {@link #disposePolling()} may run
     * while that poll is still returning. A result that was already being published when polling stopped may still be
     * passed to {@link #updateChannels(Object)}. {@link #releaseConnection()} is called before this method returns,
     * unless a poll is still running or the connection is already being released on the polling scheduler. The polling
     * thread then releases it as soon as the poll has returned, or finishes releasing it.
     */
    @Override
    public final void dispose() {
        poller.dispose();
        disposePolling();
    }

    /**
     * Pauses polling while the bridge is not online and resumes it when the bridge is online again. A subclass that
     * overrides this method must call {@code super.bridgeStatusChanged()}.
     */
    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        poller.bridgeStatusChanged(bridgeStatusInfo);
    }

    /**
     * Requests a poll as soon as possible, for example to handle a {@code REFRESH} command. Requests that arrive while
     * a poll is pending or running are merged into a single additional poll. If the last failure was mapped to
     * {@link PollFailure#retryAfter}, the poll scheduled for that time serves the request. Has no effect while polling
     * is stopped. May be called from any thread.
     */
    protected final void pollNow() {
        poller.pollNow();
    }

    /**
     * Requests a poll that starts no earlier than the given delay from now, for example to read the state back after a
     * command when the device has had time to apply it. Polls that start before that, such as the next regular one, do
     * not satisfy the request.
     * <p>
     * Requests are merged, so that repeated commands do not lead to one poll each. If several requests are pending,
     * the first and the last one due are served in time, and those in between at the latest by the last one. Pending
     * requests are dropped when polling stops. Has no effect while polling is stopped. May be called from any thread.
     *
     * @param delay the minimum delay until the poll starts, must not be negative
     * @throws IllegalArgumentException if the delay is negative
     */
    protected final void pollAfter(Duration delay) {
        poller.pollAfter(delay);
    }

    /**
     * Called by {@link #initialize()} before polling starts, on the thread that initializes the handler. Read and
     * validate the configuration here. Must return promptly; establish connections in {@link #poll()} instead. If it
     * takes longer than the framework waits, {@link #disposePolling()} may be called while it is still running.
     *
     * @throws ConfigurationException if the configuration is invalid; the Thing goes
     *             {@code OFFLINE (CONFIGURATION_ERROR)} and polling does not start
     */
    protected void initializePolling() throws ConfigurationException {
    }

    /**
     * Called by {@link #dispose()} after polling has been stopped, on the thread that disposes the handler. Release
     * resources here that were created in {@link #initializePolling()}. A poll that ignored the interruption may still
     * be returning while this method runs, and a result that was already being published may still be passed to
     * {@link #updateChannels(Object)}.
     * <p>
     * Connections that {@link #poll()} creates are closed in {@link #releaseConnection()}. If a poll can block without
     * reacting to an interruption, for example while it reads from a socket, this method may close the connection as
     * well to make that poll return. Keep the reference to the connection then: the poll may just be opening it, and
     * only {@link #releaseConnection()} runs after that.
     */
    protected void disposePolling() {
    }

    /**
     * Returns the interval between the end of one poll and the start of the next. Called in {@link #initialize()},
     * after {@link #initializePolling()}.
     * <p>
     * The default implementation reads the configuration parameter {@value #CONFIG_REFRESH_INTERVAL} as a whole number
     * of seconds. To read a parameter with another name, return {@link #getConfiguredInterval(String)}.
     *
     * @return the refresh interval, must be positive; otherwise the Thing goes {@code OFFLINE (CONFIGURATION_ERROR)}
     * @throws ConfigurationException if the interval is missing, not a positive whole number or too large
     */
    protected Duration getRefreshInterval() throws ConfigurationException {
        return getConfiguredInterval(CONFIG_REFRESH_INTERVAL);
    }

    /**
     * Reads an interval from the configuration of the Thing.
     *
     * @param parameterName the name of a configuration parameter that contains a whole number of seconds
     * @return the interval, which is positive
     * @throws ConfigurationException if the parameter is missing, not a positive whole number or too large
     */
    protected final Duration getConfiguredInterval(String parameterName) throws ConfigurationException {
        return Poller.interval(getConfig(), parameterName);
    }

    /**
     * Returns the upper bound for the delay between retries after consecutive failures. If it is not longer than the
     * refresh interval, failed polls are retried at the refresh interval without backoff. Called once in
     * {@link #initialize()}, after {@link #getRefreshInterval()}.
     * <p>
     * The default is one minute, so that a device that was switched off is found again within about a minute after it
     * is switched on, or within the refresh interval if that is longer. Override it to return a longer delay for a
     * service with rate limits, or the refresh interval to disable the backoff.
     *
     * @return the maximum retry delay, must be positive
     * @throws ConfigurationException if the configuration that determines the delay is invalid
     */
    protected Duration getMaxRetryDelay() throws ConfigurationException {
        return Poller.DEFAULT_MAX_RETRY_DELAY;
    }

    /**
     * Returns the delay of the first poll after polling has started. Requests to poll earlier, such as a
     * {@code REFRESH} command, are served by the first poll. Called by each {@link #initialize()}; the delay is also
     * used when polling starts again because the bridge comes back online.
     * <p>
     * By default, a Thing without a bridge is polled immediately. For a Thing with a bridge, the delay is random, up
     * to a tenth of the refresh interval and at most 10 seconds, so that the Things of a bridge do not all poll at the
     * same time.
     *
     * @return the delay, must not be negative
     * @throws ConfigurationException if the configuration is invalid
     */
    protected Duration getInitialDelay() throws ConfigurationException {
        return Poller.defaultInitialDelay(getThing(), getRefreshInterval());
    }

    /**
     * Returns the minimum time between the end of a poll and the start of a poll that is requested with
     * {@link #pollNow()} or {@link #pollAfter(Duration)}. Override this method for services with a rate limit: earlier
     * requests are merged into one poll at the end of that time, or into the next regular poll if that comes first. The
     * refresh interval and the retry delay are not affected. Called by each {@link #initialize()}.
     *
     * @return the minimum time, zero by default, must not be negative
     * @throws ConfigurationException if the configuration is invalid
     */
    protected Duration getMinPollGap() throws ConfigurationException {
        return Duration.ZERO;
    }

    /**
     * Returns the time after which a poll that has not returned is reported: a warning is logged and the Thing goes
     * {@code OFFLINE (COMMUNICATION_ERROR)}. The time includes publishing the result and releasing the connection. The
     * poll is not interrupted, and no other poll starts until it has returned; a successful poll then sets the Thing
     * {@code ONLINE} again. This does not replace the timeouts in {@link #poll()}. Called by each
     * {@link #initialize()}.
     * <p>
     * If {@link #poll()} holds the monitor of the handler, for example because it is {@code synchronized}, only the
     * warning is logged until it has released the monitor.
     *
     * @return the time, 5 minutes by default, must be positive
     * @throws ConfigurationException if the configuration is invalid
     */
    protected Duration getMaxPollDuration() throws ConfigurationException {
        return Poller.DEFAULT_MAX_POLL_DURATION;
    }

    /**
     * Fetches the current data from the device or service. Called on the polling scheduler, never concurrently with
     * itself, also after the Thing has been initialized again. An implementation must therefore use timeouts: a poll
     * that never returns and ignores the interruption keeps this handler from polling again.
     * <p>
     * Status updates, starting to poll and bridge status changes synchronize on the handler. A poll that holds the
     * handler's monitor, for example a {@code synchronized} implementation, delays them until it returns;
     * {@link #dispose()} interrupts it first, but waits for it if it ignores the interruption.
     * <p>
     * The message of a thrown exception becomes the description of the Thing status, which users can see. It must not
     * contain credentials or tokens, for example in a URL; throw a {@link CommunicationException} with a message of
     * your own if the original message may contain them.
     * <p>
     * If a response cannot be parsed, throw an {@link IOException} or a {@link CommunicationException}. The exceptions
     * of many parsers, for example Gson's {@code JsonSyntaxException}, are a {@link RuntimeException} and would be
     * logged as a defect of the binding.
     *
     * @return the data to pass to {@link #updateChannels(Object)}
     * @throws IOException if the device or service cannot be reached or returns an invalid response
     * @throws TimeoutException if the device or service does not answer in time, as thrown by Jetty's
     *             {@code Request.send()}
     * @throws ExecutionException if a request failed, as thrown by Jetty's {@code Request.send()}; its cause is handled
     *             as if it had been thrown directly
     * @throws CommunicationException as {@link IOException}, with a message for the Thing status
     * @throws ConfigurationException if polling cannot succeed until the user has changed the configuration, because
     *             polling stops. If a service may reject valid credentials temporarily, throw a
     *             {@link CommunicationException} or override {@link #mapFailure(Exception)} instead
     * @throws InterruptedException if the poll was interrupted because polling stopped; after any other interruption,
     *             the poll is retried without changing the Thing status or calling {@link #releaseConnection()}
     */
    protected abstract T poll() throws IOException, TimeoutException, ExecutionException, InterruptedException;

    /**
     * Determines the Thing status and the next poll after a failure. Called on the polling scheduler with every
     * exception except {@link InterruptedException} thrown by {@link #poll()} or {@link #updateChannels(Object)},
     * unless polling was stopped. Not called for an {@link Error}.
     * <p>
     * Override this method if a failure needs another status detail than {@code COMMUNICATION_ERROR}, or if the service
     * requests a delay. Call {@code super.mapFailure()} for all other exceptions:
     *
     * <pre>{@code
     * @Override
     * protected PollFailure mapFailure(Exception cause) {
     *     if (cause instanceof RateLimitException e) {
     *         return PollFailure.retryAfter(ThingStatusDetail.COMMUNICATION_ERROR, e.getMessage(), e.getRetryAfter());
     *     }
     *     return super.mapFailure(cause);
     * }
     * }</pre>
     *
     * If this method throws an exception, it is logged like a defect and the default is used.
     *
     * @param cause the exception; if an {@link ExecutionException} was thrown, its cause
     * @return the reaction to the failure
     */
    protected PollFailure mapFailure(Exception cause) {
        return Poller.defaultFailure(cause);
    }

    /**
     * Closes the connection or session that {@link #poll()} has created, so that the next poll starts afresh. Also
     * discard cached data here that is not valid after a failure. The method is called
     * <ul>
     * <li>on the polling scheduler after a failed poll, before the Thing status is updated;</li>
     * <li>on the polling scheduler as soon as a poll has returned during which polling was stopped, whatever its
     * result;</li>
     * <li>when polling is stopped while no poll is running, by {@link #dispose()} or because the bridge is no longer
     * online, or because the scheduler does not accept tasks, then possibly on the thread that requested a poll.</li>
     * </ul>
     * It never runs concurrently with {@link #poll()}, and the next poll waits for it, also after the Thing has been
     * initialized again. It may be called more than once in a row and without a connection. Use short timeouts, because
     * {@link #dispose()} waits for it if no poll is running.
     * <p>
     * Release only what {@link #poll()} has created: if the Thing is initialized again while a poll is still
     * returning, {@link #initializePolling()} runs before this method is called for that poll. An exception or error
     * thrown by this method is logged like a defect and does not stop polling. Not called after an
     * {@link OutOfMemoryError}, unless polling was stopped.
     */
    protected void releaseConnection() {
    }

    /**
     * Publishes the data of a successful poll, typically with
     * {@link #updateState(String, org.openhab.core.types.State)}. Called on the polling scheduler before the Thing is
     * set {@code ONLINE}, only if polling was still active at that moment; it may still be running when polling is
     * stopped, also while {@link #disposePolling()} runs. If this method throws an exception or error, the poll is
     * handled as failed, and the Thing does not go or stay {@code ONLINE}.
     *
     * @param data the data returned by {@link #poll()}
     */
    protected abstract void updateChannels(T data);

    private class Delegate implements Poller.Delegate<T> {
        @Override
        public void initializePolling() throws ConfigurationException {
            PollingThingHandler.this.initializePolling();
        }

        @Override
        public Duration getRefreshInterval() throws ConfigurationException {
            return PollingThingHandler.this.getRefreshInterval();
        }

        @Override
        public Duration getMaxRetryDelay() throws ConfigurationException {
            return PollingThingHandler.this.getMaxRetryDelay();
        }

        @Override
        public Duration getInitialDelay() throws ConfigurationException {
            return PollingThingHandler.this.getInitialDelay();
        }

        @Override
        public Duration getMinPollGap() throws ConfigurationException {
            return PollingThingHandler.this.getMinPollGap();
        }

        @Override
        public Duration getMaxPollDuration() throws ConfigurationException {
            return PollingThingHandler.this.getMaxPollDuration();
        }

        @Override
        public T poll() throws IOException, TimeoutException, ExecutionException, InterruptedException {
            return PollingThingHandler.this.poll();
        }

        @Override
        public void updateChannels(T data) {
            PollingThingHandler.this.updateChannels(data);
        }

        @Override
        public void updateChildren(T data) {
            // a Thing has none
        }

        @Override
        public PollFailure mapFailure(Exception cause) {
            return PollingThingHandler.this.mapFailure(cause);
        }

        @Override
        public void releaseConnection() {
            PollingThingHandler.this.releaseConnection();
        }
    }
}
