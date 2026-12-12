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
 * Persisted tracker state that is not specific to a thing. Times are epoch milliseconds.
 * <p>
 * Sessions are the periods in which openHAB was running. They are needed so that time during which openHAB was
 * stopped is counted neither as uptime nor as outage.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public class HistoryMetaEntity {

    public long trackingStart;
    /** Start of the running session; {@code null} after a clean shutdown. */
    public @Nullable Long currentSessionStart;
    /** Last time the running session was known to be alive, used to close the session after a crash. */
    public @Nullable Long heartbeat;
    public List<SessionEntity> sessions = new ArrayList<>();

    /**
     * A closed session.
     */
    public static class SessionEntity {
        public long start;
        public long end;

        public SessionEntity() {
        }

        public SessionEntity(long start, long end) {
            this.start = start;
            this.end = end;
        }
    }
}
