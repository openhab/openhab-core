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

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A period in which a thing that was {@link org.openhab.core.thing.ThingStatus#ONLINE ONLINE} was not online for a
 * reason other than an intentional lifecycle change, such as being disabled, removed or re-initialized.
 * <p>
 * An outage ends when the thing is ONLINE again, when it enters an intentional lifecycle state, or when openHAB
 * stops.
 *
 * @param start when the thing left ONLINE
 * @param end when the outage ended, or {@code null} if it is still ongoing
 * @param cause what caused the thing to leave ONLINE
 * @param duration how long the outage lasted, or has lasted so far if it is ongoing
 *
 * @author Arne Seime - Initial contribution
 * @since 5.3
 */
@NonNullByDefault
public record ThingStatusOutage(Instant start, @Nullable Instant end, Cause cause, Duration duration) {

    /**
     * What caused a thing to leave ONLINE.
     */
    public enum Cause {
        /** The thing itself reported a problem. */
        OWN,
        /**
         * The bridge of the thing was not available
         * ({@link org.openhab.core.thing.ThingStatusDetail#BRIDGE_OFFLINE BRIDGE_OFFLINE} or
         * {@link org.openhab.core.thing.ThingStatusDetail#BRIDGE_UNINITIALIZED BRIDGE_UNINITIALIZED}).
         */
        BRIDGE
    }

    /**
     * @return {@code true} if the outage has not ended yet
     */
    public boolean isOngoing() {
        return end == null;
    }
}
