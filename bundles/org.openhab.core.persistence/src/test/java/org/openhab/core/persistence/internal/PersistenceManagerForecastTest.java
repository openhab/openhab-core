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
package org.openhab.core.persistence.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.common.SafeCaller;
import org.openhab.core.common.SafeCallerBuilder;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistedItem;
import org.openhab.core.persistence.PersistenceItemConfiguration;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.persistence.config.PersistenceAllConfig;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.scheduler.CronScheduler;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.scheduler.SchedulerRunnable;
import org.openhab.core.service.ReadyService;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.openhab.core.types.UnDefType;

/**
 * The {@link PersistenceManagerForecastTest} contains tests for the forecast job chain of the
 * {@link PersistenceManagerImpl}. Time and scheduler are controlled by the tests.
 *
 * @author Bernd Weymann - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class PersistenceManagerForecastTest {
    private static final Instant NOW = Instant.parse("2026-01-15T10:00:00Z");
    private static final String ITEM_NAME = "testItem";

    private @Mock @NonNullByDefault({}) CronScheduler cronSchedulerMock;
    private @Mock @NonNullByDefault({}) Scheduler schedulerMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;
    private @Mock @NonNullByDefault({}) SafeCaller safeCallerMock;
    private @Mock @NonNullByDefault({}) SafeCallerBuilder<@NonNull QueryablePersistenceService> safeCallerBuilderMock;
    private @Mock @NonNullByDefault({}) ReadyService readyServiceMock;
    private @Mock @NonNullByDefault({}) PersistenceServiceConfigurationRegistry configurationRegistryMock;

    private final MutableClock clock = new MutableClock(NOW);
    private final TestService service = new TestService(clock);
    private final StringItem item = new StringItem(ITEM_NAME);
    private final List<Job> jobs = new ArrayList<>();

    private @NonNullByDefault({}) PersistenceManagerImpl manager;

    @BeforeEach
    public void setUp() {
        when(itemRegistryMock.get(ITEM_NAME)).thenReturn(item);
        when(safeCallerMock.create(service, QueryablePersistenceService.class)).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onTimeout(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onException(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.build()).thenReturn(service);
        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            Instant time = i.getArgument(1);
            ScheduledCompletableFuture<?> future = mock(ScheduledCompletableFuture.class);
            when(future.getScheduledTime()).thenReturn(time.atZone(ZoneId.systemDefault()));
            jobs.add(new Job(i.getArgument(0), time, future));
            return future;
        });

        manager = new PersistenceManagerImpl(cronSchedulerMock, schedulerMock, itemRegistryMock, safeCallerMock,
                readyServiceMock, configurationRegistryMock, clock);
        manager.addPersistenceService(service);
        configure(PersistenceStrategy.Globals.FORECAST);
    }

    @Test
    public void forecastChainContinuesWhenReplacementFailsBeforeRemoval() throws Exception {
        add(2000);
        service.beforeRemove = () -> {
            throw new IllegalStateException("remove failed");
        };

        replace(1000, 3000);
        assertThat(pendingForecasts(), is(empty()));
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(2000)));
    }

    @Test
    public void onlyPersistedForecastIsScheduledWhenReplacementFailsPartially() throws Exception {
        add(2000);
        service.failingStore = at(3000);

        replace(1000, 3000);
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void replacedForecastIsNotScheduledWhenReplacementFailsAfterRemoval() throws Exception {
        add(2000);
        service.failingStore = at(1000);

        replace(1000, 3000);
        runDueJobs();

        assertThat(pendingForecasts(), is(empty()));
    }

    @Test
    public void failedReplacementDoesNotQueryInCallingThread() {
        add(2000);
        service.failingStore = at(1000);
        service.queries = 0;

        replace(1000, 3000);

        assertThat(service.queries, is(0));
    }

    @Test
    public void forecastChainContinuesWhenServiceIsTemporarilyUnavailable() throws Exception {
        add(2000);
        service.beforeRemove = () -> {
            throw new IllegalStateException("remove failed");
        };
        service.unavailable = true;
        replace(1000, 3000);
        runDueJobs();
        assertThat(pendingForecasts(), is(empty()));

        // the failed query is retried
        service.unavailable = false;
        clock.set(at(60));
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(2000)));
    }

    @Test
    public void forecastDueDuringFailedReplacementIsApplied() throws Exception {
        add(100, 5000);
        service.beforeRemove = () -> {
            clock.set(at(200));
            throw new IllegalStateException("remove failed");
        };

        replace(50, 3000);
        runDueJobs();

        assertThat(item.getState(), is(state(100)));
        assertThat(pendingForecasts(), contains(at(5000)));
    }

    @Test
    public void forecastChainContinuesWhenReplacementEndsAfterItsLastEntry() throws Exception {
        add(100, 5000);
        service.afterStore = () -> clock.set(at(200));

        replace(50, 100);
        runDueJobs();

        assertThat(item.getState(), is(state(100)));
        assertThat(pendingForecasts(), contains(at(5000)));
    }

    @Test
    public void replacedForecastIsNotApplied() throws Exception {
        add(2000);
        Job replaced = jobs.getFirst();

        replace(1000, 3000);
        replaced.runnable.run();

        verify(replaced.future).cancel(true);
        assertThat(item.getState(), is(UnDefType.NULL));
        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void pendingForecastIsUpdatedWhenItsValueIsOverwritten() throws Exception {
        add(100);
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(at(100), new StringType("updated"));

        manager.timeSeriesUpdated(item, timeSeries);
        clock.set(at(100));
        runDueJobs();

        assertThat(item.getState(), is(new StringType("updated")));
    }

    @Test
    public void forecastIsNotAppliedAgainWhenItsJobRunsEarly() throws Exception {
        add(100, 3000);
        // the scheduler truncates delays to milliseconds
        clock.set(at(100).minusNanos(500_000));

        Job job = jobs.getFirst();
        job.done[0] = true;
        job.runnable.run();

        assertThat(item.getState(), is(state(100)));
        assertThat(pendingForecasts(), contains(at(3000)));
    }

    @Test
    public void forecastOfRemovedItemIsNotApplied() throws Exception {
        add(2000);

        manager.removed(item);
        jobs.getFirst().runnable.run();

        assertThat(item.getState(), is(UnDefType.NULL));
        assertThat(jobs, hasSize(1));
    }

    @Test
    public void forecastReplacedWhileQueryingIsNotScheduled() throws Exception {
        add(100, 2000);
        clock.set(at(100));
        // the replacement removes the forecast after it has been read
        service.afterNextQuery = () -> replace(50, 3000);

        runDueJobs();

        assertThat(pendingForecasts(), contains(at(3000)));
        assertThat(jobs.stream().map(Job::time).toList(), not(hasItem(at(2000))));
    }

    @Test
    public void forecastChainContinuesWhenPastIsReplacedWhileQuerying() throws Exception {
        add(100, 5000);
        clock.set(at(100));
        service.afterNextQuery = () -> replace(-2000, -1000);

        runDueJobs();

        assertThat(pendingForecasts(), contains(at(5000)));
    }

    @Test
    public void earlierForecastWinsWhenLaterRangeIsReplacedWhileQuerying() throws Exception {
        add(100, 1000, 3000);
        clock.set(at(100));
        service.afterNextQuery = () -> replace(2000, 4000);

        runDueJobs();

        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void earlierForecastAddedWhileQueryingIsKept() throws Exception {
        add(100, 3000);
        clock.set(at(100));
        service.afterNextQuery = () -> add(1000);

        runDueJobs();

        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void forecastScheduledDuringReplacementIsReplaced() throws Exception {
        add(100, 2000);
        clock.set(at(100));
        // the previous forecast is applied and the next one is scheduled right before the range is removed
        service.beforeRemove = () -> {
            service.beforeRemove = () -> {
            };
            runDueJobs();
            assertThat(pendingForecasts(), contains(at(2000)));
            clock.set(at(200));
        };

        replace(150, 3000);

        assertThat(pendingForecasts(), contains(at(3000)));
    }

    @Test
    public void forecastAddedDuringReplacementIsKept() throws Exception {
        // the forecast is added after the range has been removed, but before the replacement is finished
        service.afterStore = () -> {
            service.afterStore = () -> {
            };
            add(1000);
        };

        replace(-10, 3000);
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void persistedForecastIsScheduledWhenAddingFailsPartially() throws Exception {
        add(5000);
        service.failingStore = at(3000);

        add(1000, 3000);
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void persistedForecastIsScheduledWhenReplacementOfOtherRangeFailsPartially() throws Exception {
        add(5000);
        service.failingStore = at(3000);

        replace(1000, 3000);
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(1000)));
    }

    @Test
    public void addedForecastIsNotScheduledWhenItIsReplacedConcurrently() throws Exception {
        // the replacement removes the added forecast before it is scheduled
        service.afterNextAdd = () -> replace(-10, 3000);

        add(2000);
        runDueJobs();

        assertThat(pendingForecasts(), contains(at(3000)));
    }

    @Test
    public void persistedValueIsAppliedWhenForecastIsOverwrittenConcurrently() throws Exception {
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(at(1000), new StringType("persisted"));
        // the forecast is overwritten before it is scheduled
        service.afterNextAdd = () -> manager.timeSeriesUpdated(item, timeSeries);

        add(1000);
        runDueJobs();
        clock.set(at(1000));
        runDueJobs();

        assertThat(item.getState(), is(new StringType("persisted")));
    }

    @Test
    public void forecastIsNotRecoveredAfterServiceRemoval() throws Exception {
        add(2000);
        service.failingStore = at(3000);
        replace(1000, 3000);

        manager.removePersistenceService(service);
        runDueJobs();

        assertThat(pendingForecasts(), is(empty()));
    }

    @Test
    public void forecastIsNotRecoveredWhenServiceIsRemovedDuringReplacement() throws Exception {
        add(2000);
        service.beforeRemove = () -> {
            manager.removePersistenceService(service);
            throw new IllegalStateException("remove failed");
        };

        replace(1000, 3000);
        runDueJobs();

        assertThat(pendingForecasts(), is(empty()));
    }

    @Test
    public void forecastChainEndsWhenStrategyIsRemovedWhileQuerying() throws Exception {
        add(100, 3000);
        clock.set(at(100));
        service.afterNextQuery = () -> configure(PersistenceStrategy.Globals.UPDATE);

        runDueJobs();

        assertThat(pendingForecasts(), is(empty()));
    }

    @Test
    public void forecastChainContinuesWhenForecastCannotBeApplied() throws Exception {
        StringItem failingItem = new StringItem(ITEM_NAME) {
            @Override
            public void setState(State state, @Nullable State lastState, @Nullable ZonedDateTime lastStateUpdate,
                    @Nullable ZonedDateTime lastStateChange, @Nullable String source) {
                throw new IllegalStateException("state not accepted");
            }
        };
        manager.timeSeriesUpdated(failingItem, timeSeries(TimeSeries.Policy.ADD, 100, 3000));
        clock.set(at(100));

        runDueJobs();

        assertThat(pendingForecasts(), contains(at(3000)));
    }

    @Test
    public void schedulerIsNotCalledWhileHoldingForecastLock() throws Exception {
        List<Boolean> blocked = new ArrayList<>();
        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            Instant time = i.getArgument(1);
            ScheduledCompletableFuture<?> future = mock(ScheduledCompletableFuture.class);
            when(future.getScheduledTime()).thenReturn(time.atZone(ZoneId.systemDefault()));
            when(future.cancel(anyBoolean())).thenAnswer(c -> blocked.add(isForecastLockHeld()));
            blocked.add(isForecastLockHeld());
            jobs.add(new Job(i.getArgument(0), time, future));
            return future;
        });

        add(100, 3000);
        add(50);
        replace(20, 60);
        clock.set(at(20));
        runDueJobs();

        assertThat(blocked, hasSize(greaterThanOrEqualTo(6)));
        assertThat(blocked, everyItem(is(false)));
    }

    /**
     * Removing an unknown item only acquires the forecast lock, so it blocks if another thread holds it.
     */
    private boolean isForecastLockHeld() throws InterruptedException {
        Thread thread = new Thread(() -> manager.removed(new StringItem("unknownItem")));
        thread.setDaemon(true);
        thread.start();
        thread.join(Duration.ofSeconds(5).toMillis());
        return thread.isAlive();
    }

    private void configure(PersistenceStrategy strategy) {
        manager.added(new PersistenceServiceConfiguration(TestService.ID, List.of(
                new PersistenceItemConfiguration(List.of(new PersistenceAllConfig()), List.of(strategy), List.of())),
                Map.of(), List.of(), List.of()));
    }

    private void add(long... seconds) {
        manager.timeSeriesUpdated(item, timeSeries(TimeSeries.Policy.ADD, seconds));
    }

    private void replace(long... seconds) {
        manager.timeSeriesUpdated(item, timeSeries(TimeSeries.Policy.REPLACE, seconds));
    }

    private static TimeSeries timeSeries(TimeSeries.Policy policy, long... seconds) {
        TimeSeries timeSeries = new TimeSeries(policy);
        for (long second : seconds) {
            timeSeries.add(at(second), state(second));
        }
        return timeSeries;
    }

    private static Instant at(long seconds) {
        return NOW.plusSeconds(seconds);
    }

    private static State state(long seconds) {
        return new StringType("state" + seconds);
    }

    /**
     * Runs all jobs that are due, including the ones that are scheduled by these jobs.
     */
    private void runDueJobs() {
        for (int i = 0; i < jobs.size(); i++) {
            Job job = jobs.get(i);
            if (!job.done[0] && !isCancelled(job) && !job.time.isAfter(clock.instant())) {
                job.done[0] = true;
                assertDoesNotThrow(job.runnable::run);
            }
        }
    }

    /**
     * Returns the times of all jobs that are neither done, cancelled nor due.
     */
    private List<Instant> pendingForecasts() {
        return jobs.stream().filter(job -> !job.done[0] && !isCancelled(job) && job.time.isAfter(at(60)))
                .filter(job -> job.time.isAfter(clock.instant())).map(Job::time).toList();
    }

    private static boolean isCancelled(Job job) {
        return mockingDetails(job.future).getInvocations().stream()
                .anyMatch(invocation -> "cancel".equals(invocation.getMethod().getName()));
    }

    private record Job(SchedulerRunnable runnable, Instant time, ScheduledCompletableFuture<?> future, boolean[] done) {
        Job(SchedulerRunnable runnable, Instant time, ScheduledCompletableFuture<?> future) {
            this(runnable, time, future, new boolean[1]);
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(@Nullable ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static class TestService implements ModifiablePersistenceService {
        static final String ID = "testService";

        private final Clock clock;
        private final NavigableMap<Instant, State> states = new ConcurrentSkipListMap<>();

        Runnable beforeRemove = () -> {
        };
        Runnable afterStore = () -> {
        };
        @Nullable
        Runnable afterNextQuery;
        @Nullable
        Runnable afterNextAdd;
        @Nullable
        Instant failingStore;
        boolean unavailable;
        int queries;

        TestService(Clock clock) {
            this.clock = clock;
        }

        @Override
        public void store(Item item, TimeSeries timeSeries, @Nullable String alias) {
            ModifiablePersistenceService.super.store(item, timeSeries, alias);
            if (timeSeries.getPolicy() == TimeSeries.Policy.REPLACE) {
                afterStore.run();
            } else {
                Runnable callback = afterNextAdd;
                afterNextAdd = null;
                if (callback != null) {
                    callback.run();
                }
            }
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state) {
            store(item, date, state, null);
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state, @Nullable String alias) {
            if (date.toInstant().equals(failingStore)) {
                throw new IllegalStateException("store failed");
            }
            states.put(date.toInstant(), state);
        }

        @Override
        public boolean remove(FilterCriteria filter) throws IllegalArgumentException {
            beforeRemove.run();
            ZonedDateTime begin = filter.getBeginDate();
            ZonedDateTime end = filter.getEndDate();
            if (begin == null || end == null) {
                throw new IllegalArgumentException();
            }
            states.subMap(begin.toInstant(), true, end.toInstant(), true).clear();
            return true;
        }

        // like the safe caller, returns null if the service fails
        @Override
        @NonNullByDefault({})
        public Iterable<HistoricItem> query(FilterCriteria filter) {
            queries++;
            ZonedDateTime begin = filter.getBeginDate();
            List<HistoricItem> result = unavailable || begin == null ? null
                    : states.tailMap(begin.toInstant(), true).entrySet().stream()
                            .map(entry -> historicItem(entry.getKey(), entry.getValue())).toList();
            Runnable callback = afterNextQuery;
            afterNextQuery = null;
            if (callback != null) {
                callback.run();
            }
            return result;
        }

        @Override
        public @Nullable PersistedItem persistedItem(String itemName, @Nullable String alias) {
            Map.@Nullable Entry<Instant, State> entry = states.floorEntry(clock.instant());
            if (entry == null) {
                return null;
            }
            Instant time = entry.getKey();
            State state = entry.getValue();
            return new PersistedItem() {
                @Override
                public ZonedDateTime getTimestamp() {
                    return time.atZone(ZoneId.systemDefault());
                }

                @Override
                public State getState() {
                    return state;
                }

                @Override
                public String getName() {
                    return itemName;
                }

                @Override
                public @Nullable ZonedDateTime getLastStateChange() {
                    return null;
                }

                @Override
                public @Nullable State getLastState() {
                    return null;
                }
            };
        }

        private static HistoricItem historicItem(Instant time, State state) {
            return new HistoricItem() {
                @Override
                public ZonedDateTime getTimestamp() {
                    return time.atZone(ZoneId.systemDefault());
                }

                @Override
                public State getState() {
                    return state;
                }

                @Override
                public String getName() {
                    return ITEM_NAME;
                }
            };
        }

        @Override
        public String getId() {
            return ID;
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return ID;
        }

        @Override
        public void store(Item item) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void store(Item item, @Nullable String alias) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PersistenceStrategy> getSuggestedStrategies() {
            return List.of();
        }
    }
}
