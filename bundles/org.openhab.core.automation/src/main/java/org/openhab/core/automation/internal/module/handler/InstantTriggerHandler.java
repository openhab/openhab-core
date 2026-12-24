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

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.Temporal;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.automation.ModuleHandlerCallback;
import org.openhab.core.automation.Trigger;
import org.openhab.core.automation.events.AutomationEventFactory;
import org.openhab.core.automation.events.TimerEvent;
import org.openhab.core.automation.handler.BaseTriggerModuleHandler;
import org.openhab.core.automation.handler.TimeBasedTriggerHandler;
import org.openhab.core.automation.handler.TriggerHandlerCallback;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.scheduler.SchedulerRunnable;
import org.openhab.core.scheduler.SchedulerTemporalAdjuster;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is a ModuleHandler implementation for Triggers which trigger the rule once at a fixed point in time.
 * <p>
 * The point in time is configured as ISO-8601 date and time including a UTC offset, so that it does not depend on the
 * time zone of the server. The trigger never fires on its own for a point in time that has already passed when the rule
 * is activated.
 *
 * @author mueller-ma - Initial contribution
 */
@NonNullByDefault
public class InstantTriggerHandler extends BaseTriggerModuleHandler
        implements SchedulerRunnable, TimeBasedTriggerHandler {

    public static final String MODULE_TYPE_ID = "timer.InstantTrigger";
    public static final String CFG_DATE_TIME = "dateTime";

    private final Logger logger = LoggerFactory.getLogger(InstantTriggerHandler.class);

    private final Scheduler scheduler;
    private final String dateTime;
    private final Instant instant;
    private @Nullable ScheduledCompletableFuture<?> schedule;

    /**
     * @throws IllegalArgumentException if the configured date and time is missing, malformed or has no UTC offset
     */
    public InstantTriggerHandler(Trigger module, Scheduler scheduler) {
        super(module);
        this.scheduler = scheduler;
        if (!(module.getConfiguration().get(CFG_DATE_TIME) instanceof String value)) {
            throw new IllegalArgumentException("'" + CFG_DATE_TIME + "' is missing");
        }
        this.dateTime = value;
        try {
            this.instant = OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("'" + CFG_DATE_TIME
                    + "' is not an ISO-8601 date and time with UTC offset, e.g. 2026-12-24T22:00:00+01:00: " + value,
                    e);
        }
    }

    /**
     * @return the point in time at which the rule is triggered
     */
    public Instant getInstant() {
        return instant;
    }

    @Override
    public synchronized void setCallback(ModuleHandlerCallback callback) {
        super.setCallback(callback);
        cancelSchedule();
        if (instant.isAfter(Instant.now())) {
            schedule = scheduler.at(this, instant);
            logger.debug("Scheduled trigger '{}' at {}.", module.getId(), instant);
        } else {
            logger.debug("Not scheduling trigger '{}', because {} is in the past.", module.getId(), instant);
        }
    }

    @Override
    public synchronized void dispose() {
        cancelSchedule();
        super.dispose();
    }

    private void cancelSchedule() {
        ScheduledCompletableFuture<?> schedule = this.schedule;
        if (schedule != null) {
            schedule.cancel(true);
            this.schedule = null;
        }
    }

    @Override
    public void run() {
        ModuleHandlerCallback callback = this.callback;
        if (callback instanceof TriggerHandlerCallback triggerHandlerCallback) {
            TimerEvent event = AutomationEventFactory.createTimerEvent(module.getTypeUID(),
                    Objects.requireNonNullElse(module.getLabel(), module.getId()), Map.of(CFG_DATE_TIME, dateTime));
            triggerHandlerCallback.triggered(module, Map.of("event", event));
        } else {
            logger.debug("Tried to trigger, but callback isn't available!");
        }
    }

    @Override
    public SchedulerTemporalAdjuster getTemporalAdjuster() {
        return new InstantAdjuster(instant);
    }

    /**
     * Adjusts to a single {@link Instant} and is done for every later point in time.
     */
    private record InstantAdjuster(Instant instant) implements SchedulerTemporalAdjuster {

        @Override
        public Temporal adjustInto(@Nullable Temporal temporal) {
            ZonedDateTime current = ZonedDateTime.from(Objects.requireNonNull(temporal));
            // Like for cron expressions, the current time itself never matches
            return current.toInstant().isBefore(instant) ? instant.atZone(current.getZone()) : current.plusNanos(1);
        }

        @Override
        public boolean isDone(Temporal temporal) {
            return Instant.from(temporal).isAfter(instant);
        }
    }
}
