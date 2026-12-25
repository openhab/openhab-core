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
package org.openhab.core.thing.status;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A period in which thing status changes are expected, e.g. because of an upstream service window or a nightly router
 * reboot. It applies to all things: an outage that starts in a maintenance window and ends before the window ends is
 * not counted. If the thing is still not online when the window ends, the outage is counted from the end of the
 * window.
 * <p>
 * A window either happens {@link Type#ONCE once}, from {@link #start()} to {@link #end()}, or is
 * {@link Type#RECURRING recurring}: it then starts at {@link #time()} in the system time zone on each of the
 * {@link #days()} (every day if empty), and lasts for {@link #duration()}.
 * <p>
 * Windows are stored with millisecond precision, so start, end and duration are truncated to milliseconds.
 *
 * @param id unique identifier
 * @param label name shown to the user
 * @param type whether the window happens once or recurs
 * @param start start of a window that happens once
 * @param end end of a window that happens once
 * @param days days on which a recurring window starts; every day if empty
 * @param time local time at which a recurring window starts
 * @param duration length of a recurring window, at most one day
 *
 * @author Arne Seime - Initial contribution
 * @since 5.3
 */
@NonNullByDefault
public record ThingStatusMaintenanceWindow(String id, String label, Type type, @Nullable Instant start,
        @Nullable Instant end, Set<DayOfWeek> days, @Nullable LocalTime time, @Nullable Duration duration) {

    public enum Type {
        ONCE,
        RECURRING
    }

    /**
     * A single occurrence of a maintenance window.
     */
    public record Occurrence(Instant start, Instant end, String label) {
    }

    /**
     * @throws IllegalArgumentException if the values required for the type are missing or invalid
     */
    public ThingStatusMaintenanceWindow {
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        days = Set.copyOf(days);
        start = start != null ? start.truncatedTo(ChronoUnit.MILLIS) : null;
        end = end != null ? end.truncatedTo(ChronoUnit.MILLIS) : null;
        duration = duration != null ? duration.truncatedTo(ChronoUnit.MILLIS) : null;
        if (type == Type.ONCE) {
            if (start == null || end == null || !end.isAfter(start)) {
                throw new IllegalArgumentException("a window that happens once needs a start before its end");
            }
        } else {
            if (time == null || duration == null || duration.isNegative() || duration.isZero()
                    || duration.compareTo(Duration.ofDays(1)) > 0) {
                throw new IllegalArgumentException(
                        "a recurring window needs a start time and a duration of more than zero and at most one day");
            }
        }
    }

    /**
     * @param from start of the period of interest
     * @param to end of the period of interest
     * @param zone time zone in which the time of a recurring window is interpreted
     * @return the occurrences that overlap the period, oldest first
     */
    public List<Occurrence> occurrences(Instant from, Instant to, ZoneId zone) {
        List<Occurrence> result = new ArrayList<>();
        Instant onceStart = start;
        Instant onceEnd = end;
        LocalTime startTime = time;
        Duration length = duration;
        if (type == Type.ONCE && onceStart != null && onceEnd != null) {
            if (onceEnd.isAfter(from) && onceStart.isBefore(to)) {
                result.add(new Occurrence(onceStart, onceEnd, label));
            }
        } else if (type == Type.RECURRING && startTime != null && length != null) {
            // an occurrence that started earlier may still be running at the start of the period; a window of at most
            // one day can span two calendar days when the clocks are changed
            LocalDate last = to.atZone(zone).toLocalDate();
            for (LocalDate date = from.atZone(zone).toLocalDate().minusDays(2); !date.isAfter(last); date = date
                    .plusDays(1)) {
                if (!days.isEmpty() && !days.contains(date.getDayOfWeek())) {
                    continue;
                }
                Instant occurrenceStart = date.atTime(startTime).atZone(zone).toInstant();
                Instant occurrenceEnd = occurrenceStart.plus(length);
                if (occurrenceEnd.isAfter(from) && occurrenceStart.isBefore(to)) {
                    result.add(new Occurrence(occurrenceStart, occurrenceEnd, label));
                }
            }
        }
        return result;
    }
}
