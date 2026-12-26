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
package org.openhab.core.energy;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The moment by which a {@link Demand} must be met.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface Deadline permits Deadline.At, Deadline.Daily {

    /**
     * Resolves this deadline to an absolute instant. A daily deadline resolves to its next occurrence at or after the
     * reference moment; a one-off deadline resolves to its fixed instant, which may lie before the reference.
     *
     * @param reference the moment to resolve against, carrying the site's time zone
     * @return the absolute deadline instant
     */
    Instant resolve(ZonedDateTime reference);

    /**
     * A one-off deadline at a fixed absolute instant.
     *
     * @param instant the absolute deadline
     *
     * @author Stamate Viorel - Initial contribution
     */
    record At(Instant instant) implements Deadline {

        @Override
        public Instant resolve(ZonedDateTime reference) {
            return instant;
        }
    }

    /**
     * A deadline that recurs every day at the same local time. Windows wrap past midnight: if the local time has
     * already passed on the reference day, the deadline is the same local time on the following day.
     *
     * @param localTime the daily local deadline time
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Daily(LocalTime localTime) implements Deadline {

        @Override
        public Instant resolve(ZonedDateTime reference) {
            LocalDateTime wanted = LocalDateTime.of(reference.toLocalDate(), localTime);
            for (ZoneOffset offset : reference.getZone().getRules().getValidOffsets(wanted)) {
                Instant occurrence = wanted.toInstant(offset);
                if (!occurrence.isBefore(reference.toInstant())) {
                    return occurrence;
                }
            }
            ZonedDateTime today = reference.with(localTime);
            if (!today.isBefore(reference)) {
                return today.toInstant();
            }
            return ZonedDateTime.of(reference.toLocalDate().plusDays(1), localTime, reference.getZone()).toInstant();
        }
    }

    /**
     * Creates a one-off deadline at the given instant.
     *
     * @param instant the absolute deadline
     */
    static Deadline at(Instant instant) {
        return new At(instant);
    }

    /**
     * Creates a deadline that recurs every day at the given local time.
     *
     * @param localTime the daily local deadline time
     */
    static Deadline daily(LocalTime localTime) {
        return new Daily(localTime);
    }
}
