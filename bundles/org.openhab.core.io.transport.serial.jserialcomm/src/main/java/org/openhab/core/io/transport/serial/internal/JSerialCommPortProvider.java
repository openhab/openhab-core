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

import java.net.URI;
import java.util.Arrays;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.io.transport.serial.ProtocolType;
import org.openhab.core.io.transport.serial.ProtocolType.PathType;
import org.openhab.core.io.transport.serial.SerialPortIdentifier;
import org.openhab.core.io.transport.serial.SerialPortProvider;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortInvalidPortException;

/**
 * Serial port provider that lists and opens serial ports using jSerialComm.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
@Component(service = SerialPortProvider.class)
public class JSerialCommPortProvider implements SerialPortProvider {

    private final Logger logger = LoggerFactory.getLogger(JSerialCommPortProvider.class);

    @Override
    public @Nullable SerialPortIdentifier getPortIdentifier(URI port) {
        String portPathAsString = port.getPath();
        try {
            SerialPort sp = SerialPort.getCommPort(portPathAsString);
            if (!portExists(sp)) {
                logger.debug("No SerialPortIdentifier found for: {}", portPathAsString);
                return null;
            }
            return new SerialPortIdentifierImpl(sp);
        } catch (SerialPortInvalidPortException e) {
            logger.debug("No SerialPortIdentifier found for: {}", portPathAsString, e);
            return null;
        }
    }

    @Override
    public Stream<ProtocolType> getAcceptedProtocols() {
        return Stream.of(new ProtocolType(PathType.LOCAL, "jserialcomm"));
    }

    @Override
    public Stream<SerialPortIdentifier> getSerialPortIdentifiers() {
        return Arrays.stream(SerialPort.getCommPorts()).map(sid -> new SerialPortIdentifierImpl(sid));
    }

    /**
     * Checks whether the port is a known system port.
     *
     * <p>
     * On Windows {@link SerialPort#getCommPort(String)} does not check that the port exists, so a nonexistent port
     * descriptor results in a port object that can never be opened. On all other platforms a nonexistent port already
     * fails during port creation.
     */
    private static boolean portExists(final SerialPort sp) {
        if (!"Windows".equals(System.getProperty("os.name", ""))) {
            return true;
        }
        final String portName = PortNameUtil.getSystemPortName(sp);
        return Arrays.stream(SerialPort.getCommPorts())
                .anyMatch(existing -> portName.equals(PortNameUtil.getSystemPortName(existing)));
    }
}
