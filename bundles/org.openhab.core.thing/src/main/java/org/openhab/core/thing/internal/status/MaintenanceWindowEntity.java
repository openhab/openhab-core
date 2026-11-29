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
 * Persisted form of a {@link org.openhab.core.thing.status.ThingStatusMaintenanceWindow}. Times are epoch
 * milliseconds, the start time of a recurring window is an ISO local time and its duration is in milliseconds.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public class MaintenanceWindowEntity {

    public @Nullable String label;
    public @Nullable String type;
    public @Nullable Long start;
    public @Nullable Long end;
    public List<String> days = new ArrayList<>();
    public @Nullable String time;
    public @Nullable Long duration;
}
