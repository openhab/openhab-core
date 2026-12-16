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
package org.openhab.core.io.transport.modbus.internal.pooling;

import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.io.transport.modbus.endpoint.ModbusSlaveEndpoint;
import org.openhab.core.io.transport.modbus.endpoint.ModbusTCPSlaveEndpoint;

/**
 * Tests for {@link ConnectFailureTracker}.
 *
 * @author Christian Schreiner - Initial contribution
 */
@NonNullByDefault
class ConnectFailureTrackerTest {

    private static final ModbusSlaveEndpoint ENDPOINT = new ModbusTCPSlaveEndpoint("192.0.2.1", 502, false);
    private static final ModbusSlaveEndpoint OTHER = new ModbusTCPSlaveEndpoint("192.0.2.2", 502, false);

    private long now = 1_000_000;
    private final ConnectFailureTracker tracker = new ConnectFailureTracker(() -> now);

    @Test
    void onlyTheFirstFailureOfAnOutageIsReported() {
        assertTrue(tracker.failed(ENDPOINT));
        now += 15_000;
        assertFalse(tracker.failed(ENDPOINT));
        now += 15_000;
        assertFalse(tracker.failed(ENDPOINT));
    }

    @Test
    void connectionEndsTheOutage() {
        assertNull(tracker.connected(ENDPOINT), "no outage before the first failure");

        tracker.failed(ENDPOINT);
        now += 60_000;
        tracker.failed(ENDPOINT);
        now += 125_500;
        ConnectFailureTracker.Outage outage = tracker.connected(ENDPOINT);

        assertNotNull(outage);
        assertEquals(2, outage.failedAttempts());
        assertEquals(185, tracker.secondsSince(outage));
        assertNull(tracker.connected(ENDPOINT), "reported once");
        assertTrue(tracker.failed(ENDPOINT), "the next failure starts a new outage");
    }

    @Test
    void endpointsAreTrackedSeparately() {
        assertTrue(tracker.failed(ENDPOINT));
        assertTrue(tracker.failed(OTHER));
        assertNotNull(tracker.connected(OTHER));
        assertFalse(tracker.failed(ENDPOINT));
    }

    @Test
    void forgottenOutageIsReportedAgain() {
        tracker.failed(ENDPOINT);
        tracker.forget(ENDPOINT);

        assertNull(tracker.connected(ENDPOINT));
        assertTrue(tracker.failed(ENDPOINT));
    }
}
