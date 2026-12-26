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
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.CommunicationException;
import org.openhab.core.i18n.ConfigurationException;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Thing;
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
 * begins a new run; a poll that belongs to an older run does not reschedule itself and does not start
 * publishing its result. Publishing that had already started when the run ended is not withdrawn. If such a
 * poll ignores the interruption and is still running, the first poll of the new run waits until it has
 * returned and its connection has been released.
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

    static final Duration DEFAULT_MAX_POLL_DURATION = Duration.ofMinutes(5);

    private static final Duration MAX_INITIAL_SPREAD = Duration.ofSeconds(10);

    /**
     * A pool of its own, because the status update waits if a poll that does not return holds the handler's monitor.
     */
    private static final String MONITOR_POOL_NAME = "pollingMonitor";

    /** The polling-specific operations of the owning handler. */
    interface Delegate<T> {
        void initializePolling() throws ConfigurationException;

        Duration getRefreshInterval() throws ConfigurationException;

        Duration getMaxRetryDelay() throws ConfigurationException;

        T poll() throws IOException, TimeoutException, ExecutionException, InterruptedException;

        void updateChannels(T data);

        Duration getInitialDelay() throws ConfigurationException;

        Duration getMinPollGap() throws ConfigurationException;

        Duration getMaxPollDuration() throws ConfigurationException;

        void updateChildren(T data);

        PollFailure mapFailure(Exception cause);

        void releaseConnection();
    }

    private final Logger logger = LoggerFactory.getLogger(Poller.class);

    private final BaseThingHandler handler;
    private final Delegate<T> delegate;
    private final ScheduledExecutorService scheduler;
    /** Runs the checks for polls that do not return, which may occupy all threads of {@link #scheduler}. */
    private final ScheduledExecutorService monitor;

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
    /** The current polling run; {@code null} while polling is stopped. */
    private @Nullable Run currentRun;
    /**
     * The poll that is running, possibly one of an older run that ignored the interruption, or the release of the
     * connection after polling was stopped. No other poll starts meanwhile.
     */
    private @Nullable Activity activity;
    /** Why the scheduler has not accepted a poll, if that has not been reported yet. */
    private @Nullable Throwable rejection;
    /** The timing while the handler is initialized and configured; {@code null} otherwise. */
    private @Nullable Timing timing;
    /**
     * Identifies the latest call of {@link #reset()}. An {@link #initialize()} has no effect if there has been a newer
     * call when its hooks have returned.
     */
    private long lifecycleVersion;
    /** The operations that have failed with a logged defect and have not succeeded since. */
    private final Set<Operation> loggedDefects = EnumSet.noneOf(Operation.class);
    /** Whether an overdue activity has been logged as a warning since one last finished in time. */
    private boolean overdueLogged;
    /** Whether a thread shortage of the scheduler has been logged as a warning since it last accepted a task. */
    private boolean threadShortageLogged;

    private record Timing(Duration interval, Duration maxRetryDelay, Duration initialDelay, Duration minPollGap,
            Duration maxPollDuration) {
    }

    /**
     * Polling from its start until it is stopped, for example by {@code dispose()} or a bridge that goes offline. A
     * poll publishes its result only while its run is the current one. All members are used with {@link #lock} held.
     */
    private final class Run {
        final Timing timing;
        /** The poll that was scheduled last; an earlier one does not run, even if cancelling it failed. */
        @Nullable
        ScheduledPoll next;
        boolean polling;
        /** Whether to poll again when the current activity has finished. */
        boolean pollRequested;
        /** The requests of {@code pollAfter()} that are due first and last; the latter only if there are two. */
        @Nullable
        DelayedRequest firstRequest;
        @Nullable
        DelayedRequest lastRequest;
        int consecutiveFailures;
        /** Whether {@code ONLINE} has been reported. */
        boolean onlineReported;

        Run(Timing timing) {
            this.timing = timing;
        }

        void schedule(Duration delay, Duration slack) {
            next = new ScheduledPoll(this, delay, slack);
        }

        void requestPoll() {
            ScheduledPoll scheduled = next;
            if (polling) {
                pollRequested = true;
            } else if (scheduled != null) {
                scheduled.bringForward();
            }
        }

        void requestPollAfter(long nanos) {
            DelayedRequest first = firstRequest;
            DelayedRequest last = lastRequest;
            if (first == null) {
                firstRequest = new DelayedRequest(this, nanos);
            } else if (nanos < first.remainingNanos()) {
                if (last == null) {
                    lastRequest = first;
                } else {
                    first.cancel();
                }
                firstRequest = new DelayedRequest(this, nanos);
            } else if (last == null) {
                lastRequest = new DelayedRequest(this, nanos);
            } else if (nanos > last.remainingNanos()) {
                last.cancel();
                lastRequest = new DelayedRequest(this, nanos);
            }
        }

        /** Polls as soon as possible if that was requested while another activity prevented it. */
        void resumeIfRequested() {
            if (pollRequested) {
                pollRequested = false;
                schedule(Duration.ZERO, Duration.ZERO);
            }
        }

        /** Schedules the next poll after one has finished. */
        void finishPoll(Outcome outcome) {
            polling = false;
            Duration delay = nextDelay(outcome);
            Duration slack = Duration.ZERO;
            // a delay requested by the service must not be undercut
            if (outcome.requestedDelay() == null && delay.compareTo(timing.minPollGap()) > 0) {
                slack = delay.minus(timing.minPollGap());
            }
            boolean requested = pollRequested;
            pollRequested = false;
            schedule(requested ? delay.minus(slack) : delay, requested ? Duration.ZERO : slack);
        }

        /** Returns the delay until the next poll and counts consecutive failures. */
        private Duration nextDelay(Outcome outcome) {
            Duration interval = timing.interval();
            if (outcome.result() == Result.SUCCESS) {
                consecutiveFailures = 0;
                return interval;
            }
            if (outcome.result() != Result.FAILURE) {
                return interval;
            }
            consecutiveFailures++;
            if (outcome.requestedDelay() instanceof Duration requested) {
                return requested;
            }
            Duration maxRetryDelay = timing.maxRetryDelay();
            Duration cap = interval.compareTo(maxRetryDelay) > 0 ? interval : maxRetryDelay;
            Duration delay = interval;
            for (int i = 1; i < consecutiveFailures && delay.compareTo(cap) < 0; i++) {
                delay = delay.multipliedBy(2);
            }
            return delay.compareTo(cap) > 0 ? cap : delay;
        }

        void cancelTasks() {
            if (next instanceof ScheduledPoll scheduled) {
                scheduled.cancel();
            }
            if (firstRequest instanceof DelayedRequest first) {
                first.cancel();
            }
            if (lastRequest instanceof DelayedRequest last) {
                last.cancel();
            }
        }
    }

    /**
     * Logs that the scheduler could not start a thread. It has usually accepted the task before that and runs it on
     * another thread, or as soon as it can start one. Logged once as a warning until a task is scheduled without error.
     */
    private void logThreadShortage(OutOfMemoryError e) {
        if (threadShortageLogged) {
            logger.debug("Polling of {} may still be delayed: {}", handler.getThing().getUID(), e.getMessage());
        } else {
            threadShortageLogged = true;
            logger.warn("Polling of {} may be delayed, because its scheduler could not start a thread",
                    handler.getThing().getUID(), e);
        }
    }

    /** A task on the scheduler. If the scheduler does not accept it, polling is stopped. */
    private abstract class Task {
        private final @Nullable ScheduledFuture<?> future;
        /** Used if the scheduler has not returned a future, because it could not start a thread. */
        private final long dueNanoTime;

        Task(long nanos) {
            dueNanoTime = System.nanoTime() + Math.min(nanos, Long.MAX_VALUE / 2);
            ScheduledFuture<?> scheduled = null;
            try {
                scheduled = scheduler.schedule(this::execute, nanos, TimeUnit.NANOSECONDS);
                threadShortageLogged = false;
            } catch (RejectedExecutionException e) {
                currentRun = null;
                rejection = e;
            } catch (OutOfMemoryError e) {
                logThreadShortage(e);
            }
            future = scheduled;
        }

        abstract void execute();

        long remainingNanos() {
            return future instanceof ScheduledFuture<?> f ? f.getDelay(TimeUnit.NANOSECONDS)
                    : dueNanoTime - System.nanoTime();
        }

        /** Returns whether the scheduler may not run the task in time, because it could not start a thread. */
        boolean isUncertain() {
            return future == null;
        }

        void cancel() {
            if (future instanceof ScheduledFuture<?> f) {
                f.cancel(false);
            }
        }
    }

    /** A poll that is scheduled, and by how much a request may bring it forward. */
    private final class ScheduledPoll extends Task {
        private final Run run;
        private final long slackNanos;

        ScheduledPoll(Run run, Duration delay, Duration slack) {
            super(TimeUnit.NANOSECONDS.convert(delay));
            this.run = run;
            this.slackNanos = TimeUnit.NANOSECONDS.convert(slack);
        }

        void bringForward() {
            long remaining = remainingNanos();
            // if uncertain, let the scheduler try again; the earlier task has no effect then
            if (isUncertain() || (slackNanos > 0 && remaining > 0)) {
                cancel();
                run.schedule(Duration.ofNanos(Math.max(0, remaining - slackNanos)), Duration.ZERO);
            }
        }

        @Override
        void execute() {
            poll(this);
        }
    }

    /** A request for a poll when a delay has elapsed. */
    private final class DelayedRequest extends Task {
        private final Run run;

        DelayedRequest(Run run, long nanos) {
            super(nanos);
            this.run = run;
        }

        @Override
        void execute() {
            synchronized (lock) {
                // otherwise replaced or cancelled just before it was due
                if (run.equals(currentRun)) {
                    if (equals(run.firstRequest)) {
                        run.firstRequest = run.lastRequest;
                        run.lastRequest = null;
                        run.requestPoll();
                    } else if (equals(run.lastRequest)) {
                        run.lastRequest = null;
                        run.requestPoll();
                    }
                }
            }
            reportIfRejected();
        }
    }

    /**
     * A poll or the release of the connection, which runs binding code that may not return. Created and finished with
     * {@link #lock} held.
     */
    private final class Activity {
        /** The run that is polling, or {@code null} if only the connection is released. */
        final @Nullable Run run;
        /** The thread that is polling, until its result has been published. */
        @Nullable
        Thread thread;
        boolean overdue;
        /** Whether the release of the connection is waiting for the scheduler. */
        boolean pending;
        /** Whether the final status has been reported, which must not be replaced by that of a blocked poll. */
        boolean reported;
        private final Duration maxDuration;
        private @Nullable ScheduledFuture<?> check;

        Activity(@Nullable Run run, Duration maxDuration) {
            this.run = run;
            this.maxDuration = maxDuration;
        }

        void begin() {
            activity = this;
            try {
                check = monitor.schedule(this::reportIfRunning, TimeUnit.NANOSECONDS.convert(maxDuration),
                        TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException | OutOfMemoryError e) {
                // polling matters more than monitoring it
                logger.debug("Polling of {} is not monitored: {}", handler.getThing().getUID(), e.getMessage());
            }
        }

        /** Interrupts the poll, unless it is stopped by its own thread. */
        void interrupt() {
            if (thread instanceof Thread t && !t.equals(Thread.currentThread())) {
                t.interrupt();
            }
        }

        void finish() {
            activity = null;
            if (check instanceof ScheduledFuture<?> f) {
                f.cancel(false);
            }
            if (!overdue) {
                overdueLogged = false;
            }
        }

        private void reportIfRunning() {
            boolean first;
            synchronized (lock) {
                if (!equals(activity)) {
                    return;
                }
                overdue = true;
                first = !overdueLogged;
                overdueLogged = true;
            }
            // before the status update, which waits for the monitor of the handler that the poll may hold
            String message = "Polling of {} is blocked, because a poll or the release of its connection has not returned within {}";
            if (first) {
                logger.warn(message, handler.getThing().getUID(), maxDuration);
            } else {
                logger.debug(message, handler.getThing().getUID(), maxDuration);
            }
            reportIfOverdue();
        }
    }

    private enum Result {
        SUCCESS,
        FAILURE,
        /** Not published, because polling was stopped or the Thing is going away. */
        DISCARDED,
        /** Failed in a way that has stopped polling. The connection has been released. */
        STOPPED
    }

    /**
     * The outcome of a poll, which determines the delay until the next one.
     *
     * @param requestedDelay the delay requested by the service, or {@code null}
     */
    private record Outcome(Result result, @Nullable Duration requestedDelay) {
        static final Outcome SUCCESS = new Outcome(Result.SUCCESS, null);
        static final Outcome FAILURE = new Outcome(Result.FAILURE, null);
        static final Outcome DISCARDED = new Outcome(Result.DISCARDED, null);
        static final Outcome STOPPED = new Outcome(Result.STOPPED, null);
    }

    /** The operations of the binding that are called while polling. */
    private enum Operation {
        POLL("polling"),
        UPDATE_CHANNELS("updating the channels of"),
        UPDATE_CHILDREN("updating the children of"),
        MAP_FAILURE("handling a failed poll of"),
        RELEASE_CONNECTION("releasing the connection of");

        private final String description;

        Operation(String description) {
            this.description = description;
        }
    }

    Poller(BaseThingHandler handler, Delegate<T> delegate, ScheduledExecutorService scheduler) {
        this(handler, delegate, scheduler, ThreadPoolManager.getScheduledPool(MONITOR_POOL_NAME));
    }

    /** For tests, which control the time of the monitor. */
    Poller(BaseThingHandler handler, Delegate<T> delegate, ScheduledExecutorService scheduler,
            ScheduledExecutorService monitor) {
        this.handler = handler;
        this.lifecycleLock = handler;
        this.delegate = delegate;
        this.scheduler = scheduler;
        this.monitor = monitor;
    }

    /**
     * Implements {@link ThingHandler#initialize()}.
     */
    void initialize() {
        boolean wasActive = isActive();
        long version = reset();
        if (wasActive) {
            releaseConnectionIfIdle();
        }
        Timing newTiming;
        try {
            delegate.initializePolling();
            newTiming = new Timing(
                    validDelay(delegate.getRefreshInterval(), "@text/offline.polling.invalid-refresh-interval"),
                    validDelay(delegate.getMaxRetryDelay(), "@text/offline.polling.invalid-max-retry-delay"),
                    notNegative(delegate.getInitialDelay(), "@text/offline.polling.invalid-initial-delay"),
                    notNegative(delegate.getMinPollGap(), "@text/offline.polling.invalid-min-poll-gap"),
                    validDelay(delegate.getMaxPollDuration(), "@text/offline.polling.invalid-max-poll-duration"));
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
        // in one step, so that nothing can start between clearing the timing and stopping
        synchronized (lock) {
            timing = null;
            loggedDefects.clear();
            overdueLogged = false;
            stopLocked();
            return ++lifecycleVersion;
        }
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
            ThingStatus bridgeStatus = bridgeStatus();
            if (bridgeStatus == ThingStatus.ONLINE) {
                if (!isActive()) {
                    reportUnknown();
                    start();
                    reportIfRejected();
                }
            } else {
                stop();
                if (bridgeStatus == ThingStatus.UNKNOWN) {
                    reportUnknown();
                } else {
                    handler.updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
                }
            }
            if (!isConfigured() || bridgeStatus() == bridgeStatus) {
                return;
            }
        }
    }

    private void reportUnknown() {
        if (handler.getThing().getStatus() != ThingStatus.UNKNOWN) {
            handler.updateStatus(ThingStatus.UNKNOWN);
        }
    }

    /**
     * Reads a configuration parameter that contains an interval as a positive whole number of seconds. The value is a
     * string if it comes from an environment variable.
     */
    static Duration interval(Configuration configuration, String parameterName) throws ConfigurationException {
        Object value = configuration.get(parameterName);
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
        throw new ConfigurationException("@text/offline.polling.invalid-parameter", parameterName);
    }

    /**
     * Returns {@code ONLINE} if the bridge is online or the Thing has none, {@code UNKNOWN} if the status of the bridge
     * is not known yet, and {@code OFFLINE} otherwise, also if the bridge does not exist.
     */
    private ThingStatus bridgeStatus() {
        if (handler.getThing().getBridgeUID() == null) {
            return ThingStatus.ONLINE;
        }
        Bridge bridge = handler.getBridge();
        ThingStatus status = bridge != null ? bridge.getStatus() : ThingStatus.OFFLINE;
        return status == ThingStatus.ONLINE || status == ThingStatus.UNKNOWN ? status : ThingStatus.OFFLINE;
    }

    private static Duration validDelay(Duration duration, String messageKey) throws ConfigurationException {
        try {
            if (duration.toNanos() > 0) {
                return duration;
            }
        } catch (ArithmeticException e) {
            // too long: reported below
        }
        throw new ConfigurationException(messageKey, duration);
    }

    private static Duration notNegative(Duration duration, String messageKey) throws ConfigurationException {
        if (duration.isNegative()) {
            throw new ConfigurationException(messageKey, duration);
        }
        return duration;
    }

    /**
     * Returns a random delay for a Thing with a bridge, so that the Things of a bridge do not poll at the same time.
     * It is chosen once per initialization and keeps them apart afterwards, too.
     */
    static Duration defaultInitialDelay(Thing thing, Duration interval) {
        if (thing.getBridgeUID() == null) {
            return Duration.ZERO;
        }
        Duration spread = interval.dividedBy(10);
        long bound = (spread.compareTo(MAX_INITIAL_SPREAD) > 0 ? MAX_INITIAL_SPREAD : spread).toMillis();
        return bound > 0 ? Duration.ofMillis(ThreadLocalRandom.current().nextLong(bound)) : Duration.ZERO;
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
        // not while holding the monitor, because the binding may take its own locks
        releaseConnectionIfIdle();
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
     * Starts polling. Has no effect if already active, or if the handler has been disposed meanwhile.
     */
    private void start() {
        synchronized (lock) {
            Timing current = timing;
            if (currentRun != null || current == null) {
                return;
            }
            rejection = null;
            Run run = new Run(current);
            currentRun = run;
            run.schedule(current.initialDelay(), Duration.ZERO);
        }
    }

    /**
     * Stops polling because of the bridge. Called with {@link #lifecycleLock} held, so the connection is released on
     * the scheduler. Returns without waiting for a running poll to finish.
     */
    private void stop() {
        synchronized (lock) {
            Run run = currentRun;
            stopLocked();
            if (run == null || activity != null) {
                // nothing to release, or released when the running poll returns
                return;
            }
            Activity release = new Activity(null, run.timing.maxPollDuration());
            release.pending = true;
            release.begin();
            try {
                scheduler.execute(() -> releasePending(release));
            } catch (OutOfMemoryError e) {
                logThreadShortage(e);
            } catch (RejectedExecutionException e) {
                release.finish();
                logger.debug("The connection of {} is not released until the handler is disposed",
                        handler.getThing().getUID());
            }
        }
    }

    /**
     * Ends the current run. A poll that is running is interrupted, and its result is discarded unless it is already
     * being published. The interruption happens under the lock, so that it cannot reach the thread after the poll has
     * noticed that it was stopped and has cleared the interrupt flag.
     */
    private void stopLocked() {
        rejection = null;
        Run run = currentRun;
        if (run == null) {
            return;
        }
        currentRun = null;
        run.cancelTasks();
        if (activity instanceof Activity current && run.equals(current.run)) {
            current.interrupt();
        }
    }

    /** Releases the connection on the scheduler, unless that has been done or begun elsewhere. */
    private void releasePending(Activity release) {
        synchronized (lock) {
            if (!release.equals(activity) || !release.pending) {
                return;
            }
            release.pending = false;
        }
        releaseConnection(release);
    }

    /**
     * Releases the connection on the calling thread, unless a poll is running, which then releases it when it returns.
     */
    private void releaseConnectionIfIdle() {
        Activity release;
        synchronized (lock) {
            if (activity instanceof Activity current) {
                if (!current.pending) {
                    return;
                }
                // do not wait for the scheduler
                current.finish();
            }
            release = new Activity(null, DEFAULT_MAX_POLL_DURATION);
            release.begin();
        }
        releaseConnection(release);
    }

    /** Releases the connection after polling was stopped, and then finishes the given activity. */
    private void releaseConnection(Activity release) {
        try {
            callBinding(Operation.RELEASE_CONNECTION, delegate::releaseConnection);
        } finally {
            synchronized (lock) {
                finishStoppedLocked(release);
            }
            reportIfRejected();
        }
    }

    /** Finishes an activity that does not belong to the current run, which may have deferred its poll until now. */
    private void finishStoppedLocked(Activity stopped) {
        stopped.finish();
        if (currentRun instanceof Run run) {
            run.resumeIfRequested();
        }
    }

    private boolean isActive() {
        synchronized (lock) {
            return currentRun != null;
        }
    }

    /**
     * Requests a poll as soon as possible. Requests are merged while a poll is pending or running.
     */
    void pollNow() {
        synchronized (lock) {
            if (currentRun instanceof Run run) {
                run.requestPoll();
            }
        }
        reportIfRejected();
    }

    /**
     * Requests a poll that starts no earlier than the given delay from now. Polls that start before that do not satisfy
     * the request.
     * <p>
     * At most two requests are kept, the first and the last one due. A request between them is satisfied by the poll
     * for the last one, so that any number of requests leads to a bounded number of polls.
     */
    void pollAfter(Duration delay) {
        if (delay.isNegative()) {
            throw new IllegalArgumentException("The delay must not be negative: " + delay);
        }
        synchronized (lock) {
            if (currentRun instanceof Run run) {
                run.requestPollAfter(TimeUnit.NANOSECONDS.convert(delay));
            }
        }
        reportIfRejected();
    }

    /**
     * Reports that a poll or the release of the connection blocks polling, if that is still the case.
     */
    private void reportIfOverdue() {
        synchronized (lifecycleLock) {
            synchronized (lock) {
                if (currentRun == null || !(activity instanceof Activity current) || !current.overdue
                        || current.reported) {
                    return;
                }
            }
            if (!isGoingAway()) {
                handler.updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, "@text/offline.polling.overdue");
            }
        }
    }

    /**
     * Reports that the scheduler has not accepted a poll. Called without {@link #lock}, because it updates the status.
     */
    private void reportIfRejected() {
        synchronized (lock) {
            if (rejection == null) {
                return;
            }
        }
        Throwable cause;
        synchronized (lifecycleLock) {
            synchronized (lock) {
                cause = rejection;
                if (cause == null) {
                    return;
                }
                rejection = null;
            }
            if (!isGoingAway()) {
                logger.warn("Polling of {} stopped, because its scheduler does not accept tasks. It must not be shut "
                        + "down while the handler is in use.", handler.getThing().getUID(), cause);
                handler.updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, "@text/offline.polling.rejected");
            }
        }
        // Without the scheduler, the connection can only be released here, but not while holding the monitor.
        if (!Thread.holdsLock(lifecycleLock)) {
            releaseConnectionIfIdle();
        }
    }

    private boolean isCurrent(Run run) {
        synchronized (lock) {
            return run.equals(currentRun);
        }
    }

    /**
     * Returns whether a poll may update the Thing status. Called with {@link #lifecycleLock} held. Besides the
     * run, this checks whether the Thing is going away: the framework sets it {@code UNINITIALIZED} before it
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
    private boolean mayUpdateStatusLocked(Run run) {
        return isCurrent(run) && !isGoingAway();
    }

    private boolean isGoingAway() {
        ThingStatus status = handler.getThing().getStatus();
        return status == ThingStatus.UNINITIALIZED || status == ThingStatus.REMOVED;
    }

    private void poll(ScheduledPoll task) {
        Run run;
        Activity poll = null;
        Activity pendingRelease = null;
        synchronized (lock) {
            // under the lock, because the task may run before its constructor has returned
            run = task.run;
            if (!run.equals(currentRun) || !task.equals(run.next)) {
                return;
            }
            if (activity == null) {
                run.polling = true;
                poll = new Activity(run, run.timing.maxPollDuration());
                poll.thread = Thread.currentThread();
                poll.begin();
            } else {
                // A poll of an older run that ignored the interruption is still running, or its connection is being
                // released. Poll as soon as that has finished instead of polling concurrently.
                run.pollRequested = true;
                if (activity instanceof Activity current && current.pending) {
                    pendingRelease = current;
                }
            }
        }
        if (pendingRelease != null) {
            // do it here, in case the scheduler has lost its task because of a memory shortage
            releasePending(pendingRelease);
            return;
        }
        if (poll == null) {
            logger.debug("Polling of {} continues when the previous poll, which was interrupted, has returned",
                    handler.getThing().getUID());
            // the check may have been before this run started
            reportIfOverdue();
            return;
        }

        // remains if something escapes, for example an OutOfMemoryError; the scheduler reports it
        Outcome outcome = Outcome.FAILURE;
        try {
            outcome = pollOnce(run);
        } finally {
            boolean release = false;
            boolean rejected;
            synchronized (lock) {
                poll.thread = null;
                // Scheduling the next poll in the same step ensures that a pollNow() in between is neither lost nor
                // scheduled twice.
                if (run.equals(currentRun)) {
                    poll.finish();
                    run.finishPoll(outcome);
                } else if (outcome.result() == Result.STOPPED) {
                    finishStoppedLocked(poll);
                } else {
                    release = true;
                    // a release that does not return blocks the current run, whatever this poll has reported
                    poll.reported = false;
                }
                rejected = rejection != null;
            }
            if (release) {
                // The interruption was meant for the poll; it would make a logout or an orderly close fail.
                Thread.interrupted();
                releaseConnection(poll);
            } else {
                if (rejected) {
                    // likewise, if the scheduler was shut down with an interruption
                    Thread.interrupted();
                }
                reportIfRejected();
            }
        }
    }

    /**
     * Polls once and publishes the outcome if the poll still belongs to the current run.
     */
    private Outcome pollOnce(Run run) {
        T data;
        try {
            data = delegate.poll();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (isCurrent(run)) {
                // not interrupted by stopLocked(), which ends the run first; retry unless the scheduler stops
                logger.debug("Poll of {} was interrupted", handler.getThing().getUID());
            }
            return Outcome.FAILURE;
        } catch (Exception | Error e) {
            return failed(run, Operation.POLL, e);
        }
        succeeded(Operation.POLL);

        synchronized (lifecycleLock) {
            if (!mayUpdateStatusLocked(run)) {
                return Outcome.DISCARDED;
            }
        }
        try {
            delegate.updateChannels(data);
        } catch (RuntimeException | Error e) {
            return failed(run, Operation.UPDATE_CHANNELS, e);
        }
        succeeded(Operation.UPDATE_CHANNELS);

        synchronized (lifecycleLock) {
            // polling may have been stopped while the channels were updated
            if (!mayUpdateStatusLocked(run)) {
                return Outcome.DISCARDED;
            }
            reportOnlineLocked(run);
        }
        // the status update runs framework code, and dispose() may have run since
        if (!isCurrent(run)) {
            return Outcome.DISCARDED;
        }
        callBinding(Operation.UPDATE_CHILDREN, () -> delegate.updateChildren(data));
        synchronized (lifecycleLock) {
            // the Thing may have been reported as blocked meanwhile
            if (mayUpdateStatusLocked(run)) {
                markReported(run);
                reportOnlineLocked(run);
            }
        }
        return Outcome.SUCCESS;
    }

    private void markReported(Run run) {
        synchronized (lock) {
            if (activity instanceof Activity poll && run.equals(poll.run)) {
                poll.reported = true;
            }
        }
    }

    /**
     * Sets the Thing {@code ONLINE} unless it already is. While the Thing is {@code REMOVING}, the framework keeps that
     * status and calls {@code handleRemoval()} each time {@code ONLINE} is reported, so report it only once then.
     */
    private void reportOnlineLocked(Run run) {
        ThingStatus status = handler.getThing().getStatus();
        boolean report;
        synchronized (lock) {
            report = status != ThingStatus.ONLINE && !(status == ThingStatus.REMOVING && run.onlineReported);
            run.onlineReported = true;
        }
        if (report) {
            handler.updateStatus(ThingStatus.ONLINE);
        }
    }

    /**
     * Handles a poll that has failed, or whose result could not be published: releases the connection and updates the
     * Thing status. Stops polling if the failure requires it.
     */
    private Outcome failed(Run run, Operation operation, Throwable thrown) {
        // the wrapper only tells that the cause was thrown on another thread
        Throwable cause = thrown instanceof ExecutionException && thrown.getCause() instanceof Throwable c ? c : thrown;
        if (cause instanceof OutOfMemoryError e) {
            // do as little as possible; poll(ScheduledPoll) schedules the next poll and the scheduler reports the error
            throw e;
        }
        if (!isCurrent(run)) {
            return Outcome.DISCARDED;
        }
        PollFailure failure = cause instanceof Exception e ? mapFailure(e) : defaultFailure(cause);
        if (failure.isDefect()) {
            logDefect(operation, cause);
        }
        callBinding(Operation.RELEASE_CONNECTION, delegate::releaseConnection);
        synchronized (lifecycleLock) {
            // the hooks run binding code; polling may have been stopped meanwhile
            if (!mayUpdateStatusLocked(run)) {
                return Outcome.DISCARDED;
            }
            if (failure.stopsPolling()) {
                // as after a configuration error in initialize(): a bridge status change does not restart polling
                synchronized (lock) {
                    timing = null;
                    currentRun = null;
                    run.cancelTasks();
                }
            }
            markReported(run);
            logger.debug("Poll of {} failed: {}", handler.getThing().getUID(), failure.description());
            handler.updateStatus(failure.statusDetail(), failure.description());
        }
        return failure.stopsPolling() ? Outcome.STOPPED : new Outcome(Result.FAILURE, failure.requestedDelay());
    }

    private PollFailure mapFailure(Exception cause) {
        try {
            // the binding may have been compiled without null checks
            PollFailure failure = Objects.requireNonNull(delegate.mapFailure(cause), "mapFailure() returned null");
            succeeded(Operation.MAP_FAILURE);
            return failure;
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (RuntimeException | Error e) {
            logDefect(Operation.MAP_FAILURE, e);
            return defaultFailure(cause);
        }
    }

    /** Implements the default of {@link PollingThingHandler#mapFailure(Exception)}, also for an {@link Error}. */
    static PollFailure defaultFailure(Throwable cause) {
        if (cause instanceof ConfigurationException e) {
            return PollFailure.stop(ThingStatusDetail.CONFIGURATION_ERROR, e.getRawMessage());
        }
        if (cause instanceof CommunicationException
                || (cause instanceof Exception && !(cause instanceof RuntimeException))) {
            return PollFailure.retry(ThingStatusDetail.COMMUNICATION_ERROR, describe(cause));
        }
        return PollFailure.defect(describe(cause));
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
        if (e instanceof CommunicationException ce) {
            return ce.getRawMessage();
        }
        String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }
}
