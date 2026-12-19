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
import org.openhab.core.io.transport.serial.SerialPortEvent;

import com.fazecast.jSerialComm.SerialPort;

/**
 * Specific serial port event implementation.
 *
 * <p>
 * jSerialComm does not expose a new value for state change events, so {@link #getNewValue()} always returns
 * {@code false}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortEventImpl implements SerialPortEvent {

    private final int type;

    /**
     * Constructor.
     *
     * @param type the mapped openHAB event type
     */
    public SerialPortEventImpl(final int type) {
        this.type = type;
    }

    /**
     * Maps a jSerialComm listening event to the corresponding openHAB event type.
     *
     * @param listeningEvent the listening event of jSerialComm
     * @return the corresponding openHAB event type or null if the listening event has no openHAB counterpart
     */
    public static @Nullable Integer map(final int listeningEvent) {
        return switch (listeningEvent) {
            case SerialPort.LISTENING_EVENT_DATA_AVAILABLE -> DATA_AVAILABLE;
            case SerialPort.LISTENING_EVENT_DATA_WRITTEN -> OUTPUT_BUFFER_EMPTY;
            case SerialPort.LISTENING_EVENT_CTS -> CTS;
            case SerialPort.LISTENING_EVENT_DSR -> DSR;
            case SerialPort.LISTENING_EVENT_RING_INDICATOR -> RI;
            case SerialPort.LISTENING_EVENT_CARRIER_DETECT -> CD;
            case SerialPort.LISTENING_EVENT_FRAMING_ERROR -> FE;
            case SerialPort.LISTENING_EVENT_FIRMWARE_OVERRUN_ERROR, SerialPort.LISTENING_EVENT_SOFTWARE_OVERRUN_ERROR ->
                OE;
            case SerialPort.LISTENING_EVENT_PARITY_ERROR -> PE;
            case SerialPort.LISTENING_EVENT_BREAK_INTERRUPT -> BI;
            case SerialPort.LISTENING_EVENT_PORT_DISCONNECTED -> PORT_DISCONNECTED;
            default -> null;
        };
    }

    @Override
    public int getEventType() {
        return type;
    }

    @Override
    public boolean getNewValue() {
        return false;
    }
}
