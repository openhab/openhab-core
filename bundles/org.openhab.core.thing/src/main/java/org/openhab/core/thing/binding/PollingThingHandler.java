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
 *         return WeatherData.parse(httpClient.GET(url).getContentAsString());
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
 * <li>{@code UNKNOWN} after initialization, until the first poll has finished.</li>
 * <li>{@code ONLINE} after each successful poll, before {@link #updateChannels(Object)} is called.</li>
 * <li>{@code OFFLINE (COMMUNICATION_ERROR)} if {@link #poll()} throws an {@link IOException}, a
 * {@link CommunicationException}, a {@link TimeoutException} or an {@link ExecutionException}. Polling continues with a
 * delay that starts at the refresh interval and doubles after each consecutive failure, up to the larger of the refresh
 * interval and {@link #getMaxRetryDelay()}.</li>
 * <li>{@code OFFLINE (CONFIGURATION_ERROR)} if {@link #initializePolling()}, {@link #getRefreshInterval()},
 * {@link #getMaxRetryDelay()} or {@link #poll()} throws a {@link ConfigurationException}, or if the interval or the
 * maximum retry delay is not positive. Polling stops until the Thing is initialized again, for example after a
 * configuration change. Any other exception thrown by the first three methods also prevents polling and is passed on to
 * the framework, which sets a Thing that is {@code INITIALIZING} to
 * {@code UNINITIALIZED (HANDLER_INITIALIZING_ERROR)}. If the Thing was already initialized, for example when its
 * configuration is changed, it goes {@code OFFLINE (CONFIGURATION_ERROR)}.</li>
 * <li>{@code OFFLINE (BRIDGE_OFFLINE)} while the bridge is not online or does not exist. Polling resumes when the
 * bridge comes back online.</li>
 * </ul>
 * In unit tests with a mocked {@link ThingHandlerCallback}, either let the callback apply status updates to the Thing,
 * or set the Thing {@code INITIALIZING} before calling {@link #initialize()} as the framework does. Results are not
 * published and bridge status changes are ignored once the Thing is {@code UNINITIALIZED} or {@code REMOVED}, because
 * that means it is being disposed or removed; a result that is already being published is not withdrawn.
 * <p>
 * Any other exception thrown by {@link #poll()} is treated as a defect: it is logged as a warning with its stack trace,
 * the Thing goes {@code OFFLINE (COMMUNICATION_ERROR)} and polling continues as after a communication failure. Further
 * defects are logged only at debug level until a poll has succeeded or the Thing is initialized again. The same applies
 * to an {@link Error} such as {@link NoClassDefFoundError} thrown by {@link #poll()}, except that
 * {@link #onPollFailed(Exception)} is not called for it. An {@link OutOfMemoryError} is passed on to the scheduler
 * instead and does not change the status; polling continues.
 * <p>
 * The base class sets the Thing status; a subclass should not set it itself. If the device can be reached but
 * reports an error, throw a {@link CommunicationException} from {@link #poll()}. An {@code OFFLINE} status set in
 * {@link #updateChannels(Object)} would be overwritten by the next successful poll.
 * <p>
 * Connections or sessions that must be re-established after a failure should be created lazily in {@link #poll()}
 * and discarded when a poll fails; the next poll then reconnects.
 * <p>
 * Commands are not handled by this class. To support {@code REFRESH}, call {@link #pollNow()} from
 * {@link #handleCommand(org.openhab.core.thing.ChannelUID, org.openhab.core.types.Command)} rather than publishing
 * cached data, so that all channel updates go through {@link #updateChannels(Object)} and cannot overtake each other.
 * <p>
 * To release a connection or discard cached data after a failure, override {@link #onPollFailed(Exception)}.
 * <p>
 * The base class synchronizes on the handler while it starts or stops polling and while it updates the Thing status, as
 * {@link BaseThingHandler} does. The polling methods that a subclass implements are called without this lock. Do not
 * hold it while waiting for the device, for example in a {@code synchronized} implementation of {@link #poll()}. An
 * overridden {@code updateStatus()} is called with this lock held and must not take locks of other handlers.
 *
 * @param <T> the type of data returned by a poll
 *
 * @author Christian Schreiner - Initial contribution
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
     * change; do not shut it down in {@link #disposePolling()}.
     *
     * @param thing the Thing to handle
     * @param pollingScheduler the scheduler used for polling
     */
    protected PollingThingHandler(Thing thing, ScheduledExecutorService pollingScheduler) {
        super(thing);
        this.poller = new Poller<>(this, new Delegate(), pollingScheduler);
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
     * passed to {@link #updateChannels(Object)}.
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
     * Requests a poll as soon as possible, for example to handle a {@code REFRESH} command. Requests that arrive
     * while a poll is pending or running are merged into a single additional poll. Has no effect while polling is
     * stopped. May be called from any thread.
     */
    protected final void pollNow() {
        poller.pollNow(Duration.ZERO);
    }

    /**
     * Requests a poll that starts no later than the given delay from now, for example to collect several changes
     * into one poll. A poll that is already scheduled earlier is kept, so repeated requests are merged. If a poll is
     * running, the requested poll starts no later than the given delay after it has finished. Has no effect while
     * polling is stopped. May be called from any thread.
     *
     * @param delay the maximum delay until the poll starts, must not be negative
     * @throws IllegalArgumentException if the delay is negative
     */
    protected final void pollNow(Duration delay) {
        poller.pollNow(delay);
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
     * resources here. A poll that ignored the interruption may still be returning while this method runs, and a result
     * that was already being published may still be passed to {@link #updateChannels(Object)}. If {@link #poll()}
     * creates connections, make sure that such a late poll does not leave a new one open.
     */
    protected void disposePolling() {
    }

    /**
     * Returns the interval between the end of one poll and the start of the next. Called once in {@link #initialize()},
     * after {@link #initializePolling()}.
     * <p>
     * The default implementation reads the configuration parameter {@value #CONFIG_REFRESH_INTERVAL} as a whole number
     * of seconds.
     *
     * @return the refresh interval, must be positive; otherwise the Thing goes {@code OFFLINE (CONFIGURATION_ERROR)}
     * @throws ConfigurationException if the interval is missing, not a positive whole number or too large
     */
    protected Duration getRefreshInterval() throws ConfigurationException {
        return Poller.refreshInterval(getConfig().get(CONFIG_REFRESH_INTERVAL));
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
     *
     * @return the data to pass to {@link #updateChannels(Object)}
     * @throws IOException if the device or service cannot be reached or returns an invalid response
     * @throws TimeoutException if the device or service does not answer in time, as thrown by Jetty's
     *             {@code Request.send()}
     * @throws ExecutionException if a request failed, as thrown by Jetty's {@code Request.send()}; the message of its
     *             cause becomes the status description
     * @throws CommunicationException as {@link IOException}, with a message for the Thing status
     * @throws ConfigurationException if the device or service reports that the configuration is invalid, for example
     *             on rejected credentials
     * @throws InterruptedException if the poll was interrupted because polling stopped; after any other interruption,
     *             the poll is retried without changing the Thing status or calling {@link #onPollFailed(Exception)}
     */
    protected abstract T poll() throws IOException, TimeoutException, ExecutionException, InterruptedException;

    /**
     * Called on the polling scheduler when a poll has failed, before the Thing status is updated. Release a connection
     * or discard cached data here, so that the next poll starts afresh. Not called if polling had already been stopped
     * when the poll failed; it may still be running when polling is stopped, also while {@link #disposePolling()}
     * runs. An exception or error thrown by this method is logged like a defect in {@link #poll()} and does not stop
     * polling.
     *
     * @param cause the exception thrown by {@link #poll()}
     */
    protected void onPollFailed(Exception cause) {
    }

    /**
     * Publishes the data of a successful poll, typically with
     * {@link #updateState(String, org.openhab.core.types.State)}.
     * Called on the polling scheduler after the Thing has been set {@code ONLINE}, only if polling was still active at
     * that moment; it may still be running when polling is stopped, also while {@link #disposePolling()} runs. An
     * exception or error thrown by this method is logged like a defect in {@link #poll()}; the Thing stays
     * {@code ONLINE} and polling continues.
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
        public T poll() throws IOException, TimeoutException, ExecutionException, InterruptedException {
            return PollingThingHandler.this.poll();
        }

        @Override
        public void updateChannels(T data) {
            PollingThingHandler.this.updateChannels(data);
        }

        @Override
        public void onPollFailed(Exception cause) {
            PollingThingHandler.this.onPollFailed(cause);
        }
    }
}
