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
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingUID;

/**
 * Records thing status changes so that things which go offline from time to time can be found.
 * <p>
 * The history is persisted and survives restarts. Transitions older than the configured retention period are pruned,
 * and the number of transitions kept per thing is limited. Implementations are thread-safe.
 *
 * @author Arne Seime - Initial contribution
 * @since 5.3
 */
@NonNullByDefault
public interface ThingStatusHistoryService {

    /**
     * @return when tracking of thing status changes started for the first time
     */
    Instant getTrackingStart();

    /**
     * @return statistics for every thing currently known to the thing registry
     */
    List<ThingStatusStatistics> getStatistics();

    /**
     * @param thingUID the thing
     * @return statistics for the thing, or {@code null} if nothing has been recorded for it
     */
    @Nullable
    ThingStatusStatistics getStatistics(ThingUID thingUID);

    /**
     * @param thingUID the thing
     * @return the recorded transitions of the thing, oldest first; empty if nothing has been recorded for it
     */
    List<ThingStatusTransition> getTransitions(ThingUID thingUID);

    /**
     * @param thingUID the thing
     * @return the outages of the thing in the retention window, oldest first
     */
    List<ThingStatusOutage> getOutages(ThingUID thingUID);

    /**
     * Acknowledges all outages of the thing up to now. Outages that start later are reported again.
     *
     * @param thingUID the thing
     */
    void dismiss(ThingUID thingUID);

    /**
     * Silences or unsilences a thing. A silenced thing is still tracked but is meant to be left out of health
     * reports. The setting is persisted.
     *
     * @param thingUID the thing
     * @param silenced {@code true} to silence the thing, {@code false} to report it again
     */
    void setSilenced(ThingUID thingUID, boolean silenced);

    /**
     * @return the configured maintenance windows
     */
    List<ThingStatusMaintenanceWindow> getMaintenanceWindows();

    /**
     * Adds a maintenance window, or replaces the one with the same id. The window is persisted and also applies to
     * the recorded history.
     *
     * @param window the window
     */
    void saveMaintenanceWindow(ThingStatusMaintenanceWindow window);

    /**
     * @param id the id of the window
     * @return {@code true} if the window existed and was removed
     */
    boolean removeMaintenanceWindow(String id);

    /**
     * @param from start of the period of interest
     * @param to end of the period of interest
     * @return the occurrences of all maintenance windows that overlap the period, ordered by start
     */
    List<ThingStatusMaintenanceWindow.Occurrence> getMaintenanceOccurrences(Instant from, Instant to);
}
