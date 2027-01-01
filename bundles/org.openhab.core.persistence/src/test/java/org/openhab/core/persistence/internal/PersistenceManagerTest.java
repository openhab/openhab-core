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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.common.SafeCaller;
import org.openhab.core.common.SafeCallerBuilder;
import org.openhab.core.items.GroupFunction;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistedItem;
import org.openhab.core.persistence.PersistenceItemConfiguration;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.persistence.config.PersistenceAllConfig;
import org.openhab.core.persistence.config.PersistenceConfig;
import org.openhab.core.persistence.config.PersistenceGroupConfig;
import org.openhab.core.persistence.config.PersistenceGroupExcludeConfig;
import org.openhab.core.persistence.config.PersistenceItemConfig;
import org.openhab.core.persistence.config.PersistenceItemExcludeConfig;
import org.openhab.core.persistence.filter.PersistenceFilter;
import org.openhab.core.persistence.filter.PersistenceThresholdFilter;
import org.openhab.core.persistence.internal.PersistenceManagerForecastTest.MutableClock;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.persistence.strategy.PersistenceCronStrategy;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.scheduler.CronScheduler;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.scheduler.SchedulerRunnable;
import org.openhab.core.service.ReadyMarker;
import org.openhab.core.service.ReadyService;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.openhab.core.types.TimeSeries.Entry;
import org.openhab.core.types.UnDefType;

/**
 * The {@link PersistenceManagerTest} contains tests for the {@link PersistenceManagerImpl}
 *
 * @author Jan N. Klug - Initial contribution
 * @author Mark Herwege - Implement aliases
 * @author Michael Weger - Add tests for failed forecast queries
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class PersistenceManagerTest {
    private static final String TEST_ITEM_NAME = "testItem";
    private static final String TEST_ITEM2_NAME = "testItem2";
    private static final String TEST_ITEM3_NAME = "testItem3";
    private static final String TEST_GROUP_ITEM_NAME = "groupItem";
    private static final String TEST_GROUP_ITEM2_BASE_NAME = "groupItem2Base";
    private static final String TEST_GROUP_ITEM2_NAME = "groupItem2";

    private static final StringItem TEST_ITEM = new StringItem(TEST_ITEM_NAME);
    private static final StringItem TEST_ITEM2 = new StringItem(TEST_ITEM2_NAME);
    private static final NumberItem TEST_ITEM3 = new NumberItem(TEST_ITEM3_NAME);
    private static final GroupItem TEST_GROUP_ITEM = new GroupItem(TEST_GROUP_ITEM_NAME);
    private static final NumberItem TEST_GROUP_ITEM2_BASE = new NumberItem(TEST_GROUP_ITEM2_BASE_NAME);
    private static final GroupItem TEST_GROUP_ITEM2 = new GroupItem(TEST_GROUP_ITEM2_NAME, TEST_GROUP_ITEM2_BASE,
            new GroupFunction.Equality());

    private static final State TEST_STATE = new StringType("testState1");

    private static final HistoricItem TEST_HISTORIC_ITEM = new HistoricItem() {
        @Override
        public ZonedDateTime getTimestamp() {
            return ZonedDateTime.now().minusDays(1);
        }

        @Override
        public State getState() {
            return TEST_STATE;
        }

        @Override
        public String getName() {
            return TEST_ITEM_NAME;
        }
    };

    private static final PersistedItem TEST_PERSISTED_ITEM = new PersistedItem() {
        @Override
        public ZonedDateTime getTimestamp() {
            return ZonedDateTime.now().minusDays(1);
        }

        @Override
        public State getState() {
            return TEST_STATE;
        }

        @Override
        public String getName() {
            return TEST_ITEM_NAME;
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

    private static final String TEST_PERSISTENCE_SERVICE_ID = "testPersistenceService";
    private static final String TEST_QUERYABLE_PERSISTENCE_SERVICE_ID = "testQueryablePersistenceService";

    private static final String TEST_MODIFIABLE_PERSISTENCE_SERVICE_ID = "testModifiablePersistenceService";

    private @Mock @NonNullByDefault({}) CronScheduler cronSchedulerMock;
    private @Mock @NonNullByDefault({}) Scheduler schedulerMock;
    private @Mock @NonNullByDefault({}) ScheduledCompletableFuture<Void> scheduledFutureMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;
    private @Mock @NonNullByDefault({}) SafeCaller safeCallerMock;
    private @Mock @NonNullByDefault({}) SafeCallerBuilder<@NonNull QueryablePersistenceService> safeCallerBuilderMock;
    private @Mock @NonNullByDefault({}) ReadyService readyServiceMock;
    private @Mock @NonNullByDefault({}) PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistryMock;

    private @Mock @NonNullByDefault({}) PersistenceService persistenceServiceMock;
    private @Mock @NonNullByDefault({}) QueryablePersistenceService queryablePersistenceServiceMock;
    private @Mock @NonNullByDefault({}) ModifiablePersistenceService modifiablePersistenceServiceMock;

    private @NonNullByDefault({}) PersistenceManagerImpl manager;
    private final List<ScheduledCompletableFuture<?>> scheduledJobs = new ArrayList<>();

    @BeforeEach
    public void setUp() throws ItemNotFoundException {
        TEST_GROUP_ITEM.addMember(TEST_ITEM);
        TEST_GROUP_ITEM.addMember(TEST_GROUP_ITEM2);
        TEST_GROUP_ITEM2.addMember(TEST_ITEM3);

        // set initial states
        TEST_ITEM.setState(UnDefType.NULL);
        TEST_ITEM2.setState(UnDefType.NULL);
        TEST_ITEM3.setState(DecimalType.ZERO);
        TEST_GROUP_ITEM.setState(UnDefType.NULL);
        TEST_GROUP_ITEM2.setState(DecimalType.ZERO);

        when(itemRegistryMock.getItem(TEST_GROUP_ITEM_NAME)).thenReturn(TEST_GROUP_ITEM);
        when(itemRegistryMock.getItem(TEST_GROUP_ITEM2_NAME)).thenReturn(TEST_GROUP_ITEM2);
        when(itemRegistryMock.getItem(TEST_ITEM_NAME)).thenReturn(TEST_ITEM);
        when(itemRegistryMock.getItem(TEST_ITEM2_NAME)).thenReturn(TEST_ITEM2);
        when(itemRegistryMock.getItem(TEST_ITEM3_NAME)).thenReturn(TEST_ITEM3);
        when(itemRegistryMock.get(TEST_ITEM_NAME)).thenReturn(TEST_ITEM);
        when(itemRegistryMock.getItems()).thenReturn(List.of(TEST_ITEM, TEST_ITEM2, TEST_ITEM3, TEST_GROUP_ITEM));
        when(persistenceServiceMock.getId()).thenReturn(TEST_PERSISTENCE_SERVICE_ID);
        when(queryablePersistenceServiceMock.getId()).thenReturn(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID);
        when(queryablePersistenceServiceMock.query(any(), any())).thenReturn(List.of(TEST_HISTORIC_ITEM));
        when(queryablePersistenceServiceMock.persistedItem(any(), any())).thenReturn(TEST_PERSISTED_ITEM);
        when(modifiablePersistenceServiceMock.getId()).thenReturn(TEST_MODIFIABLE_PERSISTENCE_SERVICE_ID);

        manager = new PersistenceManagerImpl(cronSchedulerMock, schedulerMock, itemRegistryMock, safeCallerMock,
                readyServiceMock, persistenceServiceConfigurationRegistryMock);
        manager.addPersistenceService(persistenceServiceMock);
        manager.addPersistenceService(queryablePersistenceServiceMock);
        manager.addPersistenceService(modifiablePersistenceServiceMock);

        clearInvocations(persistenceServiceMock, queryablePersistenceServiceMock, modifiablePersistenceServiceMock);
    }

    @Test
    public void appliesToItemWithItemConfig() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_ITEM, null);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void doesNotApplyToItemWithItemConfig() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM2, TEST_STATE);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void appliesToGroupItemWithItemConfig() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_GROUP_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_GROUP_ITEM, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_GROUP_ITEM, null);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void appliesToItemWithGroupConfig() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceGroupConfig(TEST_GROUP_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_ITEM, null);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void doesNotApplyToItemWithGroupConfig() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceGroupConfig(TEST_GROUP_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM2, TEST_STATE);
        manager.stateUpdated(TEST_GROUP_ITEM, TEST_STATE);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void appliesToItemWithAllConfig() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);
        manager.stateUpdated(TEST_ITEM2, TEST_STATE);
        manager.stateUpdated(TEST_GROUP_ITEM, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_ITEM, null);
        verify(persistenceServiceMock).store(TEST_ITEM2, null);
        verify(persistenceServiceMock).store(TEST_GROUP_ITEM, null);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void doesNotApplyToItemWithGroupConfigAndItemExclusion() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceGroupConfig(TEST_GROUP_ITEM_NAME),
                new PersistenceItemExcludeConfig(TEST_ITEM_NAME)), PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void doesNotApplyToItemWithAllConfigAndItemExclusion() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID,
                List.of(new PersistenceAllConfig(), new PersistenceItemExcludeConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);
        manager.stateUpdated(TEST_ITEM2, TEST_STATE);
        manager.stateUpdated(TEST_GROUP_ITEM, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_ITEM2, null);
        verify(persistenceServiceMock).store(TEST_GROUP_ITEM, null);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void doesNotApplyToItemWithAllConfigAndGroupExclusion() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID,
                List.of(new PersistenceAllConfig(), new PersistenceGroupExcludeConfig(TEST_GROUP_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);
        manager.stateUpdated(TEST_ITEM2, TEST_STATE);
        manager.stateUpdated(TEST_GROUP_ITEM, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_ITEM2, null);
        verify(persistenceServiceMock).store(TEST_GROUP_ITEM, null);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void doesNotApplyToNestedGroupItemWithAllConfigAndGroupExclusion() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID,
                List.of(new PersistenceAllConfig(), new PersistenceGroupExcludeConfig(TEST_GROUP_ITEM_NAME)),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);
        manager.stateUpdated(TEST_ITEM2, TEST_STATE);
        manager.stateUpdated(TEST_GROUP_ITEM, TEST_STATE);
        manager.stateUpdated(TEST_ITEM3, DecimalType.ZERO);
        manager.stateUpdated(TEST_GROUP_ITEM2, DecimalType.ZERO);

        verify(persistenceServiceMock).store(TEST_ITEM2, null);
        verify(persistenceServiceMock).store(TEST_GROUP_ITEM, null);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void updatedStatePersistsEveryUpdate() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);
        manager.stateUpdated(TEST_ITEM, TEST_STATE);

        verify(persistenceServiceMock, times(2)).store(TEST_ITEM, null);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void updatedStateDoesNotPersistWithChangeStrategy() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.CHANGE, null);

        manager.stateUpdated(TEST_ITEM, TEST_STATE);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void changedStatePersistsWithChangeStrategy() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.CHANGE, null);

        manager.stateChanged(TEST_ITEM, UnDefType.UNDEF, TEST_STATE);

        verify(persistenceServiceMock).store(TEST_ITEM, null);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void changedStateDoesNotPersistWithUpdateStrategy() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);

        manager.stateChanged(TEST_ITEM, UnDefType.UNDEF, TEST_STATE);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void restoreOnStartupWhenItemNull() {
        setupPersistence(new PersistenceAllConfig());

        manager.onReadyMarkerAdded(new ReadyMarker("", ""));
        verify(readyServiceMock, timeout(1000)).markReady(any());

        assertThat(TEST_ITEM.getState(), is(TEST_STATE));
        assertThat(TEST_ITEM2.getState(), is(TEST_STATE));
        assertThat(TEST_GROUP_ITEM.getState(), is(TEST_STATE));

        verify(queryablePersistenceServiceMock, times(3)).persistedItem(any(), any());

        ZonedDateTime lastStateUpdate = TEST_ITEM.getLastStateUpdate();
        assertNotNull(lastStateUpdate);
        assertTrue(lastStateUpdate.isAfter(ZonedDateTime.now().minusDays(2)));
        assertTrue(lastStateUpdate.isBefore(ZonedDateTime.now().minusDays(1)));

        verifyNoMoreInteractions(queryablePersistenceServiceMock);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void failedForecastQueryDoesNotPreventRestoreAndCronJobs() {
        QueryablePersistenceService safeQueryService = setupFailingForecastQuery(queryablePersistenceServiceMock);
        when(cronSchedulerMock.schedule(any(), any())).thenReturn(scheduledFutureMock);

        // TEST_ITEM is the first item in the registry, so its forecast is queried before the other items are restored
        PersistenceCronStrategy cronStrategy = new PersistenceCronStrategy("everyMinute", "0 * * * * ?");
        manager.added(new PersistenceServiceConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID,
                List.of(new PersistenceItemConfiguration(List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                        List.of(PersistenceStrategy.Globals.FORECAST), List.of()),
                        new PersistenceItemConfiguration(List.of(new PersistenceAllConfig()),
                                List.of(PersistenceStrategy.Globals.RESTORE), List.of()),
                        new PersistenceItemConfiguration(List.of(new PersistenceItemConfig(TEST_ITEM3_NAME)),
                                List.of(cronStrategy), List.of())),
                Map.of(), List.of(cronStrategy), List.of()));

        Instant start = Instant.now();
        manager.onReadyMarkerAdded(new ReadyMarker("", ""));
        verify(readyServiceMock, timeout(1000)).markReady(any());
        Instant end = Instant.now();

        verify(safeQueryService, atLeastOnce()).query(any(), any());
        assertThat(TEST_ITEM2.getState(), is(TEST_STATE));
        assertThat(TEST_GROUP_ITEM.getState(), is(TEST_STATE));
        verify(cronSchedulerMock).schedule(any(), eq("0 * * * * ?"));

        // the failed forecast query is retried instead of ending the forecast job chain
        ArgumentCaptor<Instant> retryTime = ArgumentCaptor.forClass(Instant.class);
        verify(schedulerMock, atLeastOnce()).at(any(SchedulerRunnable.class), retryTime.capture());
        assertScheduledAfter(retryTime.getValue(), start, end, Duration.ofSeconds(30));
    }

    @Test
    public void failedForecastQueryIsRetriedWithBackoffUntilItSucceeds() throws Exception {
        QueryablePersistenceService safeQueryService = setupFailingForecastQuery(queryablePersistenceServiceMock);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);
        manager.onReadyMarkerAdded(new ReadyMarker("", ""));
        verify(readyServiceMock, timeout(1000)).markReady(any());

        ArgumentCaptor<SchedulerRunnable> job = ArgumentCaptor.forClass(SchedulerRunnable.class);
        ArgumentCaptor<Instant> time = ArgumentCaptor.forClass(Instant.class);
        for (long delaySeconds : List.of(60L, 120L, 240L, 480L, 600L, 600L)) {
            verify(schedulerMock, atLeastOnce()).at(job.capture(), any(Instant.class));
            Instant start = Instant.now();
            job.getValue().run();
            Instant end = Instant.now();
            verify(schedulerMock, atLeastOnce()).at(any(SchedulerRunnable.class), time.capture());
            assertScheduledAfter(time.getValue(), start, end, Duration.ofSeconds(delaySeconds));
        }

        // once the query succeeds again, the next forecast is scheduled
        Instant forecastTime = Instant.now().plus(Duration.ofHours(1));
        doReturn(List.of(historicItem(forecastTime))).when(safeQueryService).query(any(), any());
        verify(schedulerMock, atLeastOnce()).at(job.capture(), any(Instant.class));
        job.getValue().run();
        verify(schedulerMock).at(any(SchedulerRunnable.class), eq(forecastTime));
    }

    @Test
    public void pendingForecastRetryDoesNotPreventForecastFromTimeSeries() {
        setupFailingForecastQuery(modifiablePersistenceServiceMock);
        addConfiguration(TEST_MODIFIABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);
        manager.handleExternalPersistenceDataChange(modifiablePersistenceServiceMock, TEST_ITEM);
        verify(schedulerMock).at(any(SchedulerRunnable.class), any(Instant.class));

        // the forecast is due after the pending retry
        Instant forecastTime = Instant.now().plus(Duration.ofMinutes(5));
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(forecastTime, new StringType("forecast"));
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);

        verify(schedulerMock).at(any(SchedulerRunnable.class), eq(forecastTime));
        verify(scheduledJobs.getFirst(), never()).cancel(anyBoolean());
    }

    @Test
    public void failedForecastQueryKeepsPendingForecast() {
        setupFailingForecastQuery(modifiablePersistenceServiceMock);
        addConfiguration(TEST_MODIFIABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(Instant.now().plus(Duration.ofMinutes(2)), new StringType("forecast"));
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);

        manager.handleExternalPersistenceDataChange(modifiablePersistenceServiceMock, TEST_ITEM);

        verify(schedulerMock, times(2)).at(any(SchedulerRunnable.class), any(Instant.class));
        verify(scheduledJobs.getFirst(), never()).cancel(anyBoolean());
    }

    @Test
    public void forecastRetryEndsWhenItemIsRemoved() throws Exception {
        setupFailingForecastQuery(queryablePersistenceServiceMock);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        ArgumentCaptor<SchedulerRunnable> retry = ArgumentCaptor.forClass(SchedulerRunnable.class);
        verify(schedulerMock).at(retry.capture(), any(Instant.class));

        when(itemRegistryMock.get(TEST_ITEM_NAME)).thenReturn(null);
        manager.removed(TEST_ITEM);
        verify(scheduledJobs.getFirst()).cancel(false);

        // a retry that was already running when the item was removed does not schedule another one
        retry.getValue().run();
        verify(schedulerMock).at(any(SchedulerRunnable.class), any(Instant.class));
    }

    @Test
    public void forecastRetryEndsWhenManagerIsDeactivated() throws Exception {
        setupFailingForecastQuery(queryablePersistenceServiceMock);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        ArgumentCaptor<SchedulerRunnable> retry = ArgumentCaptor.forClass(SchedulerRunnable.class);
        verify(schedulerMock).at(retry.capture(), any(Instant.class));

        manager.deactivate();
        verify(scheduledJobs.getFirst()).cancel(false);

        // a retry that was already running when the manager was deactivated does not schedule another one
        retry.getValue().run();
        verify(schedulerMock).at(any(SchedulerRunnable.class), any(Instant.class));
    }

    @Test
    public void forecastRetrySucceedingAfterDeactivationSchedulesNoForecast() throws Exception {
        QueryablePersistenceService safeQueryService = setupFailingForecastQuery(queryablePersistenceServiceMock);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        ArgumentCaptor<SchedulerRunnable> retry = ArgumentCaptor.forClass(SchedulerRunnable.class);
        verify(schedulerMock).at(retry.capture(), any(Instant.class));

        // the manager is deactivated while the retried query is running
        Instant forecastTime = Instant.now().plus(Duration.ofHours(1));
        doAnswer(invocation -> {
            manager.deactivate();
            return List.of(historicItem(forecastTime));
        }).when(safeQueryService).query(any(), any());
        retry.getValue().run();

        verify(schedulerMock).at(any(SchedulerRunnable.class), any(Instant.class));
    }

    @Test
    public void forecastRetryRegisteredWhileItemIsRemovedEndsWithoutQuery() throws Exception {
        QueryablePersistenceService safeQueryService = setupFailingForecastQuery(queryablePersistenceServiceMock);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);

        // the item is removed while its forecast query is running, so the retry is registered after the removal
        doAnswer(invocation -> {
            when(itemRegistryMock.get(TEST_ITEM_NAME)).thenReturn(null);
            manager.removed(TEST_ITEM);
            return null;
        }).when(safeQueryService).query(any(), any());
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        ArgumentCaptor<SchedulerRunnable> retry = ArgumentCaptor.forClass(SchedulerRunnable.class);
        verify(schedulerMock).at(retry.capture(), any(Instant.class));

        retry.getValue().run();
        verify(safeQueryService).query(any(), any());

        // the outdated retry does not prevent a retry once the item is added again
        doReturn(null).when(safeQueryService).query(any(), any());
        when(itemRegistryMock.get(TEST_ITEM_NAME)).thenReturn(TEST_ITEM);
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        verify(schedulerMock, times(2)).at(any(SchedulerRunnable.class), any(Instant.class));
    }

    @Test
    public void outdatedForecastRetryContinuesForItemAddedAgain() throws Exception {
        QueryablePersistenceService safeQueryService = setupFailingForecastQuery(queryablePersistenceServiceMock);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                PersistenceStrategy.Globals.FORECAST, null);

        // the item is removed while its forecast query is running and added again before the retry runs
        doAnswer(invocation -> {
            manager.removed(TEST_ITEM);
            return null;
        }).when(safeQueryService).query(any(), any());
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        ArgumentCaptor<SchedulerRunnable> retry = ArgumentCaptor.forClass(SchedulerRunnable.class);
        verify(schedulerMock).at(retry.capture(), any(Instant.class));

        // the query of the added item fails as well, but there is only one retry per item
        doReturn(null).when(safeQueryService).query(any(), any());
        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        verify(schedulerMock).at(any(SchedulerRunnable.class), any(Instant.class));
        verify(scheduledJobs.getFirst(), never()).cancel(anyBoolean());

        // the pending retry queries the added item and keeps retrying
        retry.getValue().run();
        verify(safeQueryService, times(3)).query(any(), any());
        verify(schedulerMock, times(2)).at(any(SchedulerRunnable.class), any(Instant.class));
    }

    @Test
    public void noRestoreOnStartupWhenItemNotNull() {
        setupPersistence(new PersistenceAllConfig());

        // set TEST_ITEM state to a value
        StringType initialValue = new StringType("value");
        TEST_ITEM.setState(initialValue);

        manager.onReadyMarkerAdded(new ReadyMarker("", ""));
        verify(readyServiceMock, timeout(1000)).markReady(any());

        assertThat(TEST_ITEM.getState(), is(initialValue));
        assertThat(TEST_ITEM2.getState(), is(TEST_STATE));
        assertThat(TEST_GROUP_ITEM.getState(), is(TEST_STATE));

        verify(queryablePersistenceServiceMock, times(2)).persistedItem(any(), any());

        ZonedDateTime lastStateUpdate = TEST_ITEM.getLastStateUpdate();
        assertNotNull(lastStateUpdate);
        assertTrue(lastStateUpdate.isAfter(ZonedDateTime.now().minusHours(1)));

        verifyNoMoreInteractions(queryablePersistenceServiceMock);
        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @Test
    public void storeTimeSeriesAndForecastsScheduled() {
        List<ScheduledCompletableFuture<?>> futures = new ArrayList<>();
        TestModifiablePersistenceService service = spy(new TestModifiablePersistenceService());
        manager.addPersistenceService(service);

        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            ScheduledCompletableFuture<?> future = mock(ScheduledCompletableFuture.class);
            when(future.getScheduledTime()).thenReturn(((Instant) i.getArgument(1)).atZone(ZoneId.systemDefault()));
            futures.add(future);
            return future;
        });

        addConfiguration(TestModifiablePersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.FORECAST, null);
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);

        Instant now = Instant.now();
        ZonedDateTime time0 = now.atZone(ZoneId.systemDefault()).minusSeconds(5000);
        Instant time1 = now.minusSeconds(1000);
        Instant time2 = now.plusSeconds(1000);
        Instant time3 = now.plusSeconds(2000);
        Instant time4 = now.plusSeconds(3000);

        // add elements
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(time1, new StringType("one"));
        timeSeries.add(time2, new StringType("two"));
        timeSeries.add(time3, new StringType("three"));
        timeSeries.add(time4, new StringType("four"));
        TEST_ITEM.setState(new StringType("zero"), null, time0, null, null);

        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);
        InOrder inOrder = inOrder(service, schedulerMock);

        // verify the time series is handed over to the service in a single call
        inOrder.verify(service).store(TEST_ITEM, timeSeries, null);
        // verify the default implementation of the bulk method stores every entry
        ArgumentCaptor<ZonedDateTime> timestampCaptor = ArgumentCaptor.forClass(ZonedDateTime.class);
        ArgumentCaptor<State> stateCaptor = ArgumentCaptor.forClass(State.class);
        inOrder.verify(service, times(4)).store(eq(TEST_ITEM), timestampCaptor.capture(), stateCaptor.capture(),
                isNull());
        assertThat(timestampCaptor.getAllValues(),
                contains(time1.atZone(ZoneId.systemDefault()), time2.atZone(ZoneId.systemDefault()),
                        time3.atZone(ZoneId.systemDefault()), time4.atZone(ZoneId.systemDefault())));
        assertThat(stateCaptor.getAllValues(), contains(new StringType("one"), new StringType("two"),
                new StringType("three"), new StringType("four")));

        // first element not scheduled, because it is in the past, check if second is scheduled
        inOrder.verify(schedulerMock).at(any(SchedulerRunnable.class), eq(time2));
        // allow any number of getId() calls
        inOrder.verify(service, atLeast(0)).getId();
        inOrder.verifyNoMoreInteractions();

        // check if timeseries element in the past updated item state
        Entry firstEntry = timeSeries.getStates().findFirst().get();
        assertThat(TEST_ITEM.getState(), is(firstEntry.state()));
        assertThat(TEST_ITEM.getLastState(), is(new StringType("zero")));
        ZonedDateTime lastStateUpdate = TEST_ITEM.getLastStateUpdate();
        assertNotNull(lastStateUpdate);
        assertThat(lastStateUpdate.toInstant(), is(firstEntry.timestamp()));
        ZonedDateTime lastStateChange = TEST_ITEM.getLastStateChange();
        assertNotNull(lastStateChange);
        assertThat(lastStateChange.toInstant(), is(firstEntry.timestamp()));

        // Check if other persistence services got updated
        verify(persistenceServiceMock).store(TEST_ITEM, null);
        verify(persistenceServiceMock, atLeast(0)).getId();
        verifyNoMoreInteractions(persistenceServiceMock);

        // replace elements
        TimeSeries timeSeries2 = new TimeSeries(TimeSeries.Policy.REPLACE);
        timeSeries2.add(time3, new StringType("three2"));
        timeSeries2.add(time4, new StringType("four2"));

        clearInvocations(service);
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries2);

        // the manager passes the time series without removing anything itself, the default implementation of the bulk
        // method removes the replaced range before it stores the entries
        InOrder replaceOrder = inOrder(service);
        replaceOrder.verify(service).store(TEST_ITEM, timeSeries2, null);
        ArgumentCaptor<FilterCriteria> filterCaptor = ArgumentCaptor.forClass(FilterCriteria.class);
        replaceOrder.verify(service).remove(filterCaptor.capture(), isNull());
        // the default implementation of remove with alias delegates to the method without alias
        replaceOrder.verify(service).remove(any(FilterCriteria.class));
        replaceOrder.verify(service, times(2)).store(any(Item.class), any(ZonedDateTime.class), any(State.class),
                isNull());
        replaceOrder.verifyNoMoreInteractions();
        FilterCriteria filterCriteria = filterCaptor.getValue();
        assertThat(filterCriteria.getItemName(), is(TEST_ITEM_NAME));
        assertThat(filterCriteria.getBeginDate(), is(time3.atZone(ZoneId.systemDefault())));
        assertThat(filterCriteria.getEndDate(), is(time4.atZone(ZoneId.systemDefault())));

        // verify restore future is not cancelled
        verify(futures.getFirst(), never()).cancel(anyBoolean());

        // try adding a new element in front and check it is correctly scheduled
        Instant time5 = Instant.now().plusSeconds(500);
        // add elements
        TimeSeries timeSeries3 = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries3.add(time5, new StringType("five"));

        clearInvocations(service);
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries3);
        // verify the time series is handed over to the service in a single call
        verify(service).store(TEST_ITEM, timeSeries3, null);
        verify(service, times(1)).store(any(Item.class), any(ZonedDateTime.class), any(State.class), isNull());
        // verify old restore future is cancelled
        verify(futures.getFirst()).cancel(true);

        // verify new restore future is properly created
        verify(schedulerMock).at(any(SchedulerRunnable.class), eq(time5));
        verifyNoMoreInteractions(service);
    }

    @Test
    public void timeSeriesStoredInSingleBulkCallWithOverridingService() {
        List<ScheduledCompletableFuture<?>> futures = new ArrayList<>();
        TestBulkPersistenceService service = spy(new TestBulkPersistenceService());
        manager.addPersistenceService(service);

        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            ScheduledCompletableFuture<?> future = mock(ScheduledCompletableFuture.class);
            when(future.getScheduledTime()).thenReturn(((Instant) i.getArgument(1)).atZone(ZoneId.systemDefault()));
            futures.add(future);
            return future;
        });

        addConfiguration(TestBulkPersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.FORECAST, null);

        Instant now = Instant.now();
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(now.plusSeconds(2000), new StringType("one"));

        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);

        // the overriding service gets the time series once and is not called per entry
        verify(service).store(TEST_ITEM, timeSeries, null);
        verify(service, never()).store(any(Item.class), any(ZonedDateTime.class), any(State.class), any());
        ScheduledCompletableFuture<?> forecastFuture = futures.getFirst();

        // replace a range that contains the scheduled forecast
        TimeSeries replaceTimeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        replaceTimeSeries.add(now.plusSeconds(1000), new StringType("two"));
        replaceTimeSeries.add(now.plusSeconds(3000), new StringType("three"));

        manager.timeSeriesUpdated(TEST_ITEM, replaceTimeSeries);

        verify(service).store(TEST_ITEM, replaceTimeSeries, null);
        verify(service, times(2)).store(any(Item.class), any(TimeSeries.class), any());
        verify(service, never()).store(any(Item.class), any(ZonedDateTime.class), any(State.class), any());
        // the manager does not remove anything on its own when the service overrides the bulk method
        verify(service, never()).remove(any(FilterCriteria.class), any());
        verify(service, never()).remove(any(FilterCriteria.class));
        // forecast inside the replaced range is cancelled
        verify(forecastFuture).cancel(true);
    }

    @Test
    public void timeSeriesIsStoredOnceWhenSeveralConfigurationsMatch() {
        TestBulkPersistenceService service = spy(new TestBulkPersistenceService());
        manager.addPersistenceService(service);
        manager.added(new PersistenceServiceConfiguration(TestBulkPersistenceService.ID,
                List.of(new PersistenceItemConfiguration(List.of(new PersistenceAllConfig()),
                        List.of(PersistenceStrategy.Globals.UPDATE), List.of()),
                        new PersistenceItemConfiguration(List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                                List.of(PersistenceStrategy.Globals.FORECAST), List.of())),
                Map.of(), List.of(), List.of()));

        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(Instant.now().minusSeconds(1000), new StringType("one"));

        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);

        verify(service, times(1)).store(TEST_ITEM, timeSeries, null);
    }

    @Test
    public void timeSeriesIsStoredWithAlias() {
        TestBulkPersistenceService service = spy(new TestBulkPersistenceService());
        manager.addPersistenceService(service);
        manager.added(new PersistenceServiceConfiguration(TestBulkPersistenceService.ID,
                List.of(new PersistenceItemConfiguration(List.of(new PersistenceAllConfig()),
                        List.of(PersistenceStrategy.Globals.UPDATE), List.of())),
                Map.of(TEST_ITEM_NAME, "testAlias"), List.of(), List.of()));

        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(Instant.now().minusSeconds(1000), new StringType("one"));

        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);

        verify(service).store(TEST_ITEM, timeSeries, "testAlias");
    }

    @Test
    public void pendingForecastIsCancelledBeforeReplacementIsStored() {
        List<ScheduledCompletableFuture<?>> futures = mockForecastScheduler();
        TestModifiablePersistenceService service = spy(new TestModifiablePersistenceService());
        manager.addPersistenceService(service);
        addConfiguration(TestModifiablePersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.FORECAST, null);

        Instant now = Instant.now();
        TimeSeries addTimeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        addTimeSeries.add(now.plusSeconds(2000), new StringType("one"));
        manager.timeSeriesUpdated(TEST_ITEM, addTimeSeries);
        ScheduledCompletableFuture<?> forecastFuture = futures.getFirst();

        TimeSeries replaceTimeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        replaceTimeSeries.add(now.plusSeconds(1000), new StringType("two"));
        replaceTimeSeries.add(now.plusSeconds(3000), new StringType("three"));
        manager.timeSeriesUpdated(TEST_ITEM, replaceTimeSeries);

        // no window in which the old job can fire while the range is rewritten
        InOrder inOrder = inOrder(forecastFuture, service);
        inOrder.verify(forecastFuture).cancel(true);
        inOrder.verify(service).store(TEST_ITEM, replaceTimeSeries, null);
    }

    @Test
    public void pendingForecastAtRangeBoundaryIsCancelled() {
        List<ScheduledCompletableFuture<?>> futures = mockForecastScheduler();
        TestModifiablePersistenceService service = spy(new TestModifiablePersistenceService());
        manager.addPersistenceService(service);
        addConfiguration(TestModifiablePersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.FORECAST, null);

        Instant now = Instant.now();
        TimeSeries addTimeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        addTimeSeries.add(now.plusSeconds(1000), new StringType("one"));
        manager.timeSeriesUpdated(TEST_ITEM, addTimeSeries);
        ScheduledCompletableFuture<?> forecastFuture = futures.getFirst();

        // the pending forecast is exactly at the begin of the replaced range
        TimeSeries replaceTimeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        replaceTimeSeries.add(now.plusSeconds(1000), new StringType("two"));
        replaceTimeSeries.add(now.plusSeconds(3000), new StringType("three"));
        manager.timeSeriesUpdated(TEST_ITEM, replaceTimeSeries);

        verify(forecastFuture).cancel(true);
        // the replacing value is scheduled for the same time
        verify(schedulerMock, times(2)).at(any(SchedulerRunnable.class), eq(now.plusSeconds(1000)));
    }

    @Test
    public void otherServicesReceiveTimeSeriesWhenOneServiceFails() {
        TestFailingPersistenceService failingService = spy(new TestFailingPersistenceService());
        TestModifiablePersistenceService service = spy(new TestModifiablePersistenceService());
        manager.addPersistenceService(failingService);
        manager.addPersistenceService(service);
        addConfiguration(TestFailingPersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);
        addConfiguration(TestModifiablePersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);

        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(Instant.now().minusSeconds(1000), new StringType("one"));

        assertDoesNotThrow(() -> manager.timeSeriesUpdated(TEST_ITEM, timeSeries));

        verify(service).store(TEST_ITEM, timeSeries, null);
    }

    private List<ScheduledCompletableFuture<?>> mockForecastScheduler() {
        List<ScheduledCompletableFuture<?>> futures = new ArrayList<>();
        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            ScheduledCompletableFuture<?> future = mock(ScheduledCompletableFuture.class);
            when(future.getScheduledTime()).thenReturn(((Instant) i.getArgument(1)).atZone(ZoneId.systemDefault()));
            futures.add(future);
            return future;
        });
        return futures;
    }

    @Test
    public void storeTimeSeriesSchedulesForecastIfPreviousJobIsDoneOrOverdue() throws Exception {
        MutableClock clock = new MutableClock(Instant.now());
        manager = new PersistenceManagerImpl(cronSchedulerMock, schedulerMock, itemRegistryMock, safeCallerMock,
                readyServiceMock, persistenceServiceConfigurationRegistryMock, clock);
        List<SchedulerRunnable> runnables = new ArrayList<>();
        List<ScheduledCompletableFuture<?>> futures = new ArrayList<>();
        TestModifiablePersistenceService service = spy(new TestModifiablePersistenceService());
        manager.addPersistenceService(service);
        mockSafeCallerFor(service);

        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            runnables.add(i.getArgument(0));
            ScheduledCompletableFuture<?> future = mock(ScheduledCompletableFuture.class);
            when(future.getScheduledTime()).thenReturn(((Instant) i.getArgument(1)).atZone(ZoneId.systemDefault()));
            futures.add(future);
            return future;
        });

        addConfiguration(TestModifiablePersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.FORECAST, null);

        Instant time1 = clock.instant().plusSeconds(1000);
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(time1, new StringType("one"));
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries);
        verify(schedulerMock).at(any(SchedulerRunnable.class), eq(time1));

        // the job ran and did not find a further forecast
        clock.set(time1);
        runnables.getFirst().run();

        Instant time2 = clock.instant().plusSeconds(2000);
        TimeSeries timeSeries2 = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries2.add(time2, new StringType("two"));
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries2);

        verify(schedulerMock).at(any(SchedulerRunnable.class), eq(time2));

        // an overdue job that is not done yet is still queued or running, it may have missed this time series. A new
        // forecast must be scheduled, but the overdue job must not be cancelled
        ScheduledCompletableFuture<?> secondJob = futures.getLast();
        clock.set(time2.plusSeconds(10));

        Instant time3 = clock.instant().plusSeconds(3000);
        TimeSeries timeSeries3 = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries3.add(time3, new StringType("three"));
        manager.timeSeriesUpdated(TEST_ITEM, timeSeries3);

        verify(schedulerMock).at(any(SchedulerRunnable.class), eq(time3));
        verify(secondJob, never()).cancel(anyBoolean());
    }

    @Test
    public void storeTimeSeriesWithDecimalStateRestoresScaledDecimalState() {
        TestModifiablePersistenceService service = spy(new TestModifiablePersistenceService());
        manager.addPersistenceService(service);
        addConfiguration(TestModifiablePersistenceService.ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.FORECAST, null);

        Instant now = Instant.now();
        ZonedDateTime initialUpdate = now.minusSeconds(5000).atZone(ZoneId.systemDefault());
        Instant stateInPast = now.minusSeconds(1000);
        DecimalType decimalState = new DecimalType("0.0");
        // a different current state is needed, otherwise the restore keeps the existing state object
        TEST_ITEM3.setState(new DecimalType(1), null, initialUpdate, null, null);

        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(stateInPast, decimalState);

        manager.timeSeriesUpdated(TEST_ITEM3, timeSeries);

        // the time series entry is stored with its timestamp and decimal scale
        verify(service).store(eq(TEST_ITEM3), eq(stateInPast.atZone(ZoneId.systemDefault())), eq(decimalState),
                isNull());
        // the restored item state keeps the decimal scale from the time series entry
        assertThat(TEST_ITEM3.getState(), is(decimalState));
        assertThat(TEST_ITEM3.getState().toString(), is("0.0"));
    }

    @Test
    public void externalPersistenceDataChangeIsHandled() {
        setupPersistence(new PersistenceAllConfig());
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, null);
        manager.handleExternalPersistenceDataChange(persistenceServiceMock, TEST_ITEM);
        assertNotEquals(TEST_STATE, TEST_ITEM.getState());

        manager.handleExternalPersistenceDataChange(queryablePersistenceServiceMock, TEST_ITEM);
        verify(queryablePersistenceServiceMock).persistedItem(eq(TEST_ITEM_NAME), any());
        assertEquals(TEST_STATE, TEST_ITEM.getState());
        verify(persistenceServiceMock).store(TEST_ITEM, null);
    }

    @Test
    public void cronStrategyIsScheduledAndCancelledAndPersistsValue() throws Exception {
        ArgumentCaptor<SchedulerRunnable> runnableCaptor = ArgumentCaptor.forClass(SchedulerRunnable.class);
        when(cronSchedulerMock.schedule(runnableCaptor.capture(), any())).thenReturn(scheduledFutureMock);

        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM3_NAME)),
                new PersistenceCronStrategy("withoutFilter", "0 0 * * * ?"), null);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(new PersistenceItemConfig(TEST_ITEM3_NAME)),
                new PersistenceCronStrategy("withFilter", "0 * * * * ?"),
                new PersistenceThresholdFilter("test", BigDecimal.TEN, "", false));

        manager.onReadyMarkerAdded(new ReadyMarker("", ""));

        verify(readyServiceMock, timeout(1000)).markReady(any());
        List<SchedulerRunnable> runnables = runnableCaptor.getAllValues();
        assertThat(runnables.size(), is(2));
        runnables.getFirst().run();
        runnables.getFirst().run();
        runnables.get(1).run();
        runnables.get(1).run();

        manager.deactivate();

        verify(cronSchedulerMock, times(2)).schedule(any(), any());
        verify(scheduledFutureMock, times(2)).cancel(true);
        // no filter - persist everything
        verify(persistenceServiceMock, times(2)).store(TEST_ITEM3, null);
        // filter - persist filtered value
        verify(queryablePersistenceServiceMock, times(1)).store(TEST_ITEM3, null);
    }

    @Test
    public void cronStrategyIsProperlyUpdated() {
        when(cronSchedulerMock.schedule(any(), any())).thenReturn(scheduledFutureMock);

        PersistenceServiceConfiguration configuration = addConfiguration(TEST_PERSISTENCE_SERVICE_ID,
                List.of(new PersistenceItemConfig(TEST_ITEM_NAME)),
                new PersistenceCronStrategy("everyHour", "0 0 * * * ?"), null);

        manager.onReadyMarkerAdded(new ReadyMarker("", ""));

        verify(readyServiceMock, timeout(1000)).markReady(any());

        manager.updated(configuration, configuration);
        manager.deactivate();

        verify(cronSchedulerMock, times(2)).schedule(any(), any());
        verify(scheduledFutureMock, times(2)).cancel(true);
    }

    @Test
    public void filterAppliesOnStateUpdate() {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(new PersistenceAllConfig()),
                PersistenceStrategy.Globals.UPDATE, new PersistenceThresholdFilter("test", BigDecimal.TEN, "", false));

        manager.stateUpdated(TEST_ITEM3, DecimalType.ZERO);
        manager.stateUpdated(TEST_ITEM3, DecimalType.ZERO);

        verify(persistenceServiceMock, times(1)).store(TEST_ITEM3, null);

        verifyNoMoreInteractions(persistenceServiceMock);
    }

    @SuppressWarnings("unchecked")
    private void mockSafeCallerFor(QueryablePersistenceService service) {
        SafeCallerBuilder<@NonNull QueryablePersistenceService> builder = mock(SafeCallerBuilder.class);
        when(safeCallerMock.create(service, QueryablePersistenceService.class)).thenReturn(builder);
        when(builder.onTimeout(any())).thenReturn(builder);
        when(builder.onException(any())).thenReturn(builder);
        when(builder.build()).thenReturn(service);
    }

    /**
     * Mock the SafeCaller so that queries for forecasts fail (the safe caller returns null if the query times out or
     * throws an exception) and the scheduler so that it returns a future for each scheduled job, which is added to
     * {@link #scheduledJobs}
     *
     * @param service the persistence service the SafeCaller is created for
     * @return the {@link QueryablePersistenceService} returned by the SafeCaller
     */
    private QueryablePersistenceService setupFailingForecastQuery(QueryablePersistenceService service) {
        QueryablePersistenceService safeQueryService = mock(QueryablePersistenceService.class);
        doReturn(null).when(safeQueryService).query(any(), any());
        when(safeQueryService.persistedItem(any(), any())).thenReturn(TEST_PERSISTED_ITEM);
        when(safeCallerMock.create(service, QueryablePersistenceService.class)).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onTimeout(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onException(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.build()).thenReturn(safeQueryService);
        when(schedulerMock.at(any(SchedulerRunnable.class), any(Instant.class))).thenAnswer(i -> {
            ScheduledCompletableFuture<?> job = mock(ScheduledCompletableFuture.class);
            when(job.getScheduledTime()).thenReturn(((Instant) i.getArgument(1)).atZone(ZoneId.systemDefault()));
            scheduledJobs.add(job);
            return job;
        });
        return safeQueryService;
    }

    private static HistoricItem historicItem(Instant timestamp) {
        return new HistoricItem() {
            @Override
            public ZonedDateTime getTimestamp() {
                return timestamp.atZone(ZoneId.systemDefault());
            }

            @Override
            public State getState() {
                return TEST_STATE;
            }

            @Override
            public String getName() {
                return TEST_ITEM_NAME;
            }
        };
    }

    private static void assertScheduledAfter(Instant scheduledTime, Instant start, Instant end, Duration delay) {
        assertFalse(scheduledTime.isBefore(start.plus(delay)), "scheduled too early: " + scheduledTime);
        assertFalse(scheduledTime.isAfter(end.plus(delay)), "scheduled too late: " + scheduledTime);
    }

    /**
     * Add a configuration for restoring TEST_ITEM and mock the SafeCaller
     */
    private void setupPersistence(PersistenceConfig itemConfig) {
        addConfiguration(TEST_PERSISTENCE_SERVICE_ID, List.of(itemConfig), PersistenceStrategy.Globals.RESTORE, null);
        addConfiguration(TEST_QUERYABLE_PERSISTENCE_SERVICE_ID, List.of(itemConfig),
                PersistenceStrategy.Globals.RESTORE, null);

        when(safeCallerMock.create(queryablePersistenceServiceMock, QueryablePersistenceService.class))
                .thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onTimeout(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onException(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.build()).thenReturn(queryablePersistenceServiceMock);
    }

    /**
     * Add a configuration to the manager
     *
     * @param serviceId the persistence service id
     * @param itemConfigs list item configurations
     * @param strategy the strategy
     * @param filter a persistence filter
     * @return the added strategy
     */
    private PersistenceServiceConfiguration addConfiguration(String serviceId, List<PersistenceConfig> itemConfigs,
            PersistenceStrategy strategy, @Nullable PersistenceFilter filter) {
        List<PersistenceFilter> filters = filter != null ? List.of(filter) : List.of();

        PersistenceItemConfiguration itemConfiguration = new PersistenceItemConfiguration(itemConfigs,
                List.of(strategy), filters);

        List<PersistenceStrategy> strategies = PersistenceStrategy.Globals.STRATEGIES.containsValue(strategy)
                ? List.of()
                : List.of(strategy);

        PersistenceServiceConfiguration serviceConfiguration = new PersistenceServiceConfiguration(serviceId,
                List.of(itemConfiguration), Map.of(), strategies, filters);
        manager.added(serviceConfiguration);

        return serviceConfiguration;
    }

    private static class TestModifiablePersistenceService implements ModifiablePersistenceService {
        public static final String ID = "TMPS";
        private final Map<ZonedDateTime, State> states = new HashMap<>();

        @Override
        public void store(Item item, ZonedDateTime date, State state) {
            states.put(date, state);
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state, @Nullable String alias) {
            // do not delegate to store(Item, ZonedDateTime, State), that would record an additional spy invocation
            states.put(date, state);
        }

        @Override
        public boolean remove(FilterCriteria filter) throws IllegalArgumentException {
            ZonedDateTime begin = Objects.requireNonNull(filter.getBeginDate());
            ZonedDateTime end = Objects.requireNonNull(filter.getEndDate());
            List<ZonedDateTime> keys = states.keySet().stream().filter(t -> t.isAfter(begin) && t.isBefore(end))
                    .toList();
            keys.forEach(states::remove);
            return !keys.isEmpty();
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

        @Override
        public Iterable<HistoricItem> query(FilterCriteria filter) {
            ZonedDateTime begin = filter.getBeginDate();
            ZonedDateTime end = filter.getEndDate();
            List<ZonedDateTime> keys = states.keySet().stream()
                    .filter(t -> (begin == null || t.isAfter(begin)) && (end == null || t.isBefore(end))).toList();
            return states.entrySet().stream().filter(e -> keys.contains(e.getKey()))
                    .<HistoricItem> map(e -> new HistoricItem() {
                        @Override
                        public ZonedDateTime getTimestamp() {
                            return e.getKey();
                        }

                        @Override
                        public State getState() {
                            return e.getValue();
                        }

                        @Override
                        public String getName() {
                            return "item";
                        }
                    }).toList();
        }
    }

    private static class TestBulkPersistenceService extends TestModifiablePersistenceService {
        @Override
        public void store(Item item, TimeSeries timeSeries, @Nullable String alias) {
            // a bulk implementation does not delegate to the single entry store
        }
    }

    private static class TestFailingPersistenceService extends TestModifiablePersistenceService {
        public static final String ID = "TFPS";

        @Override
        public String getId() {
            return ID;
        }

        @Override
        public void store(Item item, TimeSeries timeSeries, @Nullable String alias) {
            throw new IllegalStateException("store failed");
        }
    }
}
