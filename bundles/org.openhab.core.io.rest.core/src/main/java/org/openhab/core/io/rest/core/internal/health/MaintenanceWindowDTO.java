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
 * A period in which thing status changes are not counted as outages, see
 * {@link org.openhab.core.thing.status.ThingStatusMaintenanceWindow}.
 *
 * @author Arne Seime - Initial contribution
 */
public class MaintenanceWindowDTO {

    public String id;
    public String label;
    /** {@code ONCE} or {@code RECURRING} */
    public String type;
    /** Start of a window that happens once, epoch milliseconds. */
    public Long start;
    /** End of a window that happens once, epoch milliseconds. */
    public Long end;
    /** Days on which a recurring window starts, e.g. {@code MONDAY}; every day if empty. */
    public List<String> days;
    /** Local time at which a recurring window starts, e.g. {@code 03:00}. */
    public String time;
    /** Length of a recurring window in milliseconds. */
    public Long duration;

    /**
     * An occurrence of a maintenance window.
     */
    public static class OccurrenceDTO {
        public long start;
        public long end;
        public String label;
    }
}
