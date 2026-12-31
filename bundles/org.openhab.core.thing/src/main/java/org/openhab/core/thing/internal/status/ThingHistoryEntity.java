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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Persisted status history of a single thing. Times are epoch milliseconds; statuses are stored as enum names so that
 * the JSON stays readable and robust against enum changes.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public class ThingHistoryEntity {

    public List<TransitionEntity> transitions = new ArrayList<>();
    public long ownOutagesTotal;
    public long bridgeOutagesTotal;
    public @Nullable Long dismissedAt;
    public boolean silenced;
    public @Nullable Long removedAt;

    /**
     * A single persisted status transition. Later changes of only the description are kept in the latest description
     * fields; {@link #toDescription} stays the description the status started with.
     */
    public static class TransitionEntity {
        public long timestamp;
        public @Nullable String fromStatus;
        public @Nullable String fromDetail;
        public @Nullable String fromDescription;
        public @Nullable String toStatus;
        public @Nullable String toDetail;
        public @Nullable String toDescription;
        // null rather than 0, so that it is not stored with every transition
        public @Nullable Integer descriptionChanges;
        public @Nullable String latestDescription;
        public @Nullable Long latestDescriptionAt;
    }
}
