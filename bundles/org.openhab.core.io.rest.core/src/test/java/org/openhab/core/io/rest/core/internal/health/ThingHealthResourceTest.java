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
package org.openhab.core.io.rest.core.internal.health;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.i18n.ThingStatusInfoI18nLocalizationService;
import org.openhab.core.thing.status.ThingStatusHistoryService;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow;
import org.openhab.core.thing.status.ThingStatusOutage;
import org.openhab.core.thing.status.ThingStatusOutage.Cause;
import org.openhab.core.thing.status.ThingStatusStatistics;
import org.openhab.core.thing.status.ThingStatusTransition;

import jakarta.ws.rs.core.Response;

/**
 * Tests for {@link ThingHealthResource}.
 *
 * @author Arne Seime - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ThingHealthResourceTest {

    private static final ThingTypeUID THING_TYPE = new ThingTypeUID("test", "type");
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    private static final ThingStatusInfo ONLINE = new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null);
    private static final ThingStatusInfo OFFLINE = new ThingStatusInfo(ThingStatus.OFFLINE,
            ThingStatusDetail.COMMUNICATION_ERROR, null);
    private static final ThingStatusInfo BRIDGE_OFFLINE = new ThingStatusInfo(ThingStatus.OFFLINE,
            ThingStatusDetail.BRIDGE_OFFLINE, null);
    private static final ThingStatusInfo DISABLED = new ThingStatusInfo(ThingStatus.UNINITIALIZED,
            ThingStatusDetail.DISABLED, null);

    private @Mock @NonNullByDefault({}) ThingStatusHistoryService historyService;
    private @Mock @NonNullByDefault({}) ThingRegistry thingRegistry;
    private @Mock @NonNullByDefault({}) ThingStatusInfoI18nLocalizationService localizationService;
    private @Mock @NonNullByDefault({}) LocaleService localeService;

    private final List<Thing> things = new ArrayList<>();
    private final List<ThingStatusStatistics> statistics = new ArrayList<>();
    private @NonNullByDefault({}) ThingHealthResource resource;

    @BeforeEach
    public void setUp() {
        when(thingRegistry.get(any(ThingUID.class))).thenAnswer(invocation -> things.stream()
                .filter(thing -> thing.getUID().equals(invocation.getArgument(0))).findFirst().orElse(null));
        when(localizationService.getLocalizedThingStatusInfo(any(Thing.class), any()))
                .thenAnswer(invocation -> ((Thing) invocation.getArgument(0)).getStatusInfo());
        when(localizationService.getLocalizedThingStatusInfo(any(Thing.class), any(ThingStatusInfo.class), any()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        when(historyService.getStatistics()).thenAnswer(invocation -> List.copyOf(statistics));
        when(historyService.getStatistics(any(ThingUID.class))).thenAnswer(invocation -> statistics.stream()
                .filter(entry -> entry.thingUID().equals(invocation.getArgument(0))).findFirst().orElse(null));
        when(historyService.getTrackingStart()).thenReturn(NOW.minus(Duration.ofDays(1)));

        resource = new ThingHealthResource(historyService, thingRegistry, localizationService, localeService);
    }

    @Test
    public void issuesAreCountedExceptForSilencedDisabledAndSilencedBridgeProblems() {
        ThingUID bridge = addThing("bridge", null, ONLINE, 0, 0, true).thingUID();
        addThing("stable", null, ONLINE, 0, 0, false);
        addThing("unstable", null, ONLINE, 2, 0, false);
        addThing("offline", null, OFFLINE, 0, 0, false);
        addThing("disabled", null, DISABLED, 0, 0, false);
        addThing("silenced", null, OFFLINE, 3, 0, true);
        addThing("childOfSilencedBridge", bridge, BRIDGE_OFFLINE, 0, 4, false);
        addThing("childWithOwnOutage", bridge, ONLINE, 1, 4, false);

        Response response = resource.getThings(null);
        ThingHealthSummaryDTO summary = (ThingHealthSummaryDTO) response.getEntity();
        Map<String, ThingHealthDTO> byId = summary.things.stream()
                .collect(Collectors.toMap(dto -> new ThingUID(dto.UID).getId(), Function.identity()));

        assertThat(response.getStatus(), is(200));
        assertThat(summary.things, hasSize(8));
        assertThat(dto(byId, "stable").issue, is(false));
        assertThat(dto(byId, "unstable").issue, is(true));
        assertThat(dto(byId, "offline").issue, is(true));
        assertThat(dto(byId, "disabled").issue, is(false));
        assertThat(dto(byId, "silenced").issue, is(false));
        assertThat(dto(byId, "childOfSilencedBridge").bridgeSilenced, is(true));
        assertThat(dto(byId, "childOfSilencedBridge").issue, is(false));
        assertThat(dto(byId, "childWithOwnOutage").issue, is(true));
        assertThat(summary.issueCount, is(3));
        assertThat(summary.trackingStart, is(NOW.minus(Duration.ofDays(1)).toEpochMilli()));
    }

    @Test
    public void singleThingIncludesOutagesAndTransitions() {
        ThingUID uid = addThing("thing", null, ONLINE, 1, 0, false).thingUID();
        ThingStatusOutage outage = new ThingStatusOutage(NOW.minusSeconds(60), NOW.minusSeconds(30), Cause.OWN,
                Duration.ofSeconds(30));
        when(historyService.getOutages(uid)).thenReturn(List.of(outage));
        when(historyService.getTransitions(uid))
                .thenReturn(List.of(new ThingStatusTransition(NOW.minusSeconds(60), ONLINE, OFFLINE),
                        new ThingStatusTransition(NOW.minusSeconds(30), OFFLINE, ONLINE)));

        Response response = resource.getThing(null, uid.getAsString());
        ThingHealthDTO dto = (ThingHealthDTO) response.getEntity();

        assertThat(response.getStatus(), is(200));
        assertThat(dto.outages, hasSize(1));
        assertThat(dto.outages.getFirst().cause, is("OWN"));
        assertThat(dto.outages.getFirst().duration, is(30_000L));
        assertThat(dto.transitions, hasSize(2));
        assertThat(dto.transitions.getFirst().to, is(OFFLINE));
    }

    @Test
    public void singleThingReportsTheSilenceOfItsBridgeWithoutAllStatistics() {
        ThingUID bridge = addThing("bridge", null, ONLINE, 0, 0, true).thingUID();
        ThingUID child = addThing("child", bridge, BRIDGE_OFFLINE, 0, 1, false).thingUID();
        ThingUID other = addThing("other", null, ONLINE, 0, 0, false).thingUID();

        ThingHealthDTO childDto = (ThingHealthDTO) resource.getThing(null, child.getAsString()).getEntity();
        ThingHealthDTO otherDto = (ThingHealthDTO) resource.getThing(null, other.getAsString()).getEntity();

        assertThat(childDto.bridgeSilenced, is(true));
        assertThat(childDto.issue, is(false));
        assertThat(otherDto.bridgeSilenced, is(false));
        verify(historyService, never()).getStatistics();
    }

    @Test
    public void recordedDescriptionsAreLocalized() {
        ThingUID uid = addThing("thing", null, ONLINE, 1, 0, false).thingUID();
        ThingStatusInfo recorded = new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                "@text/offline.comm-error.no-mqtt");
        ThingStatusInfo localized = new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                "No MQTT connection");
        Thing thing = Objects.requireNonNull(thingRegistry.get(uid));
        when(localizationService.getLocalizedThingStatusInfo(thing, recorded, null)).thenReturn(localized);
        when(historyService.getTransitions(uid))
                .thenReturn(List.of(new ThingStatusTransition(NOW.minusSeconds(60), ONLINE, recorded),
                        new ThingStatusTransition(NOW.minusSeconds(30), recorded, ONLINE)));

        ThingHealthDTO dto = (ThingHealthDTO) resource.getThing(null, uid.getAsString()).getEntity();

        assertThat(dto.transitions.get(0).to.getDescription(), is("No MQTT connection"));
        assertThat(dto.transitions.get(1).from.getDescription(), is("No MQTT connection"));
        assertThat(dto.transitions.get(1).to, is(ONLINE));
    }

    @Test
    public void unknownThingIsNotFound() {
        assertThat(resource.getThing(null, "test:type:unknown").getStatus(), is(404));
        assertThat(resource.dismiss("test:type:unknown").getStatus(), is(404));
        assertThat(resource.setSilenced("test:type:unknown", "true").getStatus(), is(404));
        verify(historyService, never()).dismiss(any());
        verify(historyService, never()).setSilenced(any(), anyBoolean());
    }

    @Test
    public void maintenanceWindowIsSaved() {
        MaintenanceWindowDTO dto = new MaintenanceWindowDTO();
        dto.label = "Router reboot";
        dto.type = "RECURRING";
        dto.days = List.of("MONDAY", "SUNDAY");
        dto.time = "03:00";
        dto.duration = Duration.ofMinutes(15).toMillis();

        Response response = resource.addMaintenanceWindow(dto);
        assertThat(response.getStatus(), is(200));
        MaintenanceWindowDTO saved = (MaintenanceWindowDTO) Objects.requireNonNull(response.getEntity());
        verify(historyService).saveMaintenanceWindow(new ThingStatusMaintenanceWindow(saved.id, "Router reboot",
                ThingStatusMaintenanceWindow.Type.RECURRING, null, null, Set.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY),
                LocalTime.of(3, 0), Duration.ofMinutes(15)));
        assertThat(saved.days, is(List.of("MONDAY", "SUNDAY")));
    }

    @Test
    public void invalidMaintenanceWindowIsRejected() {
        MaintenanceWindowDTO dto = new MaintenanceWindowDTO();
        dto.type = "ONCE";
        dto.start = 2000L;
        dto.end = 1000L;
        assertThat(resource.updateMaintenanceWindow("window", dto).getStatus(), is(400));

        dto.type = "RECURRING";
        dto.time = "25:00";
        dto.duration = 1000L;
        assertThat(resource.updateMaintenanceWindow("window", dto).getStatus(), is(400));

        dto.time = "03:00";
        dto.days = List.of("FUNDAY");
        assertThat(resource.updateMaintenanceWindow("window", dto).getStatus(), is(400));
        verify(historyService, never()).saveMaintenanceWindow(any());
    }

    @Test
    public void unknownMaintenanceWindowIsNotFound() {
        when(historyService.removeMaintenanceWindow("known")).thenReturn(true);
        assertThat(resource.removeMaintenanceWindow("known").getStatus(), is(200));
        assertThat(resource.removeMaintenanceWindow("unknown").getStatus(), is(404));
    }

    @Test
    public void dismissIsForwardedToTheService() {
        ThingUID uid = addThing("thing", null, ONLINE, 1, 0, false).thingUID();

        assertThat(resource.dismiss(uid.getAsString()).getStatus(), is(200));
        verify(historyService).dismiss(uid);
    }

    @Test
    public void silencedIsForwardedToTheService() {
        ThingUID uid = addThing("thing", null, ONLINE, 1, 0, false).thingUID();

        assertThat(resource.setSilenced(uid.getAsString(), " TRUE\n").getStatus(), is(200));
        verify(historyService).setSilenced(uid, true);
        assertThat(resource.setSilenced(uid.getAsString(), "false").getStatus(), is(200));
        verify(historyService).setSilenced(uid, false);
        assertThat(resource.setSilenced(uid.getAsString(), "maybe").getStatus(), is(400));
    }

    private static ThingHealthDTO dto(Map<String, ThingHealthDTO> byId, String id) {
        return Objects.requireNonNull(byId.get(id));
    }

    private ThingStatusStatistics addThing(String id, @Nullable ThingUID bridgeUID, ThingStatusInfo status,
            int unacknowledgedOwnOutages, int unacknowledgedBridgeOutages, boolean silenced) {
        Thing thing = ThingBuilder.create(THING_TYPE, id).withBridge(bridgeUID).withLabel(id).build();
        thing.setStatusInfo(status);
        things.add(thing);
        ThingStatusStatistics entry = new ThingStatusStatistics(thing.getUID(), bridgeUID, status, NOW,
                NOW.minus(Duration.ofDays(30)), unacknowledgedOwnOutages, unacknowledgedBridgeOutages,
                Duration.ofHours(1), Duration.ZERO, null, null, null, null, unacknowledgedOwnOutages,
                unacknowledgedBridgeOutages, null, unacknowledgedOwnOutages, unacknowledgedBridgeOutages, silenced);
        statistics.add(entry);
        return entry;
    }
}
