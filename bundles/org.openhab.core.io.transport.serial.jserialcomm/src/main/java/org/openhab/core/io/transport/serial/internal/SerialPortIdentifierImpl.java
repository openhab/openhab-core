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
 * jSerialComm does not track ownership of ports. Ownership is therefore tracked per native port in a shared registry so
 * that all identifier instances of the same port report a consistent state.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortIdentifierImpl implements SerialPortIdentifier {

    private static final int OPEN_RETRY_DELAY_MS = 100;

    // Tracks the open port, its owner and the port instance that opened it, per native serial port.
    private static final Map<com.fazecast.jSerialComm.SerialPort, OpenPort> OPEN_PORTS = new ConcurrentHashMap<>();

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
     * Opens the port, waiting up to the given timeout while the port is busy.
     *
     * <p>
     * Only one port instance can be open for a port at any time. Closing the returned port releases the ownership,
     * after which the port can be opened again.
     */
    @Override
    public synchronized SerialPort open(final String owner, final int timeout) throws PortInUseException {
        final OpenPort current = OPEN_PORTS.get(id);
        if (current != null) {
            logger.debug("Port {} is already open by {}", getName(), current.owner());
            throw new PortInUseException(new Exception("Port is already open: " + getName()));
        }
        final long deadline = System.currentTimeMillis() + Math.max(0, timeout);
        while (!id.openPort()) {
            if (System.currentTimeMillis() >= deadline) {
                logger.debug("Could not open port {} within {} ms", getName(), timeout);
                throw new PortInUseException(new Exception("Could not open port: " + getName()));
            }
            try {
                Thread.sleep(OPEN_RETRY_DELAY_MS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PortInUseException(new Exception("Interrupted while opening port: " + getName(), e));
            }
        }
        final SerialPort port = new SerialPortImpl(id, this);
        final OpenPort opened = new OpenPort(owner, port);
        if (OPEN_PORTS.putIfAbsent(id, opened) != null) {
            port.close();
            throw new PortInUseException(new Exception("Port is already open: " + getName()));
        }
        return port;
    }

    @Override
    public boolean isCurrentlyOwned() {
        return OPEN_PORTS.containsKey(id);
    }

    @Override
    public @Nullable String getCurrentOwner() {
        final OpenPort current = OPEN_PORTS.get(id);
        return current != null ? current.owner() : null;
    }

    /**
     * Releases the ownership acquired by the given port instance. Only the port instance that last opened the port
     * clears the registry, so a repeated close of a superseded port has no effect.
     */
    // The identity comparison is intentional: only the very port instance that opened the port may release it.
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    void releaseOwnership(final SerialPort port) {
        OPEN_PORTS.computeIfPresent(id, (nativePort, current) -> current.port() == port ? null : current);
    }

    private record OpenPort(String owner, SerialPort port) {
    }
}
