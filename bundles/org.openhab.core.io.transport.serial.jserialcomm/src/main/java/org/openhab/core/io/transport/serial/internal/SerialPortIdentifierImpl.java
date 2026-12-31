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
package org.openhab.core.io.transport.serial.internal;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.io.transport.serial.PortInUseException;
import org.openhab.core.io.transport.serial.SerialPort;
import org.openhab.core.io.transport.serial.SerialPortIdentifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Specific serial port identifier implementation.
 *
 * <p>
 * jSerialComm does not track ownership of ports, and every port lookup creates a new jSerialComm port object. Ownership
 * is therefore tracked per port name in a shared registry so that all identifier instances of the same port report a
 * consistent state.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortIdentifierImpl implements SerialPortIdentifier {

    private static final int OPEN_RETRY_DELAY_MS = 100;

    // Tracks the open port, its owner and the port instance that opened it, per port name.
    private static final Map<String, OpenPort> OPEN_PORTS = new ConcurrentHashMap<>();

    private final Logger logger = LoggerFactory.getLogger(SerialPortIdentifierImpl.class);

    final com.fazecast.jSerialComm.SerialPort id;

    /**
     * Constructor.
     *
     * @param id the underlying serial port implementation
     */
    public SerialPortIdentifierImpl(final com.fazecast.jSerialComm.SerialPort id) {
        this.id = id;
    }

    @Override
    public String getName() {
        return PortNameUtil.getSystemPortName(id);
    }

    /**
     * Opens the port, waiting up to the given timeout while the port is busy, for example because it is opened by
     * another identifier or by an external application.
     *
     * <p>
     * Only one port instance can be open for a port at any time. Closing the returned port releases the ownership,
     * after which the port can be opened again.
     *
     * <p>
     * The method is not synchronized: the ownership registry below makes the acquisition atomic for the port as a
     * whole, and keeping a waiting caller off the identifier monitor lets a second caller start its own timeout
     * immediately instead of queueing behind the first caller's retries.
     */
    @Override
    public SerialPort open(final String owner, final int timeout) throws PortInUseException {
        final String name = getName();
        // A monotonic clock is used because a step of the wall clock (for example by NTP) must not shorten or
        // lengthen the waiting period
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeout));
        while (true) {
            // While the port is owned by another identifier, the native open is skipped: it is bound to fail.
            if (!OPEN_PORTS.containsKey(name) && id.openPort()) {
                break;
            }
            final long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                logger.debug("Could not open port {} within {} ms", name, timeout);
                throw new PortInUseException(new Exception("Could not open port: " + name));
            }
            // Clip the retry delay to the remaining time so that the documented waiting period is not exceeded
            try {
                final long sleepMillis = Math.min(OPEN_RETRY_DELAY_MS,
                        Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                Thread.sleep(sleepMillis);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PortInUseException(new Exception("Interrupted while opening port: " + name, e));
            }
        }
        final SerialPort port = new SerialPortImpl(id, this);
        final OpenPort opened = new OpenPort(owner, port);
        if (OPEN_PORTS.putIfAbsent(name, opened) != null) {
            // The port was opened by another identifier meanwhile; close the native port this identifier opened.
            port.close();
            throw new PortInUseException(new Exception("Port is already open: " + name));
        }
        return port;
    }

    @Override
    public boolean isCurrentlyOwned() {
        return OPEN_PORTS.containsKey(getName());
    }

    @Override
    public @Nullable String getCurrentOwner() {
        final OpenPort current = OPEN_PORTS.get(getName());
        return current != null ? current.owner() : null;
    }

    /**
     * Releases the ownership acquired by the given port instance. Only the port instance that last opened the port
     * clears the registry, so a repeated close of a superseded port has no effect.
     */
    // The identity comparison is intentional: only the very port instance that opened the port may release it.
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    void releaseOwnership(final SerialPort port) {
        OPEN_PORTS.computeIfPresent(getName(), (name, current) -> current.port() == port ? null : current);
    }

    private record OpenPort(String owner, SerialPort port) {
    }
}
