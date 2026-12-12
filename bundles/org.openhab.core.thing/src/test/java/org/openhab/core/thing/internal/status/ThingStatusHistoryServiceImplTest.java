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
package org.openhab.core.thing.internal.status;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.storage.Storage;
import org.openhab.core.test.storage.VolatileStorageService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.events.ThingEventFactory;
import org.openhab.core.thing.i18n.ThingStatusInfoI18nLocalizationService;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow.Type;
import org.openhab.core.thing.status.ThingStatusOutage;
import org.openhab.core.thing.status.ThingStatusOutage.Cause;
import org.openhab.core.thing.status.ThingStatusStatistics;
import org.openhab.core.thing.status.ThingStatusTransition;

/**
 * Tests for {@link ThingStatusHistoryServiceImpl}.
 *
 * @author Arne Seime - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ThingStatusHistoryServiceImplTest {

    private static final ThingTypeUID THING_TYPE = new ThingTypeUID("test", "type");
    private static final ThingStatusInfo ONLINE = new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null);
    private static final ThingStatusInfo OFFLINE = new ThingStatusInfo(ThingStatus.OFFLINE,
            ThingStatusDetail.COMMUNICATION_ERROR, "timeout");
    private static final ThingStatusInfo BRIDGE_OFFLINE = new ThingStatusInfo(ThingStatus.OFFLINE,
            ThingStatusDetail.BRIDGE_OFFLINE, null);
    private static final ThingStatusInfo UNINITIALIZED = new ThingStatusInfo(ThingStatus.UNINITIALIZED,
            ThingStatusDetail.NONE, null);
    private static final ThingStatusInfo DISABLED = new ThingStatusInfo(ThingStatus.UNINITIALIZED,
            ThingStatusDetail.DISABLED, null);
    private static final ThingStatusInfo UNKNOWN = new ThingStatusInfo(ThingStatus.UNKNOWN, ThingStatusDetail.NONE,
            null);
    private static final ThingStatusInfo INITIALIZING = new ThingStatusInfo(ThingStatus.INITIALIZING,
            ThingStatusDetail.NONE, null);

    private @Mock @NonNullByDefault({}) ThingRegistry thingRegistry;
    private @Mock @NonNullByDefault({}) ThingStatusInfoI18nLocalizationService localizationService;
    private @Mock @NonNullByDefault({}) ScheduledExecutorService scheduler;
    private final TimeZoneProvider timeZoneProvider = () -> ZoneOffset.UTC;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
    private final Map<String, Storage<?>> storages = new HashMap<>();
    // spies on the storages, to see when the service writes
    private final VolatileStorageService storageService = new VolatileStorageService() {
        @Override
        @SuppressWarnings("unchecked")
        public synchronized <T> Storage<T> getStorage(String name) {
            return (Storage<T>) storages.computeIfAbsent(name, n -> spy(super.getStorage(n)));
        }
    };
    private final List<Thing> things = new ArrayList<>();
    private @NonNullByDefault({}) Thing thing;
    private @NonNullByDefault({}) ThingStatusHistoryServiceImpl service;

    @BeforeEach
    public void setUp() {
        when(thingRegistry.getAll()).thenAnswer(invocation -> List.copyOf(things));
        when(thingRegistry.get(any(ThingUID.class))).thenAnswer(invocation -> things.stream()
                .filter(t -> t.getUID().equals(invocation.getArgument(0))).findFirst().orElse(null));
        when(localizationService.getLocalizedThingStatusInfo(any(Thing.class), any()))
                .thenAnswer(invocation -> ((Thing) invocation.getArgument(0)).getStatusInfo());

        thing = addThing("thing", null, ONLINE);
        service = startService(Map.of());
    }

    @Test
    public void currentStatusIsRecordedOnActivation() {
        assertThat(service.getTransitions(thing.getUID()), hasSize(1));
        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.currentStatus(), is(ONLINE));
        assertThat(statistics.currentStatusSince(), is(clock.instant()));
        assertThat(service.getTrackingStart(), is(clock.instant()));
    }

    @Test
    public void ownOutageIsCounted() {
        clock.advance(Duration.ofMinutes(10));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(5));
        changeStatus(thing, ONLINE);
        clock.advance(Duration.ofMinutes(20));

        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages(), is(1));
        assertThat(statistics.bridgeOutages(), is(0));
        assertThat(statistics.ownOutagesTotal(), is(1L));
        assertThat(statistics.outageDuration(), is(Duration.ofMinutes(5)));
        assertThat(statistics.onlineDuration(), is(Duration.ofMinutes(30)));
        assertThat(statistics.averageUptime(), is(Duration.ofMinutes(15)));
        assertThat(statistics.averageOutageDuration(), is(Duration.ofMinutes(5)));
        ThingStatusOutage outage = Objects.requireNonNull(statistics.lastOutage());
        assertThat(outage.cause(), is(Cause.OWN));
        assertThat(outage.isOngoing(), is(false));
        assertThat(outage.duration(), is(Duration.ofMinutes(5)));
    }

    @Test
    public void bridgeOutageIsDistinguishedFromOwnOutage() {
        Thing child = addThing("child", new ThingUID(THING_TYPE, "bridge"), ONLINE);
        service.added(child);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(child, BRIDGE_OFFLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(child, OFFLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(child, ONLINE);

        ThingStatusStatistics statistics = statistics(child);
        assertThat(statistics.bridgeOutages(), is(1));
        assertThat(statistics.ownOutages(), is(0));
        assertThat(statistics.bridgeOutagesTotal(), is(1L));
        assertThat(statistics.bridgeUID(), is(new ThingUID(THING_TYPE, "bridge")));
        assertThat(Objects.requireNonNull(statistics.lastOutage()).duration(), is(Duration.ofMinutes(2)));
    }

    @Test
    public void lifecycleChangesAreNotOutages() {
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, DISABLED);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, UNINITIALIZED);
        changeStatus(thing, INITIALIZING);
        changeStatus(thing, ONLINE);
        clock.advance(Duration.ofMinutes(1));
        // re-initialization after a configuration change
        changeStatus(thing, UNINITIALIZED);
        changeStatus(thing, INITIALIZING);
        changeStatus(thing, ONLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, new ThingStatusInfo(ThingStatus.REMOVING, ThingStatusDetail.NONE, null));

        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages() + statistics.bridgeOutages(), is(0));
        assertThat(statistics.ownOutagesTotal() + statistics.bridgeOutagesTotal(), is(0L));
        assertThat(statistics.onlineDuration(), is(Duration.ofMinutes(3)));
    }

    @Test
    public void ongoingOutageIsReported() {
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(7));

        ThingStatusOutage outage = Objects.requireNonNull(statistics(thing).lastOutage());
        assertThat(outage.isOngoing(), is(true));
        assertThat(outage.duration(), is(Duration.ofMinutes(7)));
        assertThat(statistics(thing).currentStatus(), is(OFFLINE));
    }

    @Test
    public void thingThatWasNeverOnlineHasNoOutages() {
        Thing offline = addThing("offline", null, OFFLINE);
        service.added(offline);
        clock.advance(Duration.ofHours(1));

        ThingStatusStatistics statistics = statistics(offline);
        assertThat(statistics.ownOutages(), is(0));
        assertThat(statistics.lastOutage(), is(nullValue()));
        assertThat(statistics.averageUptime(), is(nullValue()));
    }

    @Test
    public void historySurvivesCleanRestartWithoutCountingDowntime() {
        clock.advance(Duration.ofMinutes(10));
        service.deactivate();
        clock.advance(Duration.ofHours(1));

        // on startup the thing is uninitialized until its handler is initialized
        thing.setStatusInfo(UNINITIALIZED);
        service = startService(Map.of());
        changeStatus(thing, INITIALIZING);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, ONLINE);
        clock.advance(Duration.ofMinutes(10));

        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages() + statistics.bridgeOutages(), is(0));
        assertThat(statistics.onlineDuration(), is(Duration.ofMinutes(20)));
        assertThat(service.getTransitions(thing.getUID()), hasSize(4));
        assertThat(service.getTrackingStart(), is(Instant.parse("2026-01-01T00:00:00Z")));
    }

    @Test
    public void sessionAfterCrashEndsAtLastHeartbeat() {
        ArgumentCaptor<Runnable> jobs = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, times(2)).scheduleWithFixedDelay(jobs.capture(), anyLong(), anyLong(), any(TimeUnit.class));
        Runnable heartbeat = jobs.getAllValues().getFirst();

        clock.advance(Duration.ofMinutes(20));
        heartbeat.run();
        clock.advance(Duration.ofHours(1));

        // no deactivation: openHAB crashed
        thing.setStatusInfo(UNINITIALIZED);
        service = startService(Map.of());

        assertThat(statistics(thing).onlineDuration(), is(Duration.ofMinutes(20)));
    }

    @Test
    public void sessionAfterCrashEndsAtLastRecordedStatusChange() {
        ArgumentCaptor<Runnable> jobs = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, times(2)).scheduleWithFixedDelay(jobs.capture(), anyLong(), anyLong(), any(TimeUnit.class));
        Runnable heartbeat = jobs.getAllValues().getFirst();
        Thing other = addThing("other", null, ONLINE);
        service.added(other);

        clock.advance(Duration.ofMinutes(20));
        heartbeat.run();
        clock.advance(Duration.ofMinutes(4));
        // a status change of another Thing shows that openHAB was still running after the last heartbeat
        changeStatus(other, OFFLINE);
        clock.advance(Duration.ofHours(1));

        // no deactivation: openHAB crashed
        thing.setStatusInfo(UNINITIALIZED);
        service = startService(Map.of());

        assertThat(statistics(thing).onlineDuration(), is(Duration.ofMinutes(24)));
    }

    @Test
    public void outageIsClosedWhenOpenHabStops() {
        clock.advance(Duration.ofMinutes(5));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(5));
        service.deactivate();
        clock.advance(Duration.ofHours(1));
        thing.setStatusInfo(UNINITIALIZED);
        service = startService(Map.of());
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(5));

        List<ThingStatusOutage> outages = service.getOutages(thing.getUID());
        assertThat(outages, hasSize(1));
        assertThat(outages.getFirst().isOngoing(), is(false));
        assertThat(outages.getFirst().duration(), is(Duration.ofMinutes(5)));
    }

    @Test
    public void transitionsOlderThanRetentionArePrunedButTotalsKept() {
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_RETENTION_DAYS, 1));
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(1));
            changeStatus(thing, OFFLINE);
            clock.advance(Duration.ofMinutes(1));
            changeStatus(thing, ONLINE);
        }
        clock.advance(Duration.ofDays(2));
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_RETENTION_DAYS, 1));

        // only the latest transition before the window is kept, as it holds the status at the start of the window
        assertThat(service.getTransitions(thing.getUID()), hasSize(1));
        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages(), is(0));
        assertThat(statistics.ownOutagesTotal(), is(3L));
        assertThat(statistics.currentStatus(), is(ONLINE));
    }

    @Test
    public void numberOfTransitionsPerThingIsLimited() {
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_MAX_TRANSITIONS, "10"));
        for (int i = 0; i < 15; i++) {
            clock.advance(Duration.ofMinutes(1));
            changeStatus(thing, OFFLINE);
            clock.advance(Duration.ofMinutes(1));
            changeStatus(thing, ONLINE);
        }

        assertThat(service.getTransitions(thing.getUID()), hasSize(10));
        assertThat(statistics(thing).ownOutagesTotal(), is(15L));
        assertThat(statistics(thing).ownOutages(), is(5));
    }

    @Test
    public void dismissedOutagesAreAcknowledgedUntilTheNextOutage() {
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, ONLINE);
        clock.advance(Duration.ofMinutes(1));

        service.dismiss(thing.getUID());
        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages(), is(1));
        assertThat(statistics.unacknowledgedOwnOutages(), is(0));
        assertThat(statistics.dismissedAt(), is(clock.instant()));

        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, OFFLINE);
        assertThat(statistics(thing).unacknowledgedOwnOutages(), is(1));
    }

    @Test
    public void silenceIsPersisted() {
        service.setSilenced(thing.getUID(), true);
        assertThat(statistics(thing).silenced(), is(true));

        service.deactivate();
        service = startService(Map.of());
        assertThat(statistics(thing).silenced(), is(true));

        service.setSilenced(thing.getUID(), false);
        assertThat(statistics(thing).silenced(), is(false));
    }

    @Test
    public void historyIsKeptWhenThingIsRemovedAndAddedAgain() {
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, OFFLINE);
        things.remove(thing);
        service.removed(thing);
        assertThat(service.getStatistics(), is(empty()));

        things.add(thing);
        service.added(thing);
        assertThat(statistics(thing).ownOutagesTotal(), is(1L));
        assertThat(service.getStatistics(), hasSize(1));
    }

    @Test
    public void removedThingIsPrunedAfterRetention() {
        things.remove(thing);
        service.removed(thing);
        clock.advance(Duration.ofDays(31));
        service.modified(Map.of());

        assertThat(service.getTransitions(thing.getUID()), is(empty()));
        assertThat(service.getStatistics(thing.getUID()), is(nullValue()));
    }

    @Test
    public void thingRemovedWhileStoppedIsPrunedAfterRetention() {
        service.deactivate();
        things.remove(thing);
        service = startService(Map.of());
        assertThat(service.getTransitions(thing.getUID()), is(not(empty())));

        // the daily pruning marks the history of things that are no longer there as removed
        service.modified(Map.of());
        clock.advance(Duration.ofDays(31));
        service.modified(Map.of());

        assertThat(service.getTransitions(thing.getUID()), is(empty()));
        assertThat(service.getStatistics(thing.getUID()), is(nullValue()));
    }

    @Test
    public void removalMarkOfAThingThatIsThereAgainIsCleared() {
        things.remove(thing);
        service.modified(Map.of());
        things.add(thing);
        clock.advance(Duration.ofDays(1));
        service.modified(Map.of());
        clock.advance(Duration.ofDays(30));
        service.modified(Map.of());

        assertThat(service.getTransitions(thing.getUID()), is(not(empty())));
        assertThat(service.getStatistics(), hasSize(1));
    }

    @Test
    public void historyOfAThingAddedAgainWhileStoppedIsKeptAfterRetention() {
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, ONLINE);
        things.remove(thing);
        service.removed(thing);
        service.deactivate();

        clock.advance(Duration.ofDays(31));
        things.add(thing);
        service = startService(Map.of());

        assertThat(statistics(thing).ownOutagesTotal(), is(1L));
    }

    @Test
    public void removalDuringPruningIsNotUndoneByTheRegistrySnapshot() {
        // the thing is removed after pruning read the registry, which still listed it
        when(thingRegistry.getAll()).thenAnswer(invocation -> {
            List<Thing> snapshot = List.copyOf(things);
            if (things.remove(thing)) {
                service.removed(thing);
            }
            return snapshot;
        });
        service.modified(Map.of());

        assertThat(service.getStatistics(), is(empty()));
        clock.advance(Duration.ofDays(31));
        service.modified(Map.of());
        assertThat(service.getStatistics(thing.getUID()), is(nullValue()));
    }

    @Test
    public void statusChangedWhileStoppedIsObservedOnRestart() {
        service.deactivate();
        changeStatus(thing, OFFLINE);
        assertThat(service.getTransitions(thing.getUID()), is(empty()));

        service = startService(Map.of());
        assertThat(service.getTransitions(thing.getUID()), hasSize(2));
        assertThat(statistics(thing).ownOutagesTotal(), is(1L));
        assertThat(statistics(thing).ownOutages(), is(1));
    }

    @Test
    public void outageWithinMaintenanceWindowIsNotCounted() {
        // the clock starts at midnight; the router reboots every night from 03:00 to 03:15
        service.saveMaintenanceWindow(recurring("router", LocalTime.of(3, 0), Duration.ofMinutes(15)));
        clock.advance(Duration.ofHours(3).plusMinutes(1));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(5));
        changeStatus(thing, ONLINE);
        clock.advance(Duration.ofHours(1));

        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages(), is(0));
        assertThat(statistics.ownOutagesTotal(), is(0L));
        assertThat(statistics.unacknowledgedOwnOutages(), is(0));
        assertThat(service.getOutages(thing.getUID()), is(empty()));
    }

    @Test
    public void outageLastingBeyondMaintenanceWindowIsCountedFromItsEnd() {
        service.saveMaintenanceWindow(recurring("router", LocalTime.of(3, 0), Duration.ofMinutes(15)));
        clock.advance(Duration.ofHours(3).plusMinutes(1));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(44));
        changeStatus(thing, ONLINE);

        List<ThingStatusOutage> outages = service.getOutages(thing.getUID());
        assertThat(outages, hasSize(1));
        assertThat(outages.getFirst().start(), is(Instant.parse("2026-01-01T03:15:00Z")));
        assertThat(outages.getFirst().duration(), is(Duration.ofMinutes(30)));
        assertThat(statistics(thing).ownOutages(), is(1));
    }

    @Test
    public void ongoingOutageInActiveMaintenanceWindowIsNotCounted() {
        service.saveMaintenanceWindow(new ThingStatusMaintenanceWindow("upstream", "Upstream", Type.ONCE,
                clock.instant().plus(Duration.ofHours(1)), clock.instant().plus(Duration.ofHours(2)), Set.of(), null,
                null));
        clock.advance(Duration.ofMinutes(70));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(10));
        assertThat(statistics(thing).ownOutages(), is(0));

        clock.advance(Duration.ofMinutes(50));
        ThingStatusOutage outage = Objects.requireNonNull(statistics(thing).lastOutage());
        assertThat(outage.isOngoing(), is(true));
        assertThat(outage.start(), is(Instant.parse("2026-01-01T02:00:00Z")));
        assertThat(outage.duration(), is(Duration.ofMinutes(10)));
    }

    @Test
    public void maintenanceWindowAppliesToRecordedHistory() {
        clock.advance(Duration.ofMinutes(10));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(5));
        changeStatus(thing, ONLINE);
        assertThat(statistics(thing).ownOutages(), is(1));

        service.saveMaintenanceWindow(new ThingStatusMaintenanceWindow("upstream", "Upstream", Type.ONCE,
                Instant.parse("2026-01-01T00:05:00Z"), Instant.parse("2026-01-01T00:20:00Z"), Set.of(), null, null));
        assertThat(statistics(thing).ownOutages(), is(0));

        assertThat(service.removeMaintenanceWindow("upstream"), is(true));
        assertThat(service.removeMaintenanceWindow("upstream"), is(false));
        assertThat(statistics(thing).ownOutages(), is(1));
    }

    @Test
    public void maintenanceWindowsSurviveRestart() {
        ThingStatusMaintenanceWindow window = recurring("router", LocalTime.of(3, 0), Duration.ofMinutes(15));
        service.saveMaintenanceWindow(window);
        service.deactivate();

        service = startService(Map.of());
        assertThat(service.getMaintenanceWindows(), is(List.of(window)));
    }

    @Test
    public void recurringWindowOnlyOccursOnItsDays() {
        // 2026-01-01 is a Thursday
        service.saveMaintenanceWindow(new ThingStatusMaintenanceWindow("weekly", "Weekly", Type.RECURRING, null, null,
                Set.of(DayOfWeek.FRIDAY), LocalTime.of(23, 30), Duration.ofHours(1)));
        List<ThingStatusMaintenanceWindow.Occurrence> occurrences = service.getMaintenanceOccurrences(clock.instant(),
                clock.instant().plus(Duration.ofDays(14)));
        assertThat(occurrences.stream().map(ThingStatusMaintenanceWindow.Occurrence::start).toList(),
                is(List.of(Instant.parse("2026-01-02T23:30:00Z"), Instant.parse("2026-01-09T23:30:00Z"))));
        assertThat(occurrences.getFirst().end(), is(Instant.parse("2026-01-03T00:30:00Z")));
    }

    @Test
    public void eventsDeliveredOutOfOrderLeaveTheCurrentStatus() {
        clock.advance(Duration.ofMinutes(1));
        // the thing went ONLINE -> UNKNOWN -> ONLINE, but the events were delivered in reverse order
        thing.setStatusInfo(ONLINE);
        sendEvent(thing, UNKNOWN, ONLINE);
        sendEvent(thing, ONLINE, UNKNOWN);

        assertBlipRecorded();
    }

    @Test
    public void outdatedEventIsFilledInByTheNextEvent() {
        clock.advance(Duration.ofMinutes(1));
        // the thing went ONLINE -> UNKNOWN -> ONLINE before the first event was delivered
        thing.setStatusInfo(ONLINE);
        sendEvent(thing, ONLINE, UNKNOWN);
        sendEvent(thing, UNKNOWN, ONLINE);

        assertBlipRecorded();
    }

    private void assertBlipRecorded() {
        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.currentStatus(), is(ONLINE));
        assertThat(statistics.ownOutages(), is(1));
        List<ThingStatusTransition> transitions = service.getTransitions(thing.getUID());
        assertThat(transitions.stream().map(t -> t.from().getStatus() + "->" + t.to().getStatus()).toList(),
                is(List.of("ONLINE->ONLINE", "ONLINE->UNKNOWN", "UNKNOWN->ONLINE")));
    }

    private void sendEvent(Thing target, ThingStatusInfo old, ThingStatusInfo status) {
        service.receive(ThingEventFactory.createStatusInfoChangedEvent(target.getUID(), status, old));
    }

    @Test
    public void dismissedOutageStaysAcknowledgedWhenWindowMovesItsStart() {
        clock.advance(Duration.ofHours(3).plusMinutes(6));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(4));
        service.dismiss(thing.getUID());
        clock.advance(Duration.ofMinutes(20));
        changeStatus(thing, ONLINE);
        assertThat(statistics(thing).unacknowledgedOwnOutages(), is(0));

        service.saveMaintenanceWindow(new ThingStatusMaintenanceWindow("upstream", "Upstream", Type.ONCE,
                Instant.parse("2026-01-01T03:00:00Z"), Instant.parse("2026-01-01T03:15:00Z"), Set.of(), null, null));

        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages(), is(1));
        assertThat(Objects.requireNonNull(statistics.lastOutage()).start(), is(Instant.parse("2026-01-01T03:15:00Z")));
        assertThat(statistics.unacknowledgedOwnOutages(), is(0));
    }

    @Test
    public void outageBeforeRetentionIsReportedFromTheEndOfItsMaintenanceWindow() {
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_RETENTION_DAYS, 1));
        service.saveMaintenanceWindow(new ThingStatusMaintenanceWindow("upstream", "Upstream", Type.ONCE,
                Instant.parse("2026-01-01T22:00:00Z"), Instant.parse("2026-01-02T01:00:00Z"), Set.of(), null, null));
        clock.advance(Duration.ofHours(23));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofHours(3));
        changeStatus(thing, ONLINE);
        // the retention window now starts at 2026-01-02T00:30, after the outage started but before the window ended
        clock.advance(Duration.ofHours(22).plusMinutes(30));

        List<ThingStatusOutage> outages = service.getOutages(thing.getUID());
        assertThat(outages, hasSize(1));
        assertThat(outages.getFirst().start(), is(Instant.parse("2026-01-02T01:00:00Z")));
        assertThat(outages.getFirst().duration(), is(Duration.ofHours(1)));
    }

    @Test
    public void prunedOutageIsReportedFromTheEndOfItsMaintenanceWindow() {
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_RETENTION_DAYS, 1));
        service.saveMaintenanceWindow(new ThingStatusMaintenanceWindow("upstream", "Upstream", Type.ONCE,
                Instant.parse("2026-01-01T22:00:00Z"), Instant.parse("2026-01-02T01:00:00Z"), Set.of(), null, null));
        clock.advance(Duration.ofHours(23));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofHours(1));
        changeStatus(thing, UNKNOWN);
        clock.advance(Duration.ofHours(2));
        changeStatus(thing, ONLINE);
        // the retention window now starts at 2026-01-02T00:30, after both status changes of the outage
        clock.advance(Duration.ofHours(22).plusMinutes(30));
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_RETENTION_DAYS, 1));

        List<ThingStatusOutage> outages = service.getOutages(thing.getUID());
        assertThat(outages, hasSize(1));
        assertThat(outages.getFirst().start(), is(Instant.parse("2026-01-02T01:00:00Z")));
        assertThat(outages.getFirst().duration(), is(Duration.ofHours(1)));
        // older transitions are still removed
        assertThat(service.getTransitions(thing.getUID()).getFirst().from().getStatus(), is(ThingStatus.ONLINE));
    }

    @Test
    public void maintenanceWindowsAreKeptWithMillisecondPrecision() {
        assertThrows(IllegalArgumentException.class,
                () -> new ThingStatusMaintenanceWindow("tiny", "Tiny", Type.ONCE,
                        Instant.parse("2026-01-01T03:00:00.000100Z"), Instant.parse("2026-01-01T03:00:00.000900Z"),
                        Set.of(), null, null));
        assertThrows(IllegalArgumentException.class, () -> new ThingStatusMaintenanceWindow("tiny", "Tiny",
                Type.RECURRING, null, null, Set.of(), LocalTime.of(3, 0), Duration.ofNanos(500_000)));

        ThingStatusMaintenanceWindow window = new ThingStatusMaintenanceWindow("upstream", "Upstream", Type.ONCE,
                Instant.parse("2026-01-01T03:00:00.000123Z"), Instant.parse("2026-01-01T04:00:00.500900Z"), Set.of(),
                null, null);
        assertThat(window.start(), is(Instant.parse("2026-01-01T03:00:00Z")));
        assertThat(window.end(), is(Instant.parse("2026-01-01T04:00:00.500Z")));

        service.saveMaintenanceWindow(window);
        service.deactivate();
        service = startService(Map.of());
        assertThat(service.getMaintenanceWindows(), is(List.of(window)));
    }

    @Test
    public void recurringWindowOverlapsAcrossSpringClockChange() {
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        // Saturday 2026-03-28 23:30 for 24 hours ends on Monday 00:30, as the clocks go forward on Sunday
        ThingStatusMaintenanceWindow window = new ThingStatusMaintenanceWindow("weekly", "Weekly", Type.RECURRING, null,
                null, Set.of(DayOfWeek.SATURDAY), LocalTime.of(23, 30), Duration.ofDays(1));
        Instant from = ZonedDateTime.of(2026, 3, 30, 0, 0, 0, 0, berlin).toInstant();

        List<ThingStatusMaintenanceWindow.Occurrence> occurrences = window.occurrences(from,
                from.plus(Duration.ofMinutes(15)), berlin);

        assertThat(occurrences, hasSize(1));
        assertThat(occurrences.getFirst().start(), is(ZonedDateTime.of(2026, 3, 28, 23, 30, 0, 0, berlin).toInstant()));
    }

    private static ThingStatusMaintenanceWindow recurring(String id, LocalTime time, Duration duration) {
        return new ThingStatusMaintenanceWindow(id, id, Type.RECURRING, null, null, Set.of(), time, duration);
    }

    private ThingStatusHistoryServiceImpl startService(Map<String, Object> config) {
        ThingStatusHistoryServiceImpl newService = new ThingStatusHistoryServiceImpl(thingRegistry, storageService,
                localizationService, timeZoneProvider, clock, scheduler);
        newService.activate(config);
        return newService;
    }

    @Test
    public void changesOfOnlyTheDescriptionUpdateTheLastTransition() {
        clock.advance(Duration.ofMinutes(1));
        Instant outageStart = clock.instant();
        changeStatus(thing, offline("Connect Timeout"));
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, offline("Connection refused"));
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, offline("Connection refused"));
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, offline("No route to host"));

        List<ThingStatusTransition> transitions = service.getTransitions(thing.getUID());
        assertThat(transitions, hasSize(2));
        ThingStatusTransition transition = transitions.getLast();
        // the first description usually tells the cause
        assertThat(transition.to().getDescription(), is("Connect Timeout"));
        assertThat(transition.descriptionChanges(), is(2));
        assertThat(transition.latestDescription(), is("No route to host"));
        assertThat(transition.latestDescriptionAt(), is(clock.instant()));
        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.currentStatus().getDescription(), is("No route to host"));
        assertThat(statistics.currentStatusSince(), is(outageStart));
        assertThat(statistics.ownOutages(), is(1));
    }

    @Test
    public void changeOfTheStatusDetailIsRecorded() {
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, OFFLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, "timeout"));

        assertThat(service.getTransitions(thing.getUID()), hasSize(3));
    }

    @Test
    public void changeOfOnlyTheDescriptionIsStoredWithTheHeartbeatOrOnShutdown() {
        Storage<ThingHistoryEntity> storage = storageService.getStorage(ThingStatusHistoryServiceImpl.STORAGE_NAME);
        String key = thing.getUID().getAsString();
        clearInvocations(storage);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, offline("Connect Timeout"));
        verify(storage).put(eq(key), any());
        clearInvocations(storage);

        changeStatus(thing, offline("Connection refused"));
        verify(storage, never()).put(any(), any());
        heartbeatJob().run();
        verify(storage).put(eq(key), any());

        clearInvocations(storage);
        changeStatus(thing, offline("No route to host"));
        verify(storage, never()).put(any(), any());
        service.deactivate();
        verify(storage).put(eq(key), any());
    }

    @Test
    public void untranslatedDescriptionIsTranslatedWhenRecorded() {
        ThingStatusInfo key = new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                "@text/offline.comm-error.no-mqtt");
        ThingStatusInfo translated = offline("No MQTT connection");
        when(localizationService.getLocalizedThingStatusInfo(eq(thing), any())).thenReturn(translated);

        clock.advance(Duration.ofMinutes(1));
        changeStatus(thing, key);

        assertThat(service.getTransitions(thing.getUID()).getLast().to(), is(translated));
    }

    @Test
    public void limitKeepsTheStartOfAnOngoingOutage() {
        service.modified(Map.of(ThingStatusHistoryServiceImpl.CONFIG_MAX_TRANSITIONS, "10"));
        clock.advance(Duration.ofMinutes(1));
        Instant outageStart = clock.instant();
        changeStatus(thing, OFFLINE);
        for (int i = 0; i < 10; i++) {
            clock.advance(Duration.ofMinutes(1));
            changeStatus(thing, UNKNOWN);
            clock.advance(Duration.ofMinutes(1));
            changeStatus(thing, OFFLINE);
        }

        List<ThingStatusTransition> transitions = service.getTransitions(thing.getUID());
        assertThat(transitions, hasSize(10));
        assertThat(transitions.getFirst().timestamp(), is(outageStart));
        assertThat(transitions.getFirst().from(), is(ONLINE));
        ThingStatusStatistics statistics = statistics(thing);
        assertThat(statistics.ownOutages(), is(1));
        ThingStatusOutage outage = Objects.requireNonNull(statistics.lastOutage());
        assertThat(outage.isOngoing(), is(true));
        assertThat(outage.start(), is(outageStart));
        assertThat(outage.duration(), is(Duration.ofMinutes(20)));
    }

    @Test
    public void thingsThatAreNotOnlineOrHadOutagesNeedAttention() {
        Thing bridge = addThing("bridge", null, ONLINE);
        service.added(bridge);
        service.setSilenced(bridge.getUID(), true);
        Thing offline = addThing("offline", null, OFFLINE);
        service.added(offline);
        Thing disabled = addThing("disabled", null, DISABLED);
        service.added(disabled);
        Thing silenced = addThing("silenced", null, OFFLINE);
        service.added(silenced);
        service.setSilenced(silenced.getUID(), true);
        Thing childOfSilencedBridge = addThing("childOfSilencedBridge", bridge.getUID(), ONLINE);
        service.added(childOfSilencedBridge);
        Thing childWithOwnOutage = addThing("childWithOwnOutage", bridge.getUID(), ONLINE);
        service.added(childWithOwnOutage);
        Thing dismissed = addThing("dismissed", null, ONLINE);
        service.added(dismissed);

        clock.advance(Duration.ofMinutes(1));
        changeStatus(childOfSilencedBridge, BRIDGE_OFFLINE);
        changeStatus(childWithOwnOutage, OFFLINE);
        changeStatus(dismissed, OFFLINE);
        clock.advance(Duration.ofMinutes(1));
        changeStatus(childWithOwnOutage, ONLINE);
        changeStatus(dismissed, ONLINE);
        service.dismiss(dismissed.getUID());

        assertThat(statistics(thing).needsAttention(), is(false));
        assertThat(statistics(offline).needsAttention(), is(true));
        assertThat(statistics(disabled).needsAttention(), is(false));
        assertThat(statistics(silenced).needsAttention(), is(false));
        assertThat(statistics(childOfSilencedBridge).bridgeSilenced(), is(true));
        assertThat(statistics(childOfSilencedBridge).needsAttention(), is(false));
        assertThat(statistics(childWithOwnOutage).needsAttention(), is(true));
        assertThat(statistics(dismissed).needsAttention(), is(false));
        assertThat(service.getStatistics().stream().filter(ThingStatusStatistics::needsAttention).count(), is(2L));
    }

    private static ThingStatusInfo offline(String description) {
        return new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, description);
    }

    private Runnable heartbeatJob() {
        ArgumentCaptor<Runnable> jobs = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, atLeastOnce()).scheduleWithFixedDelay(jobs.capture(), anyLong(), anyLong(),
                any(TimeUnit.class));
        // the heartbeat and the pruning are scheduled on activation, the heartbeat first
        List<Runnable> all = jobs.getAllValues();
        return all.get(all.size() - 2);
    }

    private Thing addThing(String id, @Nullable ThingUID bridgeUID, ThingStatusInfo status) {
        Thing newThing = ThingBuilder.create(THING_TYPE, id).withBridge(bridgeUID).build();
        newThing.setStatusInfo(status);
        things.add(newThing);
        return newThing;
    }

    private void changeStatus(Thing target, ThingStatusInfo status) {
        ThingStatusInfo old = target.getStatusInfo();
        target.setStatusInfo(status);
        service.receive(ThingEventFactory.createStatusInfoChangedEvent(target.getUID(), status, old));
    }

    private ThingStatusStatistics statistics(Thing target) {
        return Objects.requireNonNull(service.getStatistics(target.getUID()));
    }

    private static class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(@Nullable ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
