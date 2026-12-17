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

import java.util.List;

import org.openhab.core.thing.ThingStatusInfo;

/**
 * Status health of a single thing. Times are epoch milliseconds and durations are milliseconds.
 *
 * @author Arne Seime - Initial contribution
 */
public class ThingHealthDTO {

    public String UID;
    public String label;
    public String thingTypeUID;
    public String bridgeUID;
    public ThingStatusInfo statusInfo;
    public long statusSince;
    public long windowStart;

    public int ownOutages;
    public int bridgeOutages;
    public long onlineDuration;
    public long outageDuration;
    public Long averageUptime;
    public Long averageOutageDuration;
    public OutageDTO lastOutage;
    public OutageDTO longestOutage;
    public long ownOutagesTotal;
    public long bridgeOutagesTotal;

    public Long dismissedAt;
    public int unacknowledgedOwnOutages;
    public int unacknowledgedBridgeOutages;
    public boolean silenced;
    /** {@code true} if the bridge of the thing is silenced, so bridge-caused problems are not reported */
    public boolean bridgeSilenced;
    /** {@code true} if the thing currently needs attention: it is not online or has unacknowledged outages */
    public boolean issue;

    /** Only set when a single thing is requested. */
    public List<OutageDTO> outages;
    /** Only set when a single thing is requested. */
    public List<TransitionDTO> transitions;
    /** Occurrences of maintenance windows since {@link #windowStart}; only set when a single thing is requested. */
    public List<MaintenanceWindowDTO.OccurrenceDTO> maintenance;

    /**
     * An outage of a thing.
     */
    public static class OutageDTO {
        public long start;
        public Long end;
        public String cause;
        public long duration;
    }

    /**
     * A recorded status transition. The description of {@link #to} is the one the status started with; later changes
     * of only the description are counted, and the latest one is kept.
     */
    public static class TransitionDTO {
        public long timestamp;
        public ThingStatusInfo from;
        public ThingStatusInfo to;
        public int descriptionChanges;
        /** Only set if the description changed. */
        public String latestDescription;
        /** Only set if the description changed. */
        public Long latestDescriptionAt;
    }
}
