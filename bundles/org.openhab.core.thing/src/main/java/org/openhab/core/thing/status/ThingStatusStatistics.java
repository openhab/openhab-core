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
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;

/**
 * Status statistics for a single thing.
 * <p>
 * Except where noted otherwise, the values cover the retention window, which runs from {@code windowStart} to now.
 * Durations only count time during which openHAB was running.
 *
 * @param thingUID the thing
 * @param bridgeUID the bridge of the thing, or {@code null} if it is a standalone thing
 * @param currentStatus the last recorded status, with its latest description
 * @param currentStatusSince when the last recorded status was entered
 * @param windowStart start of the period covered by the window values
 * @param ownOutages number of outages caused by the thing itself in the window
 * @param bridgeOutages number of outages caused by the bridge in the window
 * @param onlineDuration total time ONLINE in the window
 * @param outageDuration total time in outages in the window
 * @param averageUptime average length of an ONLINE period in the window, or {@code null} if there was none
 * @param averageOutageDuration average length of an outage in the window, or {@code null} if there was none
 * @param lastOutage the most recent outage in the window, or {@code null}
 * @param longestOutage the longest outage in the window, or {@code null}
 * @param ownOutagesTotal number of outages caused by the thing itself since tracking started (not pruned). Counted
 *            when an outage starts, skipping outages that start in a maintenance window at that time. Unlike
 *            {@code ownOutages}, it does not follow maintenance windows that are added, changed or removed later.
 * @param bridgeOutagesTotal number of outages caused by the bridge since tracking started (not pruned), counted like
 *            {@code ownOutagesTotal}
 * @param dismissedAt when the issues of the thing were last dismissed, or {@code null}
 * @param unacknowledgedOwnOutages own outages in the window that started after {@code dismissedAt}
 * @param unacknowledgedBridgeOutages bridge outages in the window that started after {@code dismissedAt}
 * @param silenced whether the thing has been silenced, i.e. it is known to misbehave and should not be reported
 * @param bridgeSilenced whether the bridge of the thing has been silenced
 * @param needsAttention whether the thing needs attention: it is not silenced, and it is not online, or it has outages
 *            that were not dismissed. Disabled things are intentionally offline and do not need attention, nor do
 *            problems caused by a silenced bridge.
 *
 * @author Arne Seime - Initial contribution
 * @since 5.3
 */
@NonNullByDefault
public record ThingStatusStatistics(ThingUID thingUID, @Nullable ThingUID bridgeUID, ThingStatusInfo currentStatus,
        Instant currentStatusSince, Instant windowStart, int ownOutages, int bridgeOutages, Duration onlineDuration,
        Duration outageDuration, @Nullable Duration averageUptime, @Nullable Duration averageOutageDuration,
        @Nullable ThingStatusOutage lastOutage, @Nullable ThingStatusOutage longestOutage, long ownOutagesTotal,
        long bridgeOutagesTotal, @Nullable Instant dismissedAt, int unacknowledgedOwnOutages,
        int unacknowledgedBridgeOutages, boolean silenced, boolean bridgeSilenced, boolean needsAttention) {
}
