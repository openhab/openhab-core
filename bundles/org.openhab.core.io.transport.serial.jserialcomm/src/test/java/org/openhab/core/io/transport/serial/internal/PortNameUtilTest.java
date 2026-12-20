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
import static org.mockito.Mockito.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

import com.fazecast.jSerialComm.SerialPort;

/**
 * Tests for class {@link PortNameUtil}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class PortNameUtilTest {

    @Test
    public void nameSelectionDependsOnPlatformNotNamePrefix() {
        final SerialPort sp = mock(SerialPort.class);
        when(sp.getSystemPortName()).thenReturn("COM5");
        when(sp.getSystemPortPath()).thenReturn("/dev/custom/COM5");
        // On Windows the system name is the port name
        assertEquals("COM5", PortNameUtil.getSystemPortName(sp, "Windows 10"));
        // On other platforms a COM-style system name must not be preferred over the device path
        assertEquals("/dev/custom/COM5", PortNameUtil.getSystemPortName(sp, "Linux"));
        assertEquals("/dev/custom/COM5", PortNameUtil.getSystemPortName(sp, "Mac OS X"));
    }
}
