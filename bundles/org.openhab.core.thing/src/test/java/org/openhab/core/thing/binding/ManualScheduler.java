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

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A single-threaded {@link ScheduledExecutorService} with a manual clock. Tasks run on the thread that calls
 * {@link #advance(Duration)}, in the order of their due time.
 *
 * @author Christian Schreiner - Initial contribution
 */
@NonNullByDefault
final class ManualScheduler extends AbstractExecutorService implements ScheduledExecutorService {

    private final PriorityQueue<Task> queue = new PriorityQueue<>(
            Comparator.<Task> comparingLong(t -> t.dueNanos).thenComparingLong(t -> t.order));
    private long nowNanos;
    private long sequence;

    /**
     * Advances the clock by the given duration and runs every task that becomes due, including tasks they schedule.
     * Tasks run on the calling thread, outside the scheduler's lock, so that a task that blocks does not prevent other
     * threads from using the scheduler.
     */
    void advance(Duration duration) {
        long target;
        synchronized (this) {
            target = nowNanos + duration.toNanos();
        }
        Task task;
        while ((task = nextDueTask(target)) != null) {
            task.run();
        }
    }

    private synchronized @Nullable Task nextDueTask(long target) {
        while (!queue.isEmpty() && queue.peek().dueNanos <= target) {
            Task task = queue.remove();
            if (!task.isCancelled()) {
                nowNanos = Math.max(nowNanos, task.dueNanos);
                return task;
            }
        }
        nowNanos = Math.max(nowNanos, target);
        return null;
    }

    /** Runs every task that is due now. */
    void runDueTasks() {
        advance(Duration.ZERO);
    }

    /** Returns the delay until the next task that is not cancelled, or {@code null} if none is scheduled. */
    synchronized @Nullable Duration nextDelay() {
        return queue.stream().filter(t -> !t.isCancelled()).map(t -> Duration.ofNanos(t.dueNanos - nowNanos)).sorted()
                .findFirst().orElse(null);
    }

    @Override
    public synchronized ScheduledFuture<?> schedule(@Nullable Runnable command, long delay, @Nullable TimeUnit unit) {
        Task task = new Task(Objects.requireNonNull(command),
                nowNanos + Objects.requireNonNull(unit).toNanos(Math.max(0, delay)), sequence++);
        queue.add(task);
        return task;
    }

    @Override
    public <V> ScheduledFuture<V> schedule(@Nullable Callable<V> callable, long delay, @Nullable TimeUnit unit) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(@Nullable Runnable command, long initialDelay, long period,
            @Nullable TimeUnit unit) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(@Nullable Runnable command, long initialDelay, long delay,
            @Nullable TimeUnit unit) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void execute(@Nullable Runnable command) {
        schedule(command, 0, TimeUnit.NANOSECONDS);
    }

    @Override
    public void shutdown() {
    }

    @Override
    @NonNullByDefault({})
    public List<Runnable> shutdownNow() {
        return List.of();
    }

    @Override
    public boolean isShutdown() {
        return false;
    }

    @Override
    public boolean isTerminated() {
        return false;
    }

    @Override
    public boolean awaitTermination(long timeout, @Nullable TimeUnit unit) {
        return true;
    }

    private final class Task implements ScheduledFuture<Object>, Runnable {
        private final Runnable command;
        private final long dueNanos;
        private final long order;
        private volatile boolean cancelled;
        private volatile boolean done;

        Task(Runnable command, long dueNanos, long order) {
            this.command = command;
            this.dueNanos = dueNanos;
            this.order = order;
        }

        @Override
        public void run() {
            try {
                command.run();
            } finally {
                done = true;
            }
        }

        @Override
        public long getDelay(@Nullable TimeUnit unit) {
            synchronized (ManualScheduler.this) {
                return Objects.requireNonNull(unit).convert(dueNanos - nowNanos, TimeUnit.NANOSECONDS);
            }
        }

        @Override
        public int compareTo(@Nullable Delayed other) {
            return Long.compare(getDelay(TimeUnit.NANOSECONDS),
                    Objects.requireNonNull(other).getDelay(TimeUnit.NANOSECONDS));
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            if (done) {
                return false;
            }
            cancelled = true;
            return true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isDone() {
            return done || cancelled;
        }

        @Override
        @NonNullByDefault({})
        public Object get() {
            throw new UnsupportedOperationException();
        }

        @Override
        @NonNullByDefault({})
        public Object get(long timeout, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }
    }
}
