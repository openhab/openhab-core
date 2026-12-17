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

/**
 * Status health of all things.
 *
 * @author Arne Seime - Initial contribution
 */
public class ThingHealthSummaryDTO {

    /** When tracking of thing status changes started, epoch milliseconds. */
    public long trackingStart;
    /** Number of things that need attention, see {@link ThingHealthDTO#issue}. */
    public int issueCount;
    public List<ThingHealthDTO> things;
    /** Maintenance windows that are active right now. */
    public List<MaintenanceWindowDTO.OccurrenceDTO> activeMaintenance;
}
