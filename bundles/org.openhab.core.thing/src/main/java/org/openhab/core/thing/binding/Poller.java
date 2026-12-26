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
import java.util.EnumSet;
import java.util.Set;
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
import org.openhab.core.thing.util.ThingHandlerHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implements the polling lifecycle shared by {@link PollingThingHandler} and {@link PollingBridgeHandler}.
 * <p>
 * Polls never overlap: the next poll is scheduled only after the previous one has finished. Every start or stop
 * begins a new generation; a poll that belongs to an older generation does not reschedule itself and does not start
 * publishing its result. Publishing that had already started when the generation changed is not withdrawn. If such a
 * poll ignores the interruption and is still running, the first poll of the new generation waits until it has
 * returned.
 * <p>
 * The framework calls {@link #bridgeStatusChanged(ThingStatusInfo)} asynchronously, possibly out of order and
 * concurrently with {@link #initialize()} or {@link #dispose()}. Starting and stopping, and the status updates of
 * polls, are therefore serialized, and the bridge status is read when it is acted upon rather than taken from the
 * notification. The methods of the {@link Delegate} are called without a lock, because the binding may take its own
 * locks there, for example those of the bridge.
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

    /**
     * Serializes starting and stopping in {@link #initialize()}, {@link #dispose()} and
     * {@link #bridgeStatusChanged(ThingStatusInfo)} with the status updates of polls. This is the handler itself, whose
     * monitor {@link BaseThingHandler} holds while it updates the status or the Thing. With a separate lock, a binding
     * method synchronized on the handler that calls {@code dispose()} or {@code super.bridgeStatusChanged()} could
     * deadlock with a poll updating the status.
     */
    private final Object lifecycleLock;
    /** Guards the polling state; never held while calling the handler or the binding. */
    private final Object lock = new Object();
    private long generation;
    private boolean active;
    /** Whether a poll of the current generation is running. */
    private boolean running;
    /** Whether any poll is running, possibly one of an older generation that ignored the interruption. */
    private boolean inFlight;
    private @Nullable Duration requestedDelay;
    private int consecutiveFailures;
    private Duration interval = Duration.ZERO;
    private Duration maxRetryDelay = Duration.ZERO;
    private @Nullable ScheduledFuture<?> future;
    /** Identifies the task that was scheduled last; an earlier one does not poll, even if cancelling it failed. */
    private long latestTask;
    /** The timing while the handler is initialized and configured; {@code null} otherwise. */
    private @Nullable Timing timing;
    /**
     * Identifies the latest call of {@link #reset()}. An {@link #initialize()} has no effect if there has been a newer
     * call when its hooks have returned.
     */
    private long lifecycleVersion;
    /** Whether {@code ONLINE} has been reported since polling was started. */
    private boolean onlineReported;
    /** The operations that have failed with a logged defect and have not succeeded since. */
    private final Set<Operation> loggedDefects = EnumSet.noneOf(Operation.class);

    private record Timing(Duration interval, Duration maxRetryDelay) {
    }

    /** The outcome of a poll, which determines the delay until the next one. */
    private enum Outcome {
        SUCCESS,
        FAILURE,
        /** Not published, because polling was stopped or the Thing is going away. */
        DISCARDED
    }

    /** The operations of the binding that are called while polling. */
    private enum Operation {
        POLL("polling"),
        UPDATE_CHANNELS("updating the channels of"),
        ON_POLL_FAILED("handling a failed poll of");

        private final String description;

        Operation(String description) {
            this.description = description;
        }
    }

    Poller(BaseThingHandler handler, Delegate<T> delegate, ScheduledExecutorService scheduler) {
        this.handler = handler;
        this.lifecycleLock = handler;
        this.delegate = delegate;
        this.scheduler = scheduler;
    }

    /**
     * Implements {@link ThingHandler#initialize()}.
     */
    void initialize() {
        long version = reset();
        Timing newTiming;
        try {
            delegate.initializePolling();
            newTiming = new Timing(validDelay(delegate.getRefreshInterval(), "refresh interval"),
                    validDelay(delegate.getMaxRetryDelay(), "maximum retry delay"));
        } catch (ConfigurationException e) {
            initializationFailed(version, e.getRawMessage());
            return;
        } catch (RuntimeException | Error e) {
            synchronized (lifecycleLock) {
                // If the Thing is INITIALIZING, the framework sets the status when it catches the exception. A bridge
                // must not be OFFLINE before that, because the framework would then initialize its children. If the
                // Thing was already initialized, it would keep its previous status, for example ONLINE.
                if (ThingHandlerHelper.isHandlerInitialized(handler)) {
                    initializationFailed(version, describe(e));
                }
            }
            throw e;
        }
        synchronized (lifecycleLock) {
            synchronized (lock) {
                if (version != lifecycleVersion) {
                    // disposed or initialized again meanwhile
                    return;
                }
                timing = newTiming;
            }
            reconcileBridgeLocked();
        }
    }

    private void initializationFailed(long version, @Nullable String description) {
        synchronized (lifecycleLock) {
            synchronized (lock) {
                if (version != lifecycleVersion) {
                    return;
                }
            }
            handler.updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, description);
        }
    }

    /**
     * Stops polling and forgets the timing, so that only a later {@link #initialize()} can start polling again.
     *
     * @return the version that identifies the calling {@code initialize()} or {@code dispose()}
     */
    private long reset() {
        long version;
        ScheduledFuture<?> toCancel;
        // in one step, so that nothing can start between clearing the timing and stopping
        synchronized (lock) {
            timing = null;
            version = ++lifecycleVersion;
            loggedDefects.clear();
            toCancel = stopLocked();
        }
        interrupt(toCancel);
        return version;
    }

    /**
     * Starts or stops polling according to the current bridge status. Called with {@link #lifecycleLock} held. Has no
     * effect while the handler is not configured, that is, disposed or stopped by a configuration error.
     * <p>
     * The framework does not report a bridge status change to a Thing that is still {@code INITIALIZING}. A change
     * that happens before this method has updated the Thing status may therefore never be reported, so the bridge
     * status is read again afterwards until it is stable.
     */
    private void reconcileBridgeLocked() {
        while (isConfigured()) {
            boolean bridgeOnline = isBridgeOnline();
            if (!bridgeOnline) {
                stop();
                handler.updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
            } else if (!isActive()) {
                handler.updateStatus(ThingStatus.UNKNOWN);
                start();
            }
            if (!isConfigured() || isBridgeOnline() == bridgeOnline) {
                return;
            }
        }
    }

    /**
     * Converts the value of the configuration parameter {@value PollingThingHandler#CONFIG_REFRESH_INTERVAL}, a whole
     * number of seconds, into a refresh interval. The value is a string if it comes from an environment variable.
     */
    static Duration refreshInterval(@Nullable Object value) throws ConfigurationException {
        if (value instanceof Number || value instanceof String) {
            try {
                BigDecimal seconds = new BigDecimal(value.toString());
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

    /** Returns whether the bridge is online, or the Thing has none. A bridge that does not exist is not online. */
    private boolean isBridgeOnline() {
        if (handler.getThing().getBridgeUID() == null) {
            return true;
        }
        Bridge bridge = handler.getBridge();
        return bridge != null && bridge.getStatus() == ThingStatus.ONLINE;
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

    private boolean isConfigured() {
        synchronized (lock) {
            return timing != null;
        }
    }

    /**
     * Implements the polling part of {@link ThingHandler#dispose()}.
     */
    void dispose() {
        // Stop before taking the handler's monitor: a poll that holds it, for example a synchronized poll(), is then
        // interrupted instead of making dispose() wait for it. An initialize() or bridge status change that is in
        // progress cannot start polling any more.
        reset();
        synchronized (lifecycleLock) {
            // A status update that was in progress has finished. Stop again in case a thread that held the monitor has
            // called initialize() meanwhile: polling is always stopped when dispose() returns.
            reset();
        }
    }

    /**
     * Implements {@link ThingHandler#bridgeStatusChanged(ThingStatusInfo)}.
     */
    void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        // The notification may arrive late or out of order, so act on the bridge status as it is now.
        synchronized (lifecycleLock) {
            if (!isGoingAway()) {
                reconcileBridgeLocked();
            }
        }
    }

    /**
     * Starts polling. The first poll runs immediately. Has no effect if already active, or if the handler has been
     * disposed meanwhile.
     */
    private void start() {
        synchronized (lock) {
            Timing current = timing;
            if (active || current == null) {
                return;
            }
            generation++;
            active = true;
            running = false;
            requestedDelay = null;
            consecutiveFailures = 0;
            onlineReported = false;
            interval = current.interval();
            maxRetryDelay = current.maxRetryDelay();
            scheduleLocked(Duration.ZERO);
        }
    }

    /**
     * Stops polling. A poll that is running is interrupted, and its result is discarded unless it is already being
     * published. Returns without waiting for it to finish.
     */
    private void stop() {
        ScheduledFuture<?> toCancel;
        synchronized (lock) {
            toCancel = stopLocked();
        }
        interrupt(toCancel);
    }

    private @Nullable ScheduledFuture<?> stopLocked() {
        generation++;
        latestTask++;
        active = false;
        requestedDelay = null;
        ScheduledFuture<?> toCancel = future;
        future = null;
        return toCancel;
    }

    private static void interrupt(@Nullable ScheduledFuture<?> task) {
        if (task != null) {
            task.cancel(true);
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
            if (pending != null && pending.getDelay(TimeUnit.NANOSECONDS) <= TimeUnit.NANOSECONDS.convert(delay)) {
                return;
            }
            if (pending != null) {
                pending.cancel(false);
            }
            scheduleLocked(delay);
        }
    }

    private void scheduleLocked(Duration delay) {
        long task = ++latestTask;
        try {
            future = scheduler.schedule(() -> run(task), TimeUnit.NANOSECONDS.convert(delay), TimeUnit.NANOSECONDS);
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
     * Returns whether a poll may update the Thing status. Called with {@link #lifecycleLock} held. Besides the
     * generation, this checks whether the Thing is going away: the framework sets it {@code UNINITIALIZED} before it
     * calls {@code dispose()}, and {@code REMOVED} when it has been removed.
     * <p>
     * The lock is required for the status as well: {@link BaseThingHandler#updateThing(org.openhab.core.thing.Thing)}
     * holds it from replacing the Thing until the framework has copied the status to the new one, which is
     * {@code UNINITIALIZED} until then.
     * <p>
     * The framework acts on a status update asynchronously and does not call a handler or wait for the lock of the
     * Thing meanwhile, so the update cannot deadlock. A status that the framework sets on its own thread before it
     * calls {@code dispose()} can still race with a poll that is finishing. {@code dispose()} stops polling before it
     * takes the lock, which may interrupt a poll while it updates the status.
     * <p>
     * {@code REMOVING} does not prevent publishing: if the handler was initialized after the removal had started, the
     * framework waits for it to report {@code ONLINE} before it asks the handler to complete the removal.
     */
    private boolean mayUpdateStatusLocked(long pollGeneration) {
        return isCurrent(pollGeneration) && !isGoingAway();
    }

    private boolean isGoingAway() {
        ThingStatus status = handler.getThing().getStatus();
        return status == ThingStatus.UNINITIALIZED || status == ThingStatus.REMOVED;
    }

    private void run(long task) {
        long pollGeneration;
        boolean deferred;
        synchronized (lock) {
            if (!active || task != latestTask) {
                return;
            }
            pollGeneration = generation;
            deferred = inFlight;
            if (deferred) {
                // A poll of an older generation that ignored the interruption is still running. Poll as soon as it has
                // returned instead of polling concurrently.
                requestedDelay = Duration.ZERO;
            } else {
                running = true;
                inFlight = true;
            }
        }
        if (deferred) {
            logger.info("Polling of {} continues when the previous poll, which was interrupted, has returned",
                    handler.getThing().getUID());
            return;
        }

        // remains if something escapes, for example an OutOfMemoryError; the scheduler reports it
        Outcome outcome = Outcome.FAILURE;
        try {
            outcome = pollOnce(pollGeneration);
        } finally {
            // Clearing the flag and scheduling the next poll in one step ensures that a pollNow() in between is
            // neither lost nor scheduled twice.
            synchronized (lock) {
                inFlight = false;
                if (pollGeneration == generation) {
                    running = false;
                    // Whatever the outcome, polling goes on until stop() or a configuration error ends it.
                    if (active) {
                        Duration nextDelay = nextDelayLocked(outcome);
                        Duration requested = requestedDelay;
                        requestedDelay = null;
                        scheduleLocked(requested != null && requested.compareTo(nextDelay) < 0 ? requested : nextDelay);
                    }
                } else if (active && !running && requestedDelay instanceof Duration requested) {
                    // the current generation deferred its poll until this older poll had returned
                    requestedDelay = null;
                    scheduleLocked(requested);
                }
            }
        }
    }

    /**
     * Returns the delay until the next poll and counts consecutive failures.
     */
    private Duration nextDelayLocked(Outcome outcome) {
        if (outcome == Outcome.DISCARDED) {
            return interval;
        }
        if (outcome == Outcome.SUCCESS) {
            consecutiveFailures = 0;
            return interval;
        }
        consecutiveFailures++;
        Duration cap = interval.compareTo(maxRetryDelay) > 0 ? interval : maxRetryDelay;
        Duration delay = interval;
        for (int i = 1; i < consecutiveFailures && delay.compareTo(cap) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(cap) > 0 ? cap : delay;
    }

    /**
     * Polls once and publishes the outcome if the poll still belongs to the current generation.
     */
    private Outcome pollOnce(long pollGeneration) {
        T data;
        try {
            data = delegate.poll();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (isCurrent(pollGeneration)) {
                // not interrupted by stop(), which starts a new generation first; retry unless the scheduler stops
                logger.debug("Poll of {} was interrupted", handler.getThing().getUID());
            }
            return Outcome.FAILURE;
        } catch (IOException | CommunicationException | TimeoutException | ExecutionException e) {
            return failed(pollGeneration, e, ThingStatusDetail.COMMUNICATION_ERROR, describe(e));
        } catch (ConfigurationException e) {
            return failed(pollGeneration, e, ThingStatusDetail.CONFIGURATION_ERROR, e.getRawMessage());
        } catch (OutOfMemoryError e) {
            // do as little as possible; run() schedules the next poll and the scheduler reports the error
            throw e;
        } catch (RuntimeException | Error e) {
            // a defect of the binding, or for example a NoClassDefFoundError
            if (isCurrent(pollGeneration)) {
                logDefect(Operation.POLL, e);
            }
            return failed(pollGeneration, e, ThingStatusDetail.COMMUNICATION_ERROR, describe(e));
        }
        succeeded(Operation.POLL);

        synchronized (lifecycleLock) {
            if (!mayUpdateStatusLocked(pollGeneration)) {
                return Outcome.DISCARDED;
            }
            reportOnlineLocked();
        }
        // the status update runs framework code, and dispose() may have run since
        if (!isCurrent(pollGeneration)) {
            return Outcome.DISCARDED;
        }
        callBinding(Operation.UPDATE_CHANNELS, () -> delegate.updateChannels(data));
        return Outcome.SUCCESS;
    }

    /**
     * Sets the Thing {@code ONLINE} unless it already is. While the Thing is {@code REMOVING}, the framework keeps that
     * status and calls {@code handleRemoval()} each time {@code ONLINE} is reported, so report it only once then.
     */
    private void reportOnlineLocked() {
        ThingStatus status = handler.getThing().getStatus();
        boolean report;
        synchronized (lock) {
            report = status != ThingStatus.ONLINE && !(status == ThingStatus.REMOVING && onlineReported);
            onlineReported = true;
        }
        if (report) {
            handler.updateStatus(ThingStatus.ONLINE);
        }
    }

    /**
     * Informs the binding about a failed poll and updates the Thing status. A configuration error stops polling.
     */
    private Outcome failed(long pollGeneration, Throwable cause, ThingStatusDetail detail,
            @Nullable String description) {
        if (!isCurrent(pollGeneration)) {
            return Outcome.DISCARDED;
        }
        if (cause instanceof Exception exception) {
            callBinding(Operation.ON_POLL_FAILED, () -> delegate.onPollFailed(exception));
        }
        synchronized (lifecycleLock) {
            // the hook runs binding code; polling may have been stopped meanwhile
            if (!mayUpdateStatusLocked(pollGeneration)) {
                return Outcome.DISCARDED;
            }
            if (detail == ThingStatusDetail.CONFIGURATION_ERROR) {
                // as after a configuration error in initialize(): a bridge status change does not restart polling
                synchronized (lock) {
                    timing = null;
                    active = false;
                    future = null;
                }
            }
            logger.debug("Poll of {} failed: {}", handler.getThing().getUID(), description);
            handler.updateStatus(detail, description);
        }
        return Outcome.FAILURE;
    }

    /**
     * Calls a hook of the binding, whose defects are logged and do not affect polling.
     */
    private void callBinding(Operation operation, Runnable hook) {
        try {
            hook.run();
            succeeded(operation);
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (RuntimeException | Error e) {
            logDefect(operation, e);
        }
    }

    /**
     * Logs a defect of the binding with its stack trace, but not again until the operation has succeeded, because it
     * would be repeated with every poll.
     */
    private void logDefect(Operation operation, Throwable e) {
        boolean first;
        synchronized (lock) {
            first = loggedDefects.add(operation);
        }
        if (first) {
            logger.warn("Unexpected error while {} {}", operation.description, handler.getThing().getUID(), e);
        } else {
            logger.debug("Unexpected error while {} {} again: {}", operation.description, handler.getThing().getUID(),
                    describe(e));
        }
    }

    private void succeeded(Operation operation) {
        synchronized (lock) {
            loggedDefects.remove(operation);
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
