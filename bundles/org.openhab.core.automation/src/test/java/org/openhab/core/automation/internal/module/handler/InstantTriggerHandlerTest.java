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
package org.openhab.core.automation.internal.module.handler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openhab.core.automation.Trigger;
import org.openhab.core.automation.handler.TriggerHandlerCallback;
import org.openhab.core.automation.util.ModuleBuilder;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.scheduler.SchedulerRunnable;
import org.openhab.core.scheduler.SchedulerTemporalAdjuster;

/**
 * Test cases for {@link InstantTriggerHandler}
 *
 * @author mueller-ma - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
public class InstantTriggerHandlerTest {
    private @Mock @NonNullByDefault({}) Scheduler scheduler;
    private @Mock @NonNullByDefault({}) TriggerHandlerCallback callback;
    private @Mock @NonNullByDefault({}) ScheduledCompletableFuture<Object> schedule;

    private static Trigger trigger(Map<String, Object> configuration) {
        return ModuleBuilder.createTrigger().withId("trigger").withTypeUID(InstantTriggerHandler.MODULE_TYPE_ID)
                .withConfiguration(new Configuration(configuration)).build();
    }

    private InstantTriggerHandler handler(String dateTime) {
        return new InstantTriggerHandler(trigger(Map.of(InstantTriggerHandler.CFG_DATE_TIME, dateTime)), scheduler);
    }

    @Test
    public void offsetIsRespected() {
        assertEquals(Instant.parse("2026-12-24T21:00:00Z"), handler("2026-12-24T22:00:00+01:00").getInstant());
        assertEquals(Instant.parse("2026-12-24T22:00:00Z"), handler("2026-12-24T22:00Z").getInstant());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "tomorrow", "22:00", "2026-12-24", "2026-12-24T22:00:00", "2026-02-30T22:00:00Z" })
    public void invalidDateTimeIsRejected(String dateTime) {
        assertThrows(IllegalArgumentException.class, () -> handler(dateTime));
    }

    @Test
    public void missingDateTimeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new InstantTriggerHandler(trigger(Map.of()), scheduler));
    }

    @Test
    public void futureInstantIsScheduledAndCancelledOnDispose() {
        Instant instant = Instant.now().plus(Duration.ofHours(1));
        doReturn(schedule).when(scheduler).at(any(SchedulerRunnable.class), any(Instant.class));

        InstantTriggerHandler handler = handler(instant.toString());
        handler.setCallback(callback);
        verify(scheduler).at((SchedulerRunnable) handler, instant);

        handler.dispose();
        verify(schedule).cancel(true);
    }

    @Test
    public void pastInstantIsNotScheduled() {
        handler("2020-01-01T00:00:00Z").setCallback(callback);

        verifyNoInteractions(scheduler);
    }

    @Test
    public void runTriggersRule() {
        Trigger trigger = trigger(Map.of(InstantTriggerHandler.CFG_DATE_TIME, "2020-01-01T00:00:00Z"));
        InstantTriggerHandler handler = new InstantTriggerHandler(trigger, scheduler);
        handler.setCallback(callback);
        handler.run();

        verify(callback).triggered(eq(trigger), any());
    }

    @Test
    public void temporalAdjusterMatchesExactlyOnce() {
        SchedulerTemporalAdjuster adjuster = handler("2026-12-24T22:00:00+01:00").getTemporalAdjuster();
        ZonedDateTime expected = ZonedDateTime.of(2026, 12, 24, 16, 0, 0, 0, ZoneId.of("America/New_York"));

        ZonedDateTime first = expected.minusDays(1).with(adjuster);
        assertEquals(expected, first);
        assertFalse(adjuster.isDone(first));
        assertTrue(adjuster.isDone(first.with(adjuster)));
        assertTrue(adjuster.isDone(expected.plusDays(1).with(adjuster)));
    }
}
