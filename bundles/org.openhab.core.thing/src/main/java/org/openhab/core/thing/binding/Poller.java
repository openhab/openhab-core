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
import java.math.BigDecimal;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.CommunicationException;
import org.openhab.core.i18n.ConfigurationException;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implements the polling lifecycle shared by {@link PollingThingHandler} and {@link PollingBridgeHandler}.
 * <p>
 * Within a generation, polls never overlap: the next poll is scheduled only after the previous one has finished.
 * Every start or stop begins a new generation; a poll that belongs to an older generation neither publishes its result
 * nor reschedules itself. Such a poll may still be running if it does not react to interruption, while the first poll
 * of the new generation starts.
 * <p>
 * The framework calls {@link #bridgeStatusChanged(ThingStatusInfo)} asynchronously, so it may run concurrently with
 * {@link #initialize()} or {@link #dispose()}. Polling therefore only starts for the timing that is current at that
 * moment, and {@link #initialize()} checks the bridge status again after polling has started.
 *
 * @param <T> the type of data returned by a poll
 *
 * @author Christian Schreiner - Initial contribution
 */
@NonNullByDefault
final class Poller<T> {

    /** Default upper bound for the retry delay after consecutive failures, unless the refresh interval is longer. */
    static final Duration DEFAULT_MAX_RETRY_DELAY = Duration.ofMinutes(1);

    /** The polling-specific operations of the owning handler. */
    interface Delegate<T> {
        void initializePolling() throws ConfigurationException;

        Duration getRefreshInterval() throws ConfigurationException;

        Duration getMaxRetryDelay() throws ConfigurationException;

        T poll() throws IOException, TimeoutException, ExecutionException, InterruptedException;

        void updateChannels(T data);

        void onPollFailed(Exception cause);
    }

    private final Logger logger = LoggerFactory.getLogger(Poller.class);

    private final BaseThingHandler handler;
    private final Delegate<T> delegate;
    private final ScheduledExecutorService scheduler;

    private final Object lock = new Object();
    private long generation;
    private boolean active;
    private boolean running;
    private @Nullable Duration requestedDelay;
    private int consecutiveFailures;
    private Duration interval = Duration.ZERO;
    private Duration maxRetryDelay = Duration.ZERO;
    private @Nullable ScheduledFuture<?> future;
    /** The timing while the handler is initialized and configured; {@code null} otherwise. */
    private @Nullable Timing timing;
    private long timingVersion;

    /** The timing of one initialization; the version tells initializations with the same configuration apart. */
    private record Timing(long version, Duration interval, Duration maxRetryDelay) {
    }

    Poller(BaseThingHandler handler, Delegate<T> delegate, ScheduledExecutorService scheduler) {
        this.handler = handler;
        this.delegate = delegate;
        this.scheduler = scheduler;
    }

    /**
     * Implements {@link ThingHandler#initialize()}.
     */
    void initialize() {
        clearTiming();
        Duration newInterval;
        Duration newMaxRetryDelay;
        try {
            delegate.initializePolling();
            newInterval = validDelay(delegate.getRefreshInterval(), "refresh interval");
            newMaxRetryDelay = validDelay(delegate.getMaxRetryDelay(), "maximum retry delay");
        } catch (ConfigurationException e) {
            handler.updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, e.getRawMessage());
            return;
        }
        Timing newTiming = setTiming(newInterval, newMaxRetryDelay);
        if (!isBridgeOnline()) {
            handler.updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
            return;
        }
        handler.updateStatus(ThingStatus.UNKNOWN);
        start(newTiming);
        // The framework does not report a bridge status change to a Thing that is still INITIALIZING, and reports it
        // asynchronously otherwise. Check again so that a bridge that went offline meanwhile does not go unnoticed.
        if (!isBridgeOnline()) {
            stop();
            handler.updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
        }
    }

    /**
     * Converts the value of the configuration parameter {@value PollingThingHandler#CONFIG_REFRESH_INTERVAL}, a whole
     * number of seconds, into a refresh interval.
     */
    static Duration refreshInterval(@Nullable Object value) throws ConfigurationException {
        if (value instanceof Number number) {
            try {
                BigDecimal seconds = new BigDecimal(number.toString());
                if (seconds.signum() > 0) {
                    return Duration.ofSeconds(seconds.longValueExact());
                }
            } catch (ArithmeticException | NumberFormatException e) {
                // a fraction, a value beyond the range of long, or not a finite number: reported below
            }
        }
        throw new ConfigurationException("Parameter '" + PollingThingHandler.CONFIG_REFRESH_INTERVAL
                + "' must be a positive whole number of seconds: " + value);
    }

    private boolean isBridgeOnline() {
        Bridge bridge = handler.getBridge();
        return bridge == null || bridge.getStatus() == ThingStatus.ONLINE;
    }

    private static Duration validDelay(Duration duration, String name) throws ConfigurationException {
        if (duration.isZero() || duration.isNegative()) {
            throw new ConfigurationException("The " + name + " must be positive: " + duration);
        }
        try {
            duration.toNanos();
        } catch (ArithmeticException e) {
            throw new ConfigurationException("The " + name + " is too long: " + duration);
        }
        return duration;
    }

    private Timing setTiming(Duration newInterval, Duration newMaxRetryDelay) {
        synchronized (lock) {
            Timing newTiming = new Timing(++timingVersion, newInterval, newMaxRetryDelay);
            timing = newTiming;
            return newTiming;
        }
    }

    private void clearTiming() {
        synchronized (lock) {
            timing = null;
        }
    }

    private @Nullable Timing getTiming() {
        synchronized (lock) {
            return timing;
        }
    }

    /**
     * Implements the polling part of {@link ThingHandler#dispose()}.
     */
    void dispose() {
        clearTiming();
        stop();
    }

    /**
     * Implements {@link ThingHandler#bridgeStatusChanged(ThingStatusInfo)}.
     */
    void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.ONLINE) {
            Timing current = getTiming();
            if (current != null && !isActive()) {
                handler.updateStatus(ThingStatus.UNKNOWN);
                // has no effect if the handler was disposed or re-initialized meanwhile
                start(current);
            }
        } else if (bridgeStatusInfo.getStatus() == ThingStatus.OFFLINE) {
            stop();
            if (getTiming() != null) {
                handler.updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
            }
        }
    }

    /**
     * Starts polling with the given timing. The first poll runs immediately. Has no effect if already active, or if
     * the given timing is no longer the current one because the handler was disposed or re-initialized.
     */
    private void start(Timing expected) {
        synchronized (lock) {
            Timing current = timing;
            if (active || current == null || current.version() != expected.version()) {
                return;
            }
            generation++;
            active = true;
            running = false;
            requestedDelay = null;
            consecutiveFailures = 0;
            this.interval = expected.interval();
            this.maxRetryDelay = expected.maxRetryDelay();
            scheduleLocked(Duration.ZERO);
        }
    }

    /**
     * Stops polling. A poll that is running is interrupted, and its result is discarded. Returns without waiting for
     * it to finish.
     */
    private void stop() {
        ScheduledFuture<?> toCancel;
        synchronized (lock) {
            generation++;
            active = false;
            requestedDelay = null;
            toCancel = future;
            future = null;
        }
        if (toCancel != null) {
            toCancel.cancel(true);
        }
    }

    private boolean isActive() {
        synchronized (lock) {
            return active;
        }
    }

    /**
     * Requests a poll that starts no later than the given delay from now. A poll that is already scheduled earlier is
     * kept, so requests are merged. If a poll is running, the requested poll starts no later than the given delay
     * after it has finished.
     */
    void pollNow(Duration delay) {
        if (delay.isNegative()) {
            throw new IllegalArgumentException("The delay must not be negative: " + delay);
        }
        synchronized (lock) {
            if (!active) {
                return;
            }
            if (running) {
                Duration requested = requestedDelay;
                if (requested == null || delay.compareTo(requested) < 0) {
                    requestedDelay = delay;
                }
                return;
            }
            ScheduledFuture<?> pending = future;
            if (pending != null && pending.getDelay(TimeUnit.NANOSECONDS) <= delay.toNanos()) {
                return;
            }
            if (pending != null) {
                pending.cancel(false);
            }
            scheduleLocked(delay);
        }
    }

    private void scheduleLocked(Duration delay) {
        long scheduledGeneration = generation;
        try {
            future = scheduler.schedule(() -> run(scheduledGeneration), delay.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            // the scheduler is shutting down, which only happens when the framework or the binding stops
            logger.debug("Polling of {} stopped, the scheduler does not accept tasks", handler.getThing().getUID());
            active = false;
            future = null;
        }
    }

    private boolean isCurrent(long pollGeneration) {
        synchronized (lock) {
            return active && pollGeneration == generation;
        }
    }

    /**
     * Returns whether the outcome of a poll may be published. Besides the generation, this checks whether the Thing is
     * going away: the framework sets it {@code UNINITIALIZED} before it calls {@code dispose()}, and {@code REMOVING}
     * or {@code REMOVED} while it is being removed. An initialized handler sees {@code UNINITIALIZED} only in that
     * window, because the framework sets {@code INITIALIZING} before it calls {@code initialize()}. The check narrows
     * these windows but cannot close them, as the framework sets the status on its own thread; the same applies to a
     * bridge that goes offline while a poll is finishing. Holding a lock across the status update would risk a
     * deadlock with the framework, which calls {@code dispose()} and {@code bridgeStatusChanged()} under its own lock.
     * <p>
     * {@code REMOVING} does not prevent publishing: if the handler was initialized after the removal had started, the
     * framework waits for it to report {@code ONLINE} before it asks the handler to complete the removal.
     */
    private boolean mayPublish(long pollGeneration) {
        if (!isCurrent(pollGeneration)) {
            return false;
        }
        ThingStatus status = handler.getThing().getStatus();
        return status != ThingStatus.UNINITIALIZED && status != ThingStatus.REMOVED;
    }

    private void run(long pollGeneration) {
        synchronized (lock) {
            if (!active || pollGeneration != generation) {
                return;
            }
            running = true;
        }

        Duration nextDelay = null;
        try {
            nextDelay = pollOnce(pollGeneration);
        } finally {
            // Clearing the flag and scheduling the next poll in one step ensures that a pollNow() in between is
            // neither lost nor scheduled twice.
            synchronized (lock) {
                // a poll of an older generation must not touch the state of a poll started after re-initialization
                if (pollGeneration == generation) {
                    running = false;
                    if (active && nextDelay != null) {
                        Duration requested = requestedDelay;
                        requestedDelay = null;
                        scheduleLocked(requested != null && requested.compareTo(nextDelay) < 0 ? requested : nextDelay);
                    }
                }
            }
        }
    }

    /**
     * Polls once and publishes the outcome if the poll still belongs to the current generation.
     *
     * @return the delay until the next poll, or {@code null} if polling must not continue
     */
    private @Nullable Duration pollOnce(long pollGeneration) {
        T data;
        try {
            data = delegate.poll();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (isCurrent(pollGeneration)) {
                // not interrupted by stop(), which starts a new generation first; retry unless the scheduler stops
                logger.debug("Poll of {} was interrupted", handler.getThing().getUID());
                return retryDelay();
            }
            return null;
        } catch (IOException | CommunicationException | TimeoutException | ExecutionException e) {
            if (mayPublish(pollGeneration)) {
                notifyFailure(e);
                String description = describe(e);
                logger.debug("Poll of {} failed: {}", handler.getThing().getUID(), description);
                handler.updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, description);
                return retryDelay();
            }
            return null;
        } catch (ConfigurationException e) {
            if (mayPublish(pollGeneration)) {
                notifyFailure(e);
                handler.updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, e.getRawMessage());
                synchronized (lock) {
                    if (pollGeneration == generation) {
                        // as after a configuration error in initialize(): a bridge status change does not restart
                        timing = null;
                        active = false;
                        future = null;
                    }
                }
            }
            return null;
        } catch (RuntimeException e) {
            if (mayPublish(pollGeneration)) {
                if (isFirstFailure()) {
                    logger.warn("Unexpected error while polling {}", handler.getThing().getUID(), e);
                } else {
                    // logged with its stack trace on the first failure; do not repeat it on every retry
                    logger.debug("Unexpected error while polling {} again: {}", handler.getThing().getUID(),
                            describe(e));
                }
                notifyFailure(e);
                handler.updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, describe(e));
                return retryDelay();
            }
            return null;
        }

        if (!mayPublish(pollGeneration)) {
            return null;
        }
        Duration nextDelay;
        synchronized (lock) {
            consecutiveFailures = 0;
            nextDelay = interval;
        }
        if (handler.getThing().getStatus() != ThingStatus.ONLINE) {
            handler.updateStatus(ThingStatus.ONLINE);
        }
        try {
            delegate.updateChannels(data);
        } catch (RuntimeException e) {
            logger.warn("Unexpected error while updating the channels of {}", handler.getThing().getUID(), e);
        }
        return nextDelay;
    }

    private boolean isFirstFailure() {
        synchronized (lock) {
            return consecutiveFailures == 0;
        }
    }

    private void notifyFailure(Exception cause) {
        try {
            delegate.onPollFailed(cause);
        } catch (RuntimeException e) {
            logger.warn("Unexpected error while handling a failed poll of {}", handler.getThing().getUID(), e);
        }
    }

    private Duration retryDelay() {
        synchronized (lock) {
            consecutiveFailures++;
            Duration cap = interval.compareTo(maxRetryDelay) > 0 ? interval : maxRetryDelay;
            Duration delay = interval;
            for (int i = 1; i < consecutiveFailures && delay.compareTo(cap) < 0; i++) {
                delay = delay.multipliedBy(2);
            }
            return delay.compareTo(cap) > 0 ? cap : delay;
        }
    }

    private static @Nullable String describe(Throwable e) {
        if (e instanceof ExecutionException && e.getCause() instanceof Throwable cause) {
            // the wrapper's message only repeats the cause, for example "java.net.ConnectException: ..."
            return describe(cause);
        }
        if (e instanceof CommunicationException ce) {
            return ce.getRawMessage();
        }
        String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }
}
