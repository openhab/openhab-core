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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openhab.core.io.transport.serial.ProtocolType;
import org.openhab.core.io.transport.serial.SerialPortIdentifier;

import com.fazecast.jSerialComm.SerialPortInvalidPortException;

/**
 * Tests for class {@link JSerialCommPortProvider}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class JSerialCommPortProviderTest {

    private final JSerialCommPortProvider provider = new JSerialCommPortProvider();

    @Test
    public void acceptedProtocol() {
        List<ProtocolType> protocols = provider.getAcceptedProtocols().toList();
        assertEquals(1, protocols.size());
        assertEquals("jserialcomm", protocols.get(0).getScheme());
        assertEquals(ProtocolType.PathType.LOCAL, protocols.get(0).getPathType());
    }

    @Test
    public void getPortIdentifierForInvalidPortReturnsNull() throws Exception {
        try (MockedStatic<com.fazecast.jSerialComm.SerialPort> mocked = mockStatic(
                com.fazecast.jSerialComm.SerialPort.class)) {
            mocked.when(() -> com.fazecast.jSerialComm.SerialPort.getCommPort(anyString()))
                    .thenThrow(new SerialPortInvalidPortException("invalid port", null));
            assertNull(provider.getPortIdentifier(URI.create("jserialcomm:/dev/doesnotexist")));
        }
    }

    @Test
    public void getPortIdentifierReturnsIdentifier() throws Exception {
        try (MockedStatic<com.fazecast.jSerialComm.SerialPort> mocked = mockStatic(
                com.fazecast.jSerialComm.SerialPort.class)) {
            com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(sp.getSystemPortName()).thenReturn("/dev/ttyUSB0");
            when(sp.getSystemPortPath()).thenReturn("/dev/ttyUSB0");
            mocked.when(() -> com.fazecast.jSerialComm.SerialPort.getCommPort(anyString())).thenReturn(sp);
            // On non-Windows platforms the port existence is assumed, on Windows it is checked against the
            // enumerated ports
            mocked.when(com.fazecast.jSerialComm.SerialPort::getCommPorts)
                    .thenReturn(new com.fazecast.jSerialComm.SerialPort[] { sp });
            SerialPortIdentifier identifier = provider.getPortIdentifier(URI.create("jserialcomm:/dev/ttyUSB0"));
            assertNotNull(identifier);
            assertEquals("/dev/ttyUSB0", identifier.getName());
        }
    }

    @Test
    public void getSerialPortIdentifiers() throws Exception {
        try (MockedStatic<com.fazecast.jSerialComm.SerialPort> mocked = mockStatic(
                com.fazecast.jSerialComm.SerialPort.class)) {
            com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(sp.getSystemPortName()).thenReturn("/dev/ttyUSB0");
            when(sp.getSystemPortPath()).thenReturn("/dev/ttyUSB0");
            mocked.when(com.fazecast.jSerialComm.SerialPort::getCommPorts)
                    .thenReturn(new com.fazecast.jSerialComm.SerialPort[] { sp });
            List<SerialPortIdentifier> identifiers = provider.getSerialPortIdentifiers().toList();
            assertEquals(1, identifiers.size());
            assertEquals("/dev/ttyUSB0", identifiers.get(0).getName());
        }
    }

    @Test
    public void portExistsOnWindowsReturnsTrueForExistingPort() {
        try (MockedStatic<com.fazecast.jSerialComm.SerialPort> mocked = mockStatic(
                com.fazecast.jSerialComm.SerialPort.class)) {
            com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(sp.getSystemPortName()).thenReturn("COM5");
            com.fazecast.jSerialComm.SerialPort existing = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(existing.getSystemPortName()).thenReturn("COM5");
            mocked.when(com.fazecast.jSerialComm.SerialPort::getCommPorts)
                    .thenReturn(new com.fazecast.jSerialComm.SerialPort[] { existing });
            // Versioned Windows names must be recognized
            assertTrue(JSerialCommPortProvider.portExists("Windows 10", sp));
            assertTrue(JSerialCommPortProvider.portExists("Windows 11", sp));
            assertTrue(JSerialCommPortProvider.portExists("Windows Server 2022", sp));
        }
    }

    @Test
    public void portExistsOnWindowsReturnsFalseForNonExistingPort() {
        try (MockedStatic<com.fazecast.jSerialComm.SerialPort> mocked = mockStatic(
                com.fazecast.jSerialComm.SerialPort.class)) {
            com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(sp.getSystemPortName()).thenReturn("COM9999");
            com.fazecast.jSerialComm.SerialPort existing = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(existing.getSystemPortName()).thenReturn("COM5");
            mocked.when(com.fazecast.jSerialComm.SerialPort::getCommPorts)
                    .thenReturn(new com.fazecast.jSerialComm.SerialPort[] { existing });
            assertFalse(JSerialCommPortProvider.portExists("Windows 10", sp));
            assertFalse(JSerialCommPortProvider.portExists("Windows 11", sp));
        }
    }

    @Test
    public void portExistsDetectsWindowsNames() {
        assertTrue(JSerialCommPortProvider.isWindows("Windows"));
        assertTrue(JSerialCommPortProvider.isWindows("Windows 10"));
        assertTrue(JSerialCommPortProvider.isWindows("Windows 11"));
        assertFalse(JSerialCommPortProvider.isWindows("Linux"));
        assertFalse(JSerialCommPortProvider.isWindows("Mac OS X"));
        assertFalse(JSerialCommPortProvider.isWindows(""));
    }

    @Test
    public void portExistsOnNonWindowsAssumesExistence() {
        // Non-Windows platforms already fail during port creation, so no existence check is required
        try (MockedStatic<com.fazecast.jSerialComm.SerialPort> mocked = mockStatic(
                com.fazecast.jSerialComm.SerialPort.class)) {
            mocked.when(com.fazecast.jSerialComm.SerialPort::getCommPorts)
                    .thenReturn(new com.fazecast.jSerialComm.SerialPort[0]);
            com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
            when(sp.getSystemPortName()).thenReturn("/dev/ttyUSB0");
            assertTrue(JSerialCommPortProvider.portExists("Linux", sp));
            assertTrue(JSerialCommPortProvider.portExists("Mac OS X", sp));
            assertTrue(JSerialCommPortProvider.portExists("", sp));
        }
    }
}
