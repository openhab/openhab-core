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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.io.transport.serial.SerialPortEvent;

import com.fazecast.jSerialComm.SerialPort;

/**
 * Tests for class {@link SerialPortEventImpl}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortEventImplTest {

    private final SerialPort port = mock(SerialPort.class);

    @Test
    public void mapSingleEvent() {
        assertEquals(
                List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_DATA_AVAILABLE, port).get(0).getEventType()),
                List.of(SerialPortEvent.DATA_AVAILABLE));
        assertEquals(
                List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_DATA_WRITTEN, port).get(0).getEventType()),
                List.of(SerialPortEvent.OUTPUT_BUFFER_EMPTY));
        assertEquals(List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_CTS, port).get(0).getEventType()),
                List.of(SerialPortEvent.CTS));
        assertEquals(List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_DSR, port).get(0).getEventType()),
                List.of(SerialPortEvent.DSR));
        assertEquals(
                List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_RING_INDICATOR, port).get(0).getEventType()),
                List.of(SerialPortEvent.RI));
        assertEquals(
                List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_CARRIER_DETECT, port).get(0).getEventType()),
                List.of(SerialPortEvent.CD));
        assertEquals(
                List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_FRAMING_ERROR, port).get(0).getEventType()),
                List.of(SerialPortEvent.FE));
        assertEquals(List.of(
                SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_FIRMWARE_OVERRUN_ERROR, port).get(0).getEventType()),
                List.of(SerialPortEvent.OE));
        assertEquals(List.of(
                SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_SOFTWARE_OVERRUN_ERROR, port).get(0).getEventType()),
                List.of(SerialPortEvent.OE));
        assertEquals(
                List.of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_PARITY_ERROR, port).get(0).getEventType()),
                List.of(SerialPortEvent.PE));
        assertEquals(List
                .of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_BREAK_INTERRUPT, port).get(0).getEventType()),
                List.of(SerialPortEvent.BI));
        assertEquals(List
                .of(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_PORT_DISCONNECTED, port).get(0).getEventType()),
                List.of(SerialPortEvent.PORT_DISCONNECTED));
    }

    @Test
    public void mapCombinedEvents() {
        // A listening event is a bitmask, so several events can be reported at once
        final int listeningEvent = SerialPort.LISTENING_EVENT_DATA_AVAILABLE | SerialPort.LISTENING_EVENT_PARITY_ERROR;
        final List<SerialPortEventImpl> events = SerialPortEventImpl.map(listeningEvent, port);
        assertEquals(List.of(SerialPortEvent.DATA_AVAILABLE, SerialPortEvent.PE),
                events.stream().map(SerialPortEventImpl::getEventType).toList());
    }

    @Test
    public void mapUnsupportedEvent() {
        assertTrue(SerialPortEventImpl.map(0, port).isEmpty());
        // Unsupported bits must not suppress the supported ones
        assertTrue(SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_DATA_RECEIVED, port).isEmpty());
    }

    @Test
    public void controlLineEventNewValue() {
        when(port.getCTS()).thenReturn(true);
        when(port.getDSR()).thenReturn(false);
        when(port.getRI()).thenReturn(true);
        when(port.getDCD()).thenReturn(false);
        assertEquals(true, SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_CTS, port).get(0).getNewValue());
        assertEquals(false, SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_DSR, port).get(0).getNewValue());
        assertEquals(true,
                SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_RING_INDICATOR, port).get(0).getNewValue());
        assertEquals(false,
                SerialPortEventImpl.map(SerialPort.LISTENING_EVENT_CARRIER_DETECT, port).get(0).getNewValue());
    }
}
