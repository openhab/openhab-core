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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.io.transport.serial.SerialPortEvent;

import com.fazecast.jSerialComm.SerialPort;

/**
 * Specific serial port event implementation.
 *
 * <p>
 * jSerialComm only reports line state change events without the value that caused the event, so for CTS, DSR, ring
 * indicator and carrier detect events the current line state at dispatch time is used as the new value. For all other
 * event types {@link #getNewValue()} returns {@code false}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortEventImpl implements SerialPortEvent {

    private final int type;
    private final boolean newValue;

    SerialPortEventImpl(final int type, final boolean newValue) {
        this.type = type;
        this.newValue = newValue;
    }

    /**
     * Maps a jSerialComm listening event to the corresponding openHAB event types.
     *
     * <p>
     * The listening event is a bitmask, so a single jSerialComm event can carry several event types at the same time.
     * The mapping returns one openHAB event type per supported event type, while unsupported event types are ignored
     * without suppressing the supported ones.
     *
     * @param listeningEvent the listening event bitmask of jSerialComm
     * @param port the serial port the listening event was received for
     * @return the corresponding openHAB events or an empty list if the listening event has no openHAB counterpart
     */
    public static List<SerialPortEventImpl> map(final int listeningEvent,
            final com.fazecast.jSerialComm.SerialPort port) {
        final List<SerialPortEventImpl> events = new ArrayList<>(2);
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_DATA_AVAILABLE, DATA_AVAILABLE, false);
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_DATA_WRITTEN, OUTPUT_BUFFER_EMPTY, false);
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_CTS, CTS, port.getCTS());
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_DSR, DSR, port.getDSR());
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_RING_INDICATOR, RI, port.getRI());
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_CARRIER_DETECT, CD, port.getDCD());
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_FRAMING_ERROR, FE, false);
        addEventIfSet(events, listeningEvent,
                SerialPort.LISTENING_EVENT_FIRMWARE_OVERRUN_ERROR | SerialPort.LISTENING_EVENT_SOFTWARE_OVERRUN_ERROR,
                OE, false);
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_PARITY_ERROR, PE, false);
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_BREAK_INTERRUPT, BI, false);
        addEventIfSet(events, listeningEvent, SerialPort.LISTENING_EVENT_PORT_DISCONNECTED, PORT_DISCONNECTED, false);
        return events;
    }

    private static void addEventIfSet(final List<SerialPortEventImpl> events, final int listeningEvent,
            final int eventMask, final int eventType, final boolean newValue) {
        if ((listeningEvent & eventMask) != 0) {
            events.add(new SerialPortEventImpl(eventType, newValue));
        }
    }

    @Override
    public int getEventType() {
        return type;
    }

    @Override
    public boolean getNewValue() {
        return newValue;
    }
}
