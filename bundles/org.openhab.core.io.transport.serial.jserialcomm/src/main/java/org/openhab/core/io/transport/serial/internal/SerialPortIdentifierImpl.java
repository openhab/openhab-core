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
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortIdentifierImpl implements SerialPortIdentifier {

    private final Logger logger = LoggerFactory.getLogger(SerialPortIdentifierImpl.class);

    final com.fazecast.jSerialComm.SerialPort id;

    private @Nullable String owner;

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

    @Override
    public SerialPort open(String owner, int timeout) throws PortInUseException {
        if (!id.openPort()) {
            logger.error("Could not open port: {}", getName());
            throw new PortInUseException(new Exception("Could not open port: " + getName()));
        }
        this.owner = owner;
        return new SerialPortImpl(id);
    }

    @Override
    public boolean isCurrentlyOwned() {
        return owner != null;
    }

    @Override
    public @Nullable String getCurrentOwner() {
        return owner;
    }
}
