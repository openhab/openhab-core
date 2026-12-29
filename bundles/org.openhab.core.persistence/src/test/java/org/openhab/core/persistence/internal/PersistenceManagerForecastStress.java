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

import static java.util.Objects.requireNonNull;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.common.SafeCaller;
import org.openhab.core.common.SafeCallerBuilder;
import org.openhab.core.internal.scheduler.SchedulerImpl;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistenceItemConfiguration;
import org.openhab.core.persistence.config.PersistenceAllConfig;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.scheduler.CronScheduler;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.service.ReadyService;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

/**
 * The {@link PersistenceManagerForecastStress} is a stress test for the forecast job chain of the
 * {@link PersistenceManagerImpl}. Several threads add and replace time series while forecasts are applied and the
 * persistence service is slow and fails now and then. Afterwards, every persisted forecast must have been applied.
 * <p>
 * It depends on real time and is therefore not part of the build: its name does not match the pattern for unit tests.
 * Run it manually in the IDE or in the root folder of the repository with
 *
 * <pre>
 * mvn test -pl :org.openhab.core.persistence -am -Dtest=PersistenceManagerForecastStress
 *     -Dsurefire.failIfNoSpecifiedTests=false -Dstress.seconds=60
 * </pre>
 *
 * @author Bernd Weymann - Initial contribution
 */
@NonNullByDefault
public class PersistenceManagerForecastStress {
    private static final int ITEMS = 30;
    private static final int THREADS = 8;
    // the scheduler never waits less than 100 ms, so closer forecasts are skipped by design.
    private static final int SLOT_MS = 300;
    private static final int CHAOS_MS = 2500;
    private static final int SENTINEL_MS = 5700;
    private static final int TOO_LATE_MS = 6600;

    private record Applied(long time, String value) {
    }

    // the duration is configurable, so the default timeout for tests of 15 minutes must not apply
    @Test
    @Timeout(value = 1, unit = TimeUnit.DAYS)
    public void persistedForecastsAreAppliedUnderLoad() throws Exception {
        long seconds = requireNonNull(Long.getLong("stress.seconds", 60));
        // the injected failures would flood the log
        ((Logger) LoggerFactory.getLogger(PersistenceManagerImpl.class)).setLevel(Level.OFF);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        Scheduler scheduler = new SchedulerImpl();
        AtomicLong sequence = new AtomicLong();
        LongAdder series = new LongAdder();
        int rounds = 0, checked = 0, lost = 0, stale = 0, afterRemoval = 0;
        long failures = 0;

        while (System.nanoTime() < end) {
            rounds++;
            TestService service = new TestService();
            PersistenceManagerImpl manager = createManager(scheduler);
            manager.addPersistenceService(service);
            manager.added(new PersistenceServiceConfiguration(service.getId(),
                    List.of(new PersistenceItemConfiguration(List.of(new PersistenceAllConfig()),
                            List.of(PersistenceStrategy.Globals.FORECAST), List.of())),
                    Map.of(), List.of(), List.of()));

            // every item gets two forecasts that are never replaced: one before and one after the service is removed
            Instant start = Instant.now();
            List<StringItem> items = new ArrayList<>();
            Map<String, Queue<Applied>> applied = new HashMap<>();
            for (int i = 0; i < ITEMS; i++) {
                Queue<Applied> queue = new ConcurrentLinkedQueue<>();
                StringItem item = new StringItem("item" + i) {
                    @Override
                    public void setState(State state, @Nullable State lastState,
                            @Nullable ZonedDateTime lastStateUpdate, @Nullable ZonedDateTime lastStateChange,
                            @Nullable String source) {
                        queue.add(new Applied(System.currentTimeMillis(), state.toString()));
                        super.setState(state, lastState, lastStateUpdate, lastStateChange, source);
                    }
                };
                items.add(item);
                applied.put(item.getName(), queue);
                TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
                timeSeries.add(start.plusMillis(SENTINEL_MS + i), new StringType("sentinel"));
                timeSeries.add(start.plusMillis(TOO_LATE_MS + i), new StringType("tooLate"));
                manager.timeSeriesUpdated(item, timeSeries);
            }

            // phase 1: chaos
            service.chaos = true;
            long chaosEnd = System.currentTimeMillis() + CHAOS_MS;
            ExecutorService executor = Executors.newFixedThreadPool(THREADS);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                futures.add(executor.submit(() -> {
                    ThreadLocalRandom random = ThreadLocalRandom.current();
                    while (System.currentTimeMillis() < chaosEnd) {
                        StringItem item = items.get(random.nextInt(ITEMS));
                        TimeSeries timeSeries = new TimeSeries(
                                random.nextInt(5) < 2 ? TimeSeries.Policy.ADD : TimeSeries.Policy.REPLACE);
                        long slot = Duration.between(start, Instant.now()).toMillis() / SLOT_MS;
                        int span = random.nextBoolean() ? 3 : 9;
                        for (int i = random.nextInt(4); i >= 0; i--) {
                            timeSeries.add(
                                    start.plusMillis(Math.min(17, slot + random.nextInt(-1, span)) * SLOT_MS + 7),
                                    new StringType("v" + sequence.incrementAndGet()));
                        }
                        manager.timeSeriesUpdated(item, timeSeries);
                        series.increment();
                    }
                }));
            }
            executor.shutdown();
            assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS), "threads do not finish, possible deadlock");
            for (Future<?> future : futures) {
                // fails if an exception was thrown in the thread
                future.get();
            }
            service.chaos = false;
            failures += service.failures.get();

            // phase 2: no more changes, all persisted forecasts have to be applied
            long quiet = System.currentTimeMillis() + 250;
            sleepUntil(start.plusMillis(SENTINEL_MS + ITEMS + 350));
            manager.removePersistenceService(service);
            long removed = System.currentTimeMillis();
            for (StringItem item : items) {
                Map<String, Long> persisted = new LinkedHashMap<>();
                service.states(item.getName())
                        .forEach((time, state) -> persisted.put(state.toString(), time.toEpochMilli()));
                Set<String> values = new HashSet<>();
                for (Applied a : requireNonNull(applied.get(item.getName()))) {
                    values.add(a.value);
                    if (a.time > quiet && !persisted.containsKey(a.value)) {
                        stale++;
                        System.out.println("STALE " + item.getName() + " " + a.value);
                    }
                }
                for (Map.Entry<String, Long> entry : persisted.entrySet()) {
                    if (entry.getValue() > quiet && entry.getValue() < removed - 250) {
                        checked++;
                        if (!values.contains(entry.getKey())) {
                            lost++;
                            System.out.println("LOST " + item.getName() + " " + entry.getKey());
                        }
                    }
                }
            }

            // phase 3: nothing may be applied after the service has been removed
            sleepUntil(start.plusMillis(TOO_LATE_MS + ITEMS + 300));
            for (StringItem item : items) {
                if ("tooLate".equals(item.getState().toString())) {
                    afterRemoval++;
                }
            }
        }
        System.out.printf("RESULT rounds=%d series=%d failures=%d checked=%d lost=%d stale=%d afterRemoval=%d%n",
                rounds, series.sum(), failures, checked, lost, stale, afterRemoval);
        assertThat("persisted forecasts that were not applied", lost, is(0));
        assertThat("replaced forecasts that were applied", stale, is(0));
        assertThat("forecasts that were applied after the service was removed", afterRemoval, is(0));
    }

    private static void sleepUntil(Instant time) throws InterruptedException {
        Thread.sleep(Math.max(0, Duration.between(Instant.now(), time).toMillis()));
    }

    private static PersistenceManagerImpl createManager(Scheduler scheduler) {
        return new PersistenceManagerImpl(mock(CronScheduler.class), scheduler, mock(ItemRegistry.class),
                new DirectCaller(), mock(ReadyService.class), mock(PersistenceServiceConfigurationRegistry.class));
    }

    /**
     * Calls the service directly, so timeouts and retries are not covered.
     */
    private static class DirectCaller implements SafeCaller {
        @Override
        public <T> SafeCallerBuilder<@NonNull T> create(T target, Class<T> interfaceType) {
            return new DirectCallerBuilder<>(target);
        }
    }

    private record DirectCallerBuilder<@NonNull T>(T target) implements SafeCallerBuilder<T> {
        @Override
        public T build() {
            return target;
        }

        @Override
        public SafeCallerBuilder<T> withTimeout(long timeout) {
            return this;
        }

        @Override
        public SafeCallerBuilder<T> withIdentifier(Object identifier) {
            return this;
        }

        @Override
        public SafeCallerBuilder<T> onException(Consumer<Throwable> exceptionHandler) {
            return this;
        }

        @Override
        public SafeCallerBuilder<T> onTimeout(Runnable timeoutHandler) {
            return this;
        }

        @Override
        public SafeCallerBuilder<T> withAsync() {
            return this;
        }
    }

    /**
     * In-memory service that delays all calls randomly and lets some remove and store calls fail.
     */
    private static class TestService implements ModifiablePersistenceService {
        private final Map<String, NavigableMap<Instant, State>> states = new ConcurrentHashMap<>();
        private final AtomicLong failures = new AtomicLong();
        private volatile boolean chaos;

        NavigableMap<Instant, State> states(String itemName) {
            return requireNonNull(states.computeIfAbsent(itemName, name -> new ConcurrentSkipListMap<>()));
        }

        void disturb(int failurePercentage) {
            if (!chaos) {
                return;
            }
            ThreadLocalRandom random = ThreadLocalRandom.current();
            if (random.nextInt(3) == 0) {
                try {
                    Thread.sleep(random.nextInt(random.nextInt(10) == 0 ? 60 : 6));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (random.nextInt(100) < failurePercentage) {
                failures.incrementAndGet();
                throw new IllegalStateException("injected failure");
            }
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state, @Nullable String alias) {
            disturb(3);
            states(item.getName()).put(date.toInstant(), state);
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state) {
            store(item, date, state, null);
        }

        @Override
        public boolean remove(FilterCriteria filter) {
            disturb(8);
            states(requireNonNull(filter.getItemName())).subMap(requireNonNull(filter.getBeginDate()).toInstant(), true,
                    requireNonNull(filter.getEndDate()).toInstant(), true).clear();
            return true;
        }

        @Override
        public Iterable<HistoricItem> query(FilterCriteria filter) {
            String itemName = requireNonNull(filter.getItemName());
            NavigableMap<Instant, State> selected = states(itemName);
            ZonedDateTime begin = filter.getBeginDate();
            if (begin != null) {
                selected = selected.tailMap(begin.toInstant(), true);
            }
            ZonedDateTime end = filter.getEndDate();
            if (end != null) {
                selected = selected.headMap(end.toInstant(), true);
            }
            if (filter.getOrdering() == FilterCriteria.Ordering.DESCENDING) {
                selected = selected.descendingMap();
            }
            List<HistoricItem> result = new ArrayList<>();
            selected.forEach((time, state) -> result.add(new HistoricItem() {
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
            }));
            // delay after reading, so that the result can be outdated when it is returned
            disturb(0);
            return result;
        }

        @Override
        public String getId() {
            return "stress";
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return "stress";
        }

        @Override
        public void store(Item item) {
        }

        @Override
        public void store(Item item, @Nullable String alias) {
        }

        @Override
        public List<PersistenceStrategy> getSuggestedStrategies() {
            return List.of();
        }
    }
}
