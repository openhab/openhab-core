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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.io.transport.modbus.endpoint.ModbusSlaveEndpoint;

/**
 * Tracks failed connection attempts per endpoint, so that a lost connection can be reported once when it is lost and
 * once when it is restored, instead of once for every failed attempt.
 *
 * @author Christian Schreiner - Initial contribution
 */
@NonNullByDefault
class ConnectFailureTracker {

    /**
     * Failed connection attempts since the last successful connection.
     *
     * @param sinceMillis time of the first failed attempt
     * @param failedAttempts number of failed attempts
     */
    record Outage(long sinceMillis, int failedAttempts) {
    }

    private final Map<ModbusSlaveEndpoint, Outage> outages = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    ConnectFailureTracker() {
        this(System::currentTimeMillis);
    }

    ConnectFailureTracker(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Records a failed connection attempt.
     *
     * @return whether this is the first failed attempt since the last successful connection
     */
    boolean failed(ModbusSlaveEndpoint endpoint) {
        Outage outage = outages.merge(endpoint, new Outage(clock.getAsLong(), 1),
                (old, first) -> new Outage(old.sinceMillis(), old.failedAttempts() + 1));
        return outage.failedAttempts() == 1;
    }

    /**
     * Records a successful connection.
     *
     * @return the outage that ended with this connection, or null if the previous attempt was successful
     */
    @Nullable
    Outage connected(ModbusSlaveEndpoint endpoint) {
        return outages.remove(endpoint);
    }

    /** Forgets the failed attempts, e.g. when the endpoint is no longer used. */
    void forget(ModbusSlaveEndpoint endpoint) {
        outages.remove(endpoint);
    }

    /** Seconds since the start of the outage. */
    long secondsSince(Outage outage) {
        return Math.max(0, clock.getAsLong() - outage.sinceMillis()) / 1000;
    }
}
