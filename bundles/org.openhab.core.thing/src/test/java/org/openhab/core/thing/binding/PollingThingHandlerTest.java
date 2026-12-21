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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.CommunicationException;
import org.openhab.core.i18n.ConfigurationException;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.BridgeBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.binding.builder.ThingStatusInfoBuilder;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;

/**
 * Tests for {@link PollingThingHandler}.
 *
 * @author Christian Schreiner - Initial contribution
 */
@NonNullByDefault
class PollingThingHandlerTest {

    private static final ThingTypeUID THING_TYPE_UID = new ThingTypeUID("test:type");
    private static final ThingUID THING_UID = new ThingUID(THING_TYPE_UID, "thing");
    private static final ThingUID BRIDGE_UID = new ThingUID(new ThingTypeUID("test:bridge"), "bridge");
    private static final Duration INTERVAL = Duration.ofSeconds(10);

    private final ManualScheduler scheduler = new ManualScheduler();
    private final List<ThingStatusInfo> statusUpdates = new CopyOnWriteArrayList<>();
    private @Nullable ScheduledExecutorService createdScheduler;
    /** Runs after each status update, to simulate what other threads do at that moment. Removed after one call. */
    private @Nullable Consumer<ThingStatusInfo> onNextStatus;

    @FunctionalInterface
    private interface PollResult {
        String get() throws IOException, TimeoutException, ExecutionException, InterruptedException;
    }

    private static class TestHandler extends PollingThingHandler<String> {
        final Deque<PollResult> results = new ArrayDeque<>();
        final List<String> published = new CopyOnWriteArrayList<>();
        final AtomicInteger polls = new AtomicInteger();
        @Nullable
        ConfigurationException initializeFailure;
        @Nullable
        Duration maxRetryDelay;
        final List<String> failures = new CopyOnWriteArrayList<>();
        @Nullable
        RuntimeException onPollFailedException;
        @Nullable
        Runnable onPollFailedAction;
        @Nullable
        Runnable initializePollingAction;
        boolean disposed;
        @Nullable
        RuntimeException updateChannelsFailure;
        @Nullable
        Error updateChannelsError;
        @Nullable
        Error onPollFailedError;
        @Nullable
        CountDownLatch publishedLatch;

        TestHandler(Thing thing, ScheduledExecutorService scheduler) {
            super(thing, scheduler);
        }

        @Override
        protected void initializePolling() throws ConfigurationException {
            Runnable action = initializePollingAction;
            if (action != null) {
                initializePollingAction = null;
                action.run();
            }
            ConfigurationException failure = initializeFailure;
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        protected void disposePolling() {
            disposed = true;
        }

        @Override
        protected void onPollFailed(Exception cause) {
            failures.add(cause.getClass().getSimpleName() + ":" + getThing().getStatus());
            Runnable action = onPollFailedAction;
            if (action != null) {
                onPollFailedAction = null;
                action.run();
            }
            RuntimeException exception = onPollFailedException;
            if (exception != null) {
                throw exception;
            }
            Error error = onPollFailedError;
            if (error != null) {
                throw error;
            }
        }

        @Override
        protected Duration getMaxRetryDelay() {
            Duration delay = maxRetryDelay;
            return delay != null ? delay : super.getMaxRetryDelay();
        }

        @Override
        protected String poll() throws IOException, TimeoutException, ExecutionException, InterruptedException {
            polls.incrementAndGet();
            if (results.isEmpty()) {
                return "data";
            }
            PollResult result = results.size() > 1 ? results.removeFirst() : results.getFirst();
            return result.get();
        }

        @Override
        protected void updateChannels(String data) {
            published.add(data);
            CountDownLatch latch = publishedLatch;
            if (latch != null) {
                latch.countDown();
            }
            RuntimeException failure = updateChannelsFailure;
            if (failure != null) {
                throw failure;
            }
            Error error = updateChannelsError;
            if (error != null) {
                throw error;
            }
        }

        @Override
        public void handleCommand(ChannelUID channelUID, Command command) {
            if (command instanceof RefreshType) {
                pollNow();
            }
        }
    }

    /**
     * Creates a scheduler with daemon threads, so that a poll that ignores interruption cannot keep the JVM alive if a
     * test fails before it releases that poll.
     */
    private ScheduledExecutorService realScheduler(int threads) {
        ScheduledExecutorService real = Executors.newScheduledThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "polling-test");
            thread.setDaemon(true);
            return thread;
        });
        createdScheduler = real;
        return real;
    }

    @AfterEach
    void tearDown() {
        ScheduledExecutorService real = createdScheduler;
        if (real != null) {
            real.shutdownNow();
        }
    }

    private Thing thing(@Nullable Object refreshInterval, boolean withBridge) {
        ThingBuilder builder = ThingBuilder.create(THING_TYPE_UID, THING_UID);
        if (refreshInterval != null) {
            builder.withConfiguration(
                    new Configuration(Map.of(PollingThingHandler.CONFIG_REFRESH_INTERVAL, refreshInterval)));
        }
        if (withBridge) {
            builder.withBridge(BRIDGE_UID);
        }
        return builder.build();
    }

    private TestHandler handler(Thing thing, ScheduledExecutorService scheduler, @Nullable Bridge bridge) {
        TestHandler handler = new TestHandler(thing, scheduler);
        ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
        doAnswer(invocation -> {
            Thing t = invocation.getArgument(0);
            ThingStatusInfo info = invocation.getArgument(1);
            t.setStatusInfo(info);
            statusUpdates.add(info);
            Consumer<ThingStatusInfo> hook = onNextStatus;
            if (hook != null) {
                onNextStatus = null;
                hook.accept(info);
            }
            return null;
        }).when(callback).statusUpdated(any(), any());
        when(callback.getBridge(BRIDGE_UID)).thenReturn(bridge);
        handler.setCallback(callback);
        return handler;
    }

    private TestHandler handler() {
        return handler(thing(BigDecimal.valueOf(INTERVAL.toSeconds()), false), scheduler, null);
    }

    private ThingStatusInfo lastStatus() {
        return statusUpdates.getLast();
    }

    private static ThingStatusInfo status(ThingStatus status) {
        return ThingStatusInfoBuilder.create(status).build();
    }

    @Test
    void firstPollRunsImmediatelyAndThenAtTheInterval() {
        TestHandler handler = handler();

        handler.initialize();
        assertEquals(ThingStatus.UNKNOWN, lastStatus().getStatus());
        assertEquals(0, handler.polls.get());

        scheduler.runDueTasks();
        assertEquals(1, handler.polls.get());
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(List.of("data"), handler.published);

        scheduler.advance(INTERVAL.minusMillis(1));
        assertEquals(1, handler.polls.get());
        scheduler.advance(Duration.ofMillis(1));
        assertEquals(2, handler.polls.get());
    }

    @Test
    void onlineIsReportedOnlyOnTransition() {
        TestHandler handler = handler();

        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL.multipliedBy(3));

        assertEquals(4, handler.polls.get());
        assertEquals(1, statusUpdates.stream().filter(s -> s.getStatus() == ThingStatus.ONLINE).count());
    }

    @Test
    void communicationFailureGoesOfflineAndRetriesWithIncreasingDelay() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new IOException("connection refused");
        });

        handler.initialize();
        scheduler.runDueTasks();

        assertEquals(ThingStatus.OFFLINE, lastStatus().getStatus());
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("connection refused", lastStatus().getDescription());
        assertTrue(handler.published.isEmpty());

        assertEquals(INTERVAL, scheduler.nextDelay());
        scheduler.advance(INTERVAL);
        assertEquals(INTERVAL.multipliedBy(2), scheduler.nextDelay());
        scheduler.advance(INTERVAL.multipliedBy(2));
        assertEquals(INTERVAL.multipliedBy(4), scheduler.nextDelay());
    }

    private List<Duration> retryDelaysOfFailingHandler(TestHandler handler, int count) {
        handler.results.add(() -> {
            throw new IOException("timeout");
        });
        handler.initialize();
        scheduler.runDueTasks();
        List<Duration> delays = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Duration delay = scheduler.nextDelay();
            assertNotNull(delay);
            delays.add(delay);
            scheduler.advance(delay);
        }
        return delays;
    }

    @Test
    void retryDelayIsCappedAtOneMinuteByDefault() {
        List<Duration> delays = retryDelaysOfFailingHandler(handler(), 6);

        assertEquals(List.of(Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40),
                Duration.ofMinutes(1), Duration.ofMinutes(1), Duration.ofMinutes(1)), delays);
    }

    @Test
    void maxRetryDelayCanBeRaised() {
        TestHandler handler = handler();
        handler.maxRetryDelay = Duration.ofMinutes(5);

        List<Duration> delays = retryDelaysOfFailingHandler(handler, 7);

        assertEquals(Duration.ofSeconds(160), delays.get(4));
        assertEquals(Duration.ofMinutes(5), delays.get(5));
        assertEquals(Duration.ofMinutes(5), delays.get(6));
    }

    @Test
    void maxRetryDelayEqualToIntervalDisablesBackoff() {
        TestHandler handler = handler();
        handler.maxRetryDelay = INTERVAL;

        assertEquals(List.of(INTERVAL, INTERVAL, INTERVAL), retryDelaysOfFailingHandler(handler, 3));
    }

    @Test
    void retryDelayIsNeverShorterThanTheInterval() {
        TestHandler handler = handler(thing(BigDecimal.valueOf(300), false), scheduler, null);

        assertEquals(List.of(Duration.ofMinutes(5), Duration.ofMinutes(5)), retryDelaysOfFailingHandler(handler, 2));
    }

    @Test
    void invalidMaxRetryDelayIsAConfigurationError() {
        TestHandler handler = handler();
        handler.maxRetryDelay = Duration.ZERO;

        handler.initialize();
        scheduler.advance(Duration.ofHours(1));

        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
        assertEquals(0, handler.polls.get());
    }

    @Test
    void recoversAfterCommunicationFailure() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new IOException("timeout");
        });
        handler.results.add(() -> {
            throw new IOException("timeout");
        });
        handler.results.add(() -> "back");

        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL);
        scheduler.advance(INTERVAL.multipliedBy(2));

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(List.of("back"), handler.published);
        assertEquals(INTERVAL, scheduler.nextDelay());
    }

    @Test
    void communicationExceptionMessageIsUsedAsStatusDescription() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new CommunicationException("@text/offline.comm-error", "192.0.2.1");
        });

        handler.initialize();
        scheduler.runDueTasks();

        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("@text/offline.comm-error [ \"192.0.2.1\" ]", lastStatus().getDescription());
    }

    @Test
    void unexpectedExceptionDoesNotStopPolling() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new IllegalStateException("bug");
        });
        handler.results.add(() -> "fine");

        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());

        scheduler.advance(INTERVAL);
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(List.of("fine"), handler.published);
    }

    @Test
    void exceptionInUpdateChannelsDoesNotStopPolling() {
        TestHandler handler = handler();
        handler.updateChannelsFailure = new IllegalStateException("bug");

        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL);

        assertEquals(2, handler.polls.get());
        assertEquals(INTERVAL, scheduler.nextDelay());
    }

    @Test
    void configurationErrorFromPollStopsPollingUntilReinitialized() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new ConfigurationException("invalid credentials");
        });
        handler.results.add(() -> "data");

        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("invalid credentials", lastStatus().getDescription());

        scheduler.advance(Duration.ofHours(1));
        assertEquals(1, handler.polls.get());
        assertNull(scheduler.nextDelay());

        handler.dispose();
        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(2, handler.polls.get());
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    void configurationErrorFromInitializePollingPreventsPolling() {
        TestHandler handler = handler();
        handler.initializeFailure = new ConfigurationException("host missing");

        handler.initialize();
        scheduler.advance(Duration.ofHours(1));

        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("host missing", lastStatus().getDescription());
        assertEquals(0, handler.polls.get());
    }

    @Test
    void missingOrInvalidRefreshIntervalIsAConfigurationError() {
        for (Object value : new Object[] { "", BigDecimal.ZERO, BigDecimal.valueOf(-5), "10", new BigDecimal("1.5"),
                Double.NaN, BigDecimal.valueOf(Long.MAX_VALUE), new BigDecimal("1e30") }) {
            statusUpdates.clear();
            TestHandler handler = handler(thing(value, false), scheduler, null);

            handler.initialize();
            scheduler.advance(Duration.ofHours(1));

            assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail(), "value " + value);
            assertEquals(0, handler.polls.get(), "value " + value);
        }
        statusUpdates.clear();
        TestHandler handler = handler(thing(null, false), scheduler, null);
        handler.initialize();
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    void changedRefreshIntervalIsAppliedAfterThingUpdate() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();

        handler.thingUpdated(thing(BigDecimal.valueOf(60), false));
        scheduler.runDueTasks();

        assertEquals(Duration.ofSeconds(60), scheduler.nextDelay());
    }

    @Test
    void disposeStopsPolling() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();

        handler.dispose();
        scheduler.advance(Duration.ofHours(1));

        assertTrue(handler.disposed);
        assertEquals(1, handler.polls.get());
        assertNull(scheduler.nextDelay());
    }

    @Test
    void nothingIsPublishedWhileTheFrameworkIsDisposingTheThing() {
        TestHandler handler = handler();
        handler.results.add(() -> "first");
        handler.results.add(() -> {
            throw new IOException("connection reset");
        });
        handler.initialize();
        scheduler.runDueTasks();
        int statusUpdatesBefore = statusUpdates.size();

        // the framework sets the Thing UNINITIALIZED before it calls dispose()
        handler.getThing().setStatusInfo(status(ThingStatus.UNINITIALIZED));
        scheduler.advance(INTERVAL);
        handler.results.clear();
        scheduler.advance(INTERVAL.multipliedBy(4));

        assertEquals(statusUpdatesBefore, statusUpdates.size());
        assertEquals(List.of("first"), handler.published);
    }

    @Test
    void delayedPollRequestRunsAfterTheDelay() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();

        handler.pollNow(Duration.ofSeconds(2));
        assertEquals(Duration.ofSeconds(2), scheduler.nextDelay());
        scheduler.advance(Duration.ofSeconds(2));

        assertEquals(2, handler.polls.get());
        assertEquals(INTERVAL, scheduler.nextDelay());
    }

    @Test
    void delayedPollRequestDoesNotPostponeAnEarlierPoll() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(Duration.ofSeconds(9));

        handler.pollNow(Duration.ofSeconds(5));

        assertEquals(Duration.ofSeconds(1), scheduler.nextDelay());
    }

    @Test
    void repeatedDelayedPollRequestsAreMerged() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();

        handler.pollNow(Duration.ofSeconds(2));
        scheduler.advance(Duration.ofSeconds(1));
        handler.pollNow(Duration.ofSeconds(2));
        scheduler.advance(Duration.ofSeconds(3));

        assertEquals(2, handler.polls.get());
    }

    @Test
    void delayedPollRequestDuringAPollRunsThatDelayAfterIt() {
        TestHandler handler = handler();
        handler.results.add(() -> "first");
        handler.results.add(() -> {
            handler.pollNow(Duration.ofSeconds(3));
            return "second";
        });
        handler.results.add(() -> "third");
        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL);

        assertEquals(Duration.ofSeconds(3), scheduler.nextDelay());
        scheduler.advance(Duration.ofSeconds(3));
        assertEquals(List.of("first", "second", "third"), handler.published);
    }

    @Test
    void negativePollDelayIsRejected() {
        TestHandler handler = handler();
        handler.initialize();

        assertThrows(IllegalArgumentException.class, () -> handler.pollNow(Duration.ofSeconds(-1)));
    }

    @Test
    void onPollFailedIsCalledBeforeTheStatusChanges() {
        TestHandler handler = handler();
        handler.results.add(() -> "ok");
        handler.results.add(() -> {
            throw new IOException("timeout");
        });
        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL);

        assertEquals(List.of("IOException:ONLINE"), handler.failures);
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    void onPollFailedReceivesEveryKindOfFailure() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new CommunicationException("unreachable");
        });
        handler.results.add(() -> {
            throw new IllegalStateException("bug");
        });
        handler.results.add(() -> {
            throw new ConfigurationException("rejected");
        });
        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL);
        scheduler.advance(INTERVAL.multipliedBy(2));

        assertEquals(List.of("CommunicationException:UNKNOWN", "IllegalStateException:OFFLINE",
                "ConfigurationException:OFFLINE"), handler.failures);
    }

    @Test
    void onPollFailedIsNotCalledOnSuccess() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(INTERVAL.multipliedBy(3));

        assertTrue(handler.failures.isEmpty());
    }

    @Test
    void exceptionInOnPollFailedDoesNotStopPolling() {
        TestHandler handler = handler();
        handler.onPollFailedException = new IllegalStateException("bug in hook");
        handler.results.add(() -> {
            throw new IOException("timeout");
        });
        handler.results.add(() -> "back");
        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());

        scheduler.advance(INTERVAL);
        assertEquals(List.of("back"), handler.published);
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void onPollFailedIsNotCalledForAPollThatFailsAfterDispose() throws InterruptedException {
        ScheduledExecutorService real = realScheduler(1);
        CountDownLatch pollStarted = new CountDownLatch(1);
        CountDownLatch disposed = new CountDownLatch(1);
        TestHandler handler = handler(thing(BigDecimal.TEN, false), real, null);
        handler.results.add(() -> {
            pollStarted.countDown();
            while (true) {
                try {
                    disposed.await();
                    throw new IOException("late failure");
                } catch (InterruptedException e) {
                    // simulates a client that does not react to interruption
                }
            }
        });

        handler.initialize();
        assertTrue(pollStarted.await(5, TimeUnit.SECONDS));
        handler.dispose();
        disposed.countDown();
        real.shutdown();
        assertTrue(real.awaitTermination(5, TimeUnit.SECONDS));

        assertTrue(handler.failures.isEmpty());
    }

    @Test
    void refreshIntervalWithTrailingZerosIsAccepted() {
        TestHandler handler = handler(thing(new BigDecimal("30.0"), false), scheduler, null);

        handler.initialize();
        scheduler.runDueTasks();

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(Duration.ofSeconds(30), scheduler.nextDelay());
    }

    @Test
    void nothingIsPublishedAfterTheThingWasRemoved() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();
        int statusUpdatesBefore = statusUpdates.size();

        handler.getThing().setStatusInfo(status(ThingStatus.REMOVED));
        scheduler.advance(INTERVAL);

        assertEquals(statusUpdatesBefore, statusUpdates.size());
        assertEquals(List.of("data"), handler.published);
    }

    @Test
    void onlineIsReportedWhileARemovalWaitsForTheHandler() {
        // The framework keeps REMOVING when it initializes a handler after the removal has started, and asks the
        // handler to complete the removal once it reports ONLINE.
        TestHandler handler = handler();
        handler.initialize();
        handler.getThing().setStatusInfo(status(ThingStatus.REMOVING));

        scheduler.runDueTasks();

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(List.of("data"), handler.published);
    }

    @Test
    void timeoutAndExecutionExceptionsAreCommunicationErrors() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new TimeoutException("Total timeout 10000 ms elapsed");
        });
        handler.results.add(() -> {
            throw new ExecutionException(new ConnectException("Connection refused"));
        });
        handler.results.add(() -> "data");

        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("Total timeout 10000 ms elapsed", lastStatus().getDescription());

        scheduler.advance(INTERVAL);
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("Connection refused", lastStatus().getDescription());

        scheduler.advance(INTERVAL.multipliedBy(2));
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(List.of("TimeoutException:UNKNOWN", "ExecutionException:OFFLINE"), handler.failures);
    }

    @Test
    void initializeDoesNotFailWhenTheSchedulerIsShutDown() {
        ScheduledExecutorService real = realScheduler(1);
        real.shutdown();
        TestHandler handler = handler(thing(BigDecimal.TEN, false), real, null);

        assertDoesNotThrow(handler::initialize);
        assertEquals(0, handler.polls.get());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void defaultConstructorPollsOnTheSharedThingHandlerPool() throws InterruptedException {
        CountDownLatch published = new CountDownLatch(1);
        Thing thing = thing(BigDecimal.TEN, false);
        PollingThingHandler<String> handler = new PollingThingHandler<>(thing) {
            @Override
            protected String poll() {
                return "shared";
            }

            @Override
            protected void updateChannels(String data) {
                published.countDown();
            }

            @Override
            public void handleCommand(ChannelUID channelUID, Command command) {
            }
        };
        handler.setCallback(mock(ThingHandlerCallback.class));
        // the framework sets INITIALIZING before it calls initialize(); the mocked callback keeps that status
        thing.setStatusInfo(status(ThingStatus.INITIALIZING));

        handler.initialize();
        try {
            assertTrue(published.await(5, TimeUnit.SECONDS));
        } finally {
            handler.dispose();
        }
    }

    @Test
    void refreshCommandTriggersAnImmediatePoll() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();

        handler.handleCommand(new ChannelUID(THING_UID, "channel"), RefreshType.REFRESH);
        scheduler.runDueTasks();

        assertEquals(2, handler.polls.get());
        assertEquals(INTERVAL, scheduler.nextDelay());
    }

    @Test
    void refreshRequestsWhilePendingAreMerged() {
        TestHandler handler = handler();
        handler.initialize();
        scheduler.runDueTasks();

        for (int i = 0; i < 5; i++) {
            handler.handleCommand(new ChannelUID(THING_UID, "channel" + i), RefreshType.REFRESH);
        }
        scheduler.runDueTasks();

        assertEquals(2, handler.polls.get());
    }

    @Test
    void pollNowHasNoEffectWhenStopped() {
        TestHandler handler = handler();

        handler.handleCommand(new ChannelUID(THING_UID, "channel"), RefreshType.REFRESH);
        scheduler.runDueTasks();

        assertEquals(0, handler.polls.get());
    }

    @Test
    void bridgeOfflineAtInitializationDefersPollingUntilBridgeOnline() {
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.OFFLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);

        handler.initialize();
        scheduler.advance(Duration.ofHours(1));
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
        assertEquals(0, handler.polls.get());

        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));
        scheduler.runDueTasks();
        assertEquals(1, handler.polls.get());
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    void bridgeGoingOfflinePausesPolling() {
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        handler.initialize();
        scheduler.runDueTasks();

        bridge.setStatusInfo(status(ThingStatus.OFFLINE));
        handler.bridgeStatusChanged(status(ThingStatus.OFFLINE));
        scheduler.advance(Duration.ofHours(1));

        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());
        assertEquals(1, handler.polls.get());
    }

    @Test
    void bridgeOnlineDoesNotStartPollingAfterConfigurationErrorFromPoll() {
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        handler.results.add(() -> {
            throw new ConfigurationException("invalid credentials");
        });
        handler.initialize();
        scheduler.runDueTasks();

        bridge.setStatusInfo(status(ThingStatus.OFFLINE));
        handler.bridgeStatusChanged(status(ThingStatus.OFFLINE));
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));
        scheduler.advance(Duration.ofHours(1));

        assertEquals(1, handler.polls.get());
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("invalid credentials", lastStatus().getDescription());
    }

    @Test
    void bridgeStatusChangeWhileAConfigurationErrorFromPollIsReportedDoesNotRestartPolling() {
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        handler.results.add(() -> {
            throw new ConfigurationException("invalid credentials");
        });
        handler.initialize();
        onNextStatus = info -> {
            bridge.setStatusInfo(status(ThingStatus.OFFLINE));
            handler.bridgeStatusChanged(status(ThingStatus.OFFLINE));
            bridge.setStatusInfo(status(ThingStatus.ONLINE));
            handler.bridgeStatusChanged(status(ThingStatus.ONLINE));
        };

        scheduler.runDueTasks();
        scheduler.advance(Duration.ofHours(1));

        assertEquals(1, handler.polls.get());
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    void bridgeGoingOfflineWhileTheThingInitializesIsNoticed() {
        // The framework does not report bridge status changes to a Thing that is still INITIALIZING.
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        onNextStatus = info -> bridge.setStatusInfo(status(ThingStatus.OFFLINE));

        handler.initialize();
        scheduler.advance(Duration.ofHours(1));

        assertEquals(0, handler.polls.get());
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, lastStatus().getStatusDetail());

        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));
        scheduler.runDueTasks();
        assertEquals(1, handler.polls.get());
    }

    @Test
    void bridgeOnlineRacingWithDisposeDoesNotRestartPolling() {
        // The framework reports bridge status changes asynchronously, without the lock it holds for dispose().
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.OFFLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        handler.initialize();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        onNextStatus = info -> handler.dispose();

        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));

        assertNull(scheduler.nextDelay());

        handler.setThing(thing(BigDecimal.valueOf(20), true));
        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(1, handler.polls.get());
        assertEquals(Duration.ofSeconds(20), scheduler.nextDelay());
    }

    @Test
    void bridgeComingOnlineWhileTheThingInitializesIsNoticed() {
        // The framework does not report bridge status changes to a Thing that is still INITIALIZING.
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.OFFLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        onNextStatus = info -> bridge.setStatusInfo(status(ThingStatus.ONLINE));

        handler.initialize();
        scheduler.runDueTasks();

        assertEquals(1, handler.polls.get());
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    void lateBridgeOfflineNotificationDoesNotStopPollingAfterTheBridgeRecovered() {
        // The framework dispatches bridge notifications as independent tasks, so they may run out of order.
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        handler.initialize();
        scheduler.runDueTasks();

        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));
        handler.bridgeStatusChanged(status(ThingStatus.OFFLINE));
        scheduler.advance(Duration.ofSeconds(10));

        assertEquals(2, handler.polls.get());
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void pollOfANewGenerationWaitsForAStalePollThatIgnoresInterruption() throws InterruptedException {
        TestHandler handler = handler();
        CountDownLatch stalePollStarted = new CountDownLatch(1);
        CountDownLatch releaseStalePoll = new CountDownLatch(1);
        handler.results.add(() -> {
            stalePollStarted.countDown();
            while (true) {
                try {
                    releaseStalePoll.await();
                    return "stale";
                } catch (InterruptedException e) {
                    // simulates a client that does not react to interruption
                }
            }
        });
        handler.results.add(() -> "current");
        handler.initialize();
        Thread pollThread = new Thread(scheduler::runDueTasks, "stale-poll");
        pollThread.setDaemon(true);
        pollThread.start();
        assertTrue(stalePollStarted.await(5, TimeUnit.SECONDS));

        handler.dispose();
        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(1, handler.polls.get());

        releaseStalePoll.countDown();
        pollThread.join(5000);
        scheduler.runDueTasks();
        assertEquals(2, handler.polls.get());
        assertEquals(List.of("current"), handler.published);
    }

    @Test
    void failureOfAPollStoppedDuringOnPollFailedNeitherSetsTheStatusNorAffectsTheBackoff() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new IOException("unreachable");
        });
        handler.results.add(() -> {
            throw new IOException("still unreachable");
        });
        handler.results.add(() -> "data");
        handler.onPollFailedAction = () -> {
            handler.dispose();
            handler.initialize();
        };

        handler.initialize();
        scheduler.runDueTasks();

        assertFalse(statusUpdates.stream().anyMatch(info -> "unreachable".equals(info.getDescription())));
        assertEquals("still unreachable", lastStatus().getDescription());
        assertEquals(INTERVAL, scheduler.nextDelay());
    }

    @Test
    void pollStoppedWhileReportingOnlineDoesNotUpdateTheChannels() {
        TestHandler handler = handler();
        handler.results.add(() -> "data");
        handler.initialize();
        onNextStatus = info -> handler.dispose();

        scheduler.runDueTasks();

        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertTrue(handler.published.isEmpty());
        assertNull(scheduler.nextDelay());
    }

    @Test
    void errorThrownByPollIsReportedAsADefectAndPollingContinues() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new NoClassDefFoundError("org/example/Missing");
        });
        handler.results.add(() -> "data");
        handler.initialize();

        scheduler.runDueTasks();

        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, lastStatus().getStatusDetail());
        assertEquals("org/example/Missing", lastStatus().getDescription());
        assertTrue(handler.failures.isEmpty());
        assertEquals(INTERVAL, scheduler.nextDelay());

        scheduler.advance(INTERVAL);
        assertEquals(List.of("data"), handler.published);
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    void outOfMemoryErrorIsPassedToTheSchedulerAndPollingContinues() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new OutOfMemoryError("test");
        });
        handler.results.add(() -> "data");
        handler.initialize();

        assertThrows(OutOfMemoryError.class, scheduler::runDueTasks);
        assertEquals(INTERVAL, scheduler.nextDelay());

        scheduler.advance(INTERVAL);
        assertEquals(List.of("data"), handler.published);
    }

    @Test
    void errorThrownByUpdateChannelsKeepsTheThingOnlineAndPollingContinues() {
        TestHandler handler = handler();
        handler.results.add(() -> "first");
        handler.results.add(() -> "second");
        handler.updateChannelsError = new NoClassDefFoundError("org/example/Missing");
        handler.initialize();

        scheduler.runDueTasks();
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
        assertEquals(INTERVAL, scheduler.nextDelay());

        scheduler.advance(INTERVAL);
        assertEquals(List.of("first", "second"), handler.published);
        assertEquals(ThingStatus.ONLINE, lastStatus().getStatus());
    }

    @Test
    void errorThrownByOnPollFailedDoesNotKeepAConfigurationErrorFromStoppingPolling() {
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new ConfigurationException("invalid credentials");
        });
        handler.onPollFailedError = new NoClassDefFoundError("org/example/Missing");
        handler.initialize();

        scheduler.runDueTasks();

        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
        assertNull(scheduler.nextDelay());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void disposeFromAMethodSynchronizedOnTheHandlerDoesNotDeadlockWithAPollUpdatingTheStatus()
            throws InterruptedException {
        // as in a binding whose synchronized bridgeStatusChanged() or thingUpdated() calls dispose() and initialize()
        TestHandler handler = handler();
        handler.results.add(() -> {
            throw new IOException("unreachable");
        });
        handler.initialize();
        CountDownLatch monitorHeld = new CountDownLatch(1);
        CountDownLatch pollBlocked = new CountDownLatch(1);
        Thread disposer = new Thread(() -> {
            synchronized (handler) {
                monitorHeld.countDown();
                try {
                    pollBlocked.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                handler.dispose();
            }
        }, "disposer");
        disposer.setDaemon(true);
        disposer.start();
        assertTrue(monitorHeld.await(5, TimeUnit.SECONDS));
        Thread pollThread = new Thread(scheduler::runDueTasks, "poll");
        pollThread.setDaemon(true);
        pollThread.start();
        // the failed poll waits for the handler's monitor to update the status
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (pollThread.isAlive() && pollThread.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(Thread.State.BLOCKED, pollThread.getState());
        pollBlocked.countDown();

        disposer.join(5000);
        assertFalse(disposer.isAlive(), "dispose() deadlocked with the poll");
        pollThread.join(5000);
        assertFalse(pollThread.isAlive());
        assertFalse(statusUpdates.stream().anyMatch(info -> "unreachable".equals(info.getDescription())));
    }

    @Test
    void bridgeOnlineDoesNotStartPollingAfterConfigurationError() {
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        handler.initializeFailure = new ConfigurationException("host missing");
        handler.initialize();

        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));
        scheduler.advance(Duration.ofHours(1));

        assertEquals(0, handler.polls.get());
        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, lastStatus().getStatusDetail());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void disposeRacingWithInitializeLeavesPollingStopped() throws InterruptedException {
        // as with a binding that initializes itself again while the framework disposes it, or with an initialize()
        // that is still running after the framework's call timed out
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID).build();
        bridge.setStatusInfo(status(ThingStatus.ONLINE));
        TestHandler handler = handler(thing(BigDecimal.TEN, true), scheduler, bridge);
        Thread disposer = new Thread(handler::dispose, "disposer");
        disposer.setDaemon(true);
        handler.initializePollingAction = () -> {
            disposer.start();
            // dispose() has stopped polling and waits for initialize() to finish
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (disposer.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            assertEquals(Thread.State.BLOCKED, disposer.getState());
        };

        handler.initialize();
        disposer.join(5000);
        assertFalse(disposer.isAlive());
        handler.bridgeStatusChanged(status(ThingStatus.ONLINE));

        assertNull(scheduler.nextDelay());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void disposeInterruptsAPollThatHoldsTheHandlersMonitor() throws InterruptedException {
        // as in a binding whose poll() is synchronized to share a connection with handleCommand()
        ScheduledExecutorService real = realScheduler(1);
        CountDownLatch pollStarted = new CountDownLatch(1);
        CountDownLatch pollInterrupted = new CountDownLatch(1);
        TestHandler handler = handler(thing(BigDecimal.TEN, false), real, null);
        handler.results.add(() -> {
            synchronized (handler) {
                pollStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                    return "never";
                } catch (InterruptedException e) {
                    pollInterrupted.countDown();
                    throw e;
                }
            }
        });
        handler.initialize();
        assertTrue(pollStarted.await(5, TimeUnit.SECONDS));

        Thread disposer = new Thread(handler::dispose, "disposer");
        disposer.setDaemon(true);
        disposer.start();
        disposer.join(5000);

        assertFalse(disposer.isAlive(), "dispose() waited for the poll instead of interrupting it");
        assertTrue(pollInterrupted.await(5, TimeUnit.SECONDS));
        real.shutdownNow();
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void disposeInterruptsRunningPollAndDiscardsItsResult() throws InterruptedException {
        ScheduledExecutorService real = realScheduler(1);
        CountDownLatch pollStarted = new CountDownLatch(1);
        CountDownLatch pollFinished = new CountDownLatch(1);
        TestHandler handler = handler(thing(BigDecimal.TEN, false), real, null);
        handler.results.add(() -> {
            pollStarted.countDown();
            try {
                new CountDownLatch(1).await();
                return "never";
            } finally {
                pollFinished.countDown();
            }
        });

        handler.initialize();
        assertTrue(pollStarted.await(5, TimeUnit.SECONDS));
        handler.dispose();
        assertTrue(pollFinished.await(5, TimeUnit.SECONDS));
        int statusUpdatesAfterDispose = statusUpdates.size();

        assertTrue(handler.published.isEmpty());
        real.shutdown();
        assertTrue(real.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(statusUpdatesAfterDispose, statusUpdates.size());
        assertEquals(ThingStatus.UNKNOWN, lastStatus().getStatus());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void resultOfPollThatIgnoresInterruptionIsDiscardedAfterDispose() throws InterruptedException {
        ScheduledExecutorService real = realScheduler(1);
        CountDownLatch pollStarted = new CountDownLatch(1);
        CountDownLatch disposed = new CountDownLatch(1);
        TestHandler handler = handler(thing(BigDecimal.TEN, false), real, null);
        handler.results.add(() -> {
            pollStarted.countDown();
            while (true) {
                try {
                    disposed.await();
                    return "stale";
                } catch (InterruptedException e) {
                    // simulates a client that does not react to interruption
                }
            }
        });

        handler.initialize();
        assertTrue(pollStarted.await(5, TimeUnit.SECONDS));
        handler.dispose();
        disposed.countDown();
        real.shutdown();
        assertTrue(real.awaitTermination(5, TimeUnit.SECONDS));

        assertTrue(handler.published.isEmpty());
        assertEquals(ThingStatus.UNKNOWN, lastStatus().getStatus());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void refreshDuringRunningPollRunsExactlyOneMorePollAndPollsNeverOverlap() throws InterruptedException {
        ScheduledExecutorService real = realScheduler(4);
        CountDownLatch firstPollStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstPoll = new CountDownLatch(1);
        CountDownLatch bothPublished = new CountDownLatch(2);
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        TestHandler handler = handler(thing(BigDecimal.valueOf(3600), false), real, null);
        handler.publishedLatch = bothPublished;
        handler.results.add(() -> {
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            firstPollStarted.countDown();
            releaseFirstPoll.await();
            concurrent.decrementAndGet();
            return "first";
        });
        handler.results.add(() -> {
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            concurrent.decrementAndGet();
            return "second";
        });

        handler.initialize();
        assertTrue(firstPollStarted.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 5; i++) {
            handler.handleCommand(new ChannelUID(THING_UID, "channel"), RefreshType.REFRESH);
        }
        releaseFirstPoll.countDown();
        assertTrue(bothPublished.await(5, TimeUnit.SECONDS));
        handler.dispose();
        real.shutdown();
        assertTrue(real.awaitTermination(5, TimeUnit.SECONDS));

        assertEquals(2, handler.polls.get());
        assertEquals(1, maxConcurrent.get());
        assertEquals(List.of("first", "second"), handler.published);
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void stalePollThatIgnoresInterruptionDelaysTheNextGenerationAndRefreshIsNotLost() throws InterruptedException {
        ScheduledExecutorService real = realScheduler(4);
        CountDownLatch stalePollStarted = new CountDownLatch(1);
        CountDownLatch releaseStalePoll = new CountDownLatch(1);
        CountDownLatch currentPollStarted = new CountDownLatch(1);
        CountDownLatch releaseCurrentPoll = new CountDownLatch(1);
        CountDownLatch twoPublished = new CountDownLatch(2);
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        TestHandler handler = handler(thing(BigDecimal.valueOf(3600), false), real, null);
        handler.publishedLatch = twoPublished;
        handler.results.add(() -> {
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            stalePollStarted.countDown();
            try {
                while (true) {
                    try {
                        releaseStalePoll.await();
                        return "stale";
                    } catch (InterruptedException e) {
                        // simulates a client that does not react to interruption
                    }
                }
            } finally {
                concurrent.decrementAndGet();
            }
        });
        handler.results.add(() -> {
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            currentPollStarted.countDown();
            releaseCurrentPoll.await();
            concurrent.decrementAndGet();
            return "current";
        });
        handler.results.add(() -> {
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            concurrent.decrementAndGet();
            return "refreshed";
        });

        handler.initialize();
        assertTrue(stalePollStarted.await(5, TimeUnit.SECONDS));
        handler.dispose();
        handler.initialize();
        releaseStalePoll.countDown();
        assertTrue(currentPollStarted.await(5, TimeUnit.SECONDS));

        handler.handleCommand(new ChannelUID(THING_UID, "channel"), RefreshType.REFRESH);
        releaseCurrentPoll.countDown();
        assertTrue(twoPublished.await(5, TimeUnit.SECONDS));
        handler.dispose();
        real.shutdown();
        assertTrue(real.awaitTermination(5, TimeUnit.SECONDS));

        assertEquals(1, maxConcurrent.get());
        assertEquals(List.of("current", "refreshed"), handler.published);
    }
}
