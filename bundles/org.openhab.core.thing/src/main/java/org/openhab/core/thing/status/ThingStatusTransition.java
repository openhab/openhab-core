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

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingStatusInfo;

/**
 * A recorded change of a thing's status.
 * <p>
 * When the tracker first sees a thing, or sees it in a state that differs from the last recorded one (for example
 * after a restart), it records an observation. For an observation {@code from} may equal {@code to}.
 * <p>
 * A change of only the description, for example a binding counting its reconnection attempts, is not recorded as a
 * transition of its own. The description of {@code to} stays the one the status started with, which usually tells the
 * cause, and the latest description is kept separately.
 *
 * @param timestamp when the change was observed
 * @param from the status before the change
 * @param to the status after the change, with the description it started with
 * @param descriptionChanges how often the description changed later while the status stayed the same
 * @param latestDescription the latest description, if it changed ({@code descriptionChanges > 0})
 * @param latestDescriptionAt when the description changed last, or {@code null} if it did not change
 *
 * @author Arne Seime - Initial contribution
 * @since 5.3
 */
@NonNullByDefault
public record ThingStatusTransition(Instant timestamp, ThingStatusInfo from, ThingStatusInfo to, int descriptionChanges,
        @Nullable String latestDescription, @Nullable Instant latestDescriptionAt) {

    /**
     * Creates a transition whose description did not change later.
     */
    public ThingStatusTransition(Instant timestamp, ThingStatusInfo from, ThingStatusInfo to) {
        this(timestamp, from, to, 0, null, null);
    }
}
