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

import java.util.ArrayList;
import java.util.List;
import java.util.TooManyListenersException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.openhab.core.io.transport.serial.SerialPort;
import org.openhab.core.io.transport.serial.UnsupportedCommOperationException;

/**
 * Tests for class {@link SerialPortImpl}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortImplTest {

    private SerialPortImpl createPort(final com.fazecast.jSerialComm.SerialPort sp) {
        SerialPortIdentifierImpl identifier = mock(SerialPortIdentifierImpl.class);
        return new SerialPortImpl(sp, identifier);
    }

    @Test
    public void stopBitsAreTranslatedOnSet() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.setComPortParameters(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(true);
        SerialPort serialPort = createPort(sp);

        serialPort.setSerialPortParams(9600, 8, SerialPort.STOPBITS_1, SerialPort.PARITY_NONE);
        verify(sp).setComPortParameters(9600, 8, com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT,
                com.fazecast.jSerialComm.SerialPort.NO_PARITY);

        serialPort.setSerialPortParams(9600, 8, SerialPort.STOPBITS_2, SerialPort.PARITY_ODD);
        verify(sp).setComPortParameters(9600, 8, com.fazecast.jSerialComm.SerialPort.TWO_STOP_BITS,
                com.fazecast.jSerialComm.SerialPort.ODD_PARITY);

        serialPort.setSerialPortParams(9600, 8, SerialPort.STOPBITS_1_5, SerialPort.PARITY_EVEN);
        verify(sp).setComPortParameters(9600, 8, com.fazecast.jSerialComm.SerialPort.ONE_POINT_FIVE_STOP_BITS,
                com.fazecast.jSerialComm.SerialPort.EVEN_PARITY);
    }

    @Test
    public void stopBitsAreTranslatedOnGet() {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.getNumStopBits()).thenReturn(com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT);
        assertEquals(SerialPort.STOPBITS_1, createPort(sp).getStopBits());
        when(sp.getNumStopBits()).thenReturn(com.fazecast.jSerialComm.SerialPort.TWO_STOP_BITS);
        assertEquals(SerialPort.STOPBITS_2, createPort(sp).getStopBits());
        when(sp.getNumStopBits()).thenReturn(com.fazecast.jSerialComm.SerialPort.ONE_POINT_FIVE_STOP_BITS);
        assertEquals(SerialPort.STOPBITS_1_5, createPort(sp).getStopBits());
    }

    @ParameterizedTest
    @CsvSource({ "0, 0", "1, 1", "2, 2", "3, 3", "4, 4" })
    public void parityIsTranslated(int openHabParity, int jSerialCommParity) throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.setComPortParameters(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(true);
        SerialPort serialPort = createPort(sp);
        serialPort.setSerialPortParams(9600, 8, SerialPort.STOPBITS_1, openHabParity);
        verify(sp).setComPortParameters(9600, 8, com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT, jSerialCommParity);
    }

    @Test
    public void unsupportedStopBitsAreRejected() {
        SerialPort serialPort = createPort(mock(com.fazecast.jSerialComm.SerialPort.class));
        assertThrows(UnsupportedCommOperationException.class,
                () -> serialPort.setSerialPortParams(9600, 8, 7, SerialPort.PARITY_NONE));
    }

    @Test
    public void flowControlIsTranslatedIndependently() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.setFlowControl(anyInt())).thenReturn(true);
        SerialPort serialPort = createPort(sp);

        serialPort.setFlowControlMode(SerialPort.FLOWCONTROL_XONXOFF_IN | SerialPort.FLOWCONTROL_XONXOFF_OUT);
        verify(sp).setFlowControl(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_IN_ENABLED
                | com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_OUT_ENABLED);

        serialPort.setFlowControlMode(SerialPort.FLOWCONTROL_RTSCTS_OUT);
        verify(sp).setFlowControl(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_RTS_ENABLED);

        serialPort.setFlowControlMode(SerialPort.FLOWCONTROL_RTSCTS_IN);
        verify(sp).setFlowControl(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_CTS_ENABLED);

        serialPort.setFlowControlMode(SerialPort.FLOWCONTROL_NONE);
        verify(sp).setFlowControl(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_DISABLED);
    }

    @Test
    public void flowControlIsReportedIndependently() {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        SerialPort serialPort = createPort(sp);

        when(sp.getFlowControlSettings()).thenReturn(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_IN_ENABLED
                | com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_OUT_ENABLED);
        assertEquals(SerialPort.FLOWCONTROL_XONXOFF_IN | SerialPort.FLOWCONTROL_XONXOFF_OUT,
                serialPort.getFlowControlMode());

        when(sp.getFlowControlSettings()).thenReturn(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_RTS_ENABLED);
        assertEquals(SerialPort.FLOWCONTROL_RTSCTS_OUT, serialPort.getFlowControlMode());

        when(sp.getFlowControlSettings()).thenReturn(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_CTS_ENABLED);
        assertEquals(SerialPort.FLOWCONTROL_RTSCTS_IN, serialPort.getFlowControlMode());

        when(sp.getFlowControlSettings()).thenReturn(com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_DISABLED);
        assertEquals(SerialPort.FLOWCONTROL_NONE, serialPort.getFlowControlMode());
    }

    @Test
    public void receiveTimeoutIsTranslated() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.setComPortTimeouts(anyInt(), anyInt(), anyInt())).thenReturn(true);
        SerialPort serialPort = createPort(sp);

        serialPort.enableReceiveTimeout(100);
        verify(sp).setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 100, 0);
        assertThrows(IllegalArgumentException.class, () -> serialPort.enableReceiveTimeout(-1));

        serialPort.disableReceiveTimeout();
        // A disabled receive timeout must result in a blocking read: a zero timeout in semi-blocking mode.
        // The configuration is applied once during construction and once by disableReceiveTimeout().
        verify(sp, times(2)).setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 0, -1);
    }

    @Test
    public void receiveThresholdIsNotSupported() {
        SerialPort serialPort = createPort(mock(com.fazecast.jSerialComm.SerialPort.class));
        assertThrows(UnsupportedCommOperationException.class, () -> serialPort.enableReceiveThreshold(1));
    }

    @Test
    public void closeReleasesPortAndRemovesListener() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.addDataListener(any())).thenReturn(true);
        SerialPortIdentifierImpl identifier = mock(SerialPortIdentifierImpl.class);
        SerialPort serialPort = new SerialPortImpl(sp, identifier);

        serialPort.addEventListener(listener -> {
        });
        serialPort.close();

        verify(sp).removeDataListener();
        verify(sp).closePort();
        verify(identifier).releaseOwnership(serialPort);
        // Closing again must be a no-op
        serialPort.close();
        verify(sp, times(1)).closePort();
        assertNull(serialPort.getInputStream());
    }

    @Test
    public void addEventListenerRejectsSecondListener() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.addDataListener(any())).thenReturn(true);
        SerialPort serialPort = createPort(sp);
        serialPort.addEventListener(listener -> {
        });
        assertThrows(TooManyListenersException.class, () -> serialPort.addEventListener(listener -> {
        }));
        // Removing the listener allows adding it again
        serialPort.removeEventListener();
        assertDoesNotThrow(() -> serialPort.addEventListener(listener -> {
        }));
    }

    @Test
    public void addEventListenerFailsWhenNativeRegistrationFails() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.addDataListener(any())).thenReturn(false);
        SerialPort serialPort = createPort(sp);
        assertThrows(TooManyListenersException.class, () -> serialPort.addEventListener(listener -> {
        }));
    }

    @Test
    public void inputStreamTranslatesTimeoutToCompletedRead() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        java.io.InputStream jSerialCommStream = mock(java.io.InputStream.class);
        when(jSerialCommStream.read()).thenThrow(new com.fazecast.jSerialComm.SerialPortTimeoutException("timeout"));
        when(jSerialCommStream.read(any(byte[].class), anyInt(), anyInt()))
                .thenThrow(new com.fazecast.jSerialComm.SerialPortTimeoutException("timeout"));
        when(sp.getInputStream()).thenReturn(jSerialCommStream);
        SerialPort serialPort = createPort(sp);

        assertEquals(-1, serialPort.getInputStream().read());
        assertEquals(0, serialPort.getInputStream().read(new byte[10], 0, 10));
    }

    @Test
    public void inputStreamTranslatesEofToStreamEnd() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        java.io.InputStream jSerialCommStream = mock(java.io.InputStream.class);
        when(jSerialCommStream.read()).thenThrow(new java.io.EOFException());
        when(jSerialCommStream.read(any(byte[].class), anyInt(), anyInt())).thenThrow(new java.io.EOFException());
        when(jSerialCommStream.available()).thenThrow(new java.io.EOFException());
        when(sp.getInputStream()).thenReturn(jSerialCommStream);
        SerialPort serialPort = createPort(sp);

        java.io.InputStream inputStream = serialPort.getInputStream();
        assertEquals(-1, inputStream.read());
        assertEquals(0, inputStream.read(new byte[10], 0, 10));
        assertEquals(0, inputStream.available());
        // Closing the input stream must not close the port
        inputStream.close();
        verify(sp, never()).closePort();
    }

    @Test
    public void listeningEventsFollowNotificationSettings() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(sp.addDataListener(any())).thenReturn(true);
        SerialPort serialPort = createPort(sp);
        serialPort.addEventListener(listener -> {
        });

        ArgumentCaptor<com.fazecast.jSerialComm.SerialPortDataListener> captor = ArgumentCaptor
                .forClass(com.fazecast.jSerialComm.SerialPortDataListener.class);
        verify(sp).addDataListener(captor.capture());
        com.fazecast.jSerialComm.SerialPortDataListener dataListener = captor.getValue();
        // Only the port disconnected event is of interest before any notification is enabled
        assertEquals(com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PORT_DISCONNECTED,
                dataListener.getListeningEvents());

        // jSerialComm applies the mask of the registered listener, so newly enabled events are picked up by
        // re-registering the listener
        serialPort.notifyOnDataAvailable(true);
        serialPort.notifyOnCTS(true);
        serialPort.notifyOnCarrierDetect(true);
        assertEquals(
                com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PORT_DISCONNECTED
                        | com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_AVAILABLE
                        | com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_CTS
                        | com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_CARRIER_DETECT,
                dataListener.getListeningEvents());
        verify(sp, atLeastOnce()).removeDataListener();
        verify(sp, atLeastOnce()).addDataListener(dataListener);
    }

    @Test
    public void serialEventsAreDispatched() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        final List<org.openhab.core.io.transport.serial.SerialPortEvent> receivedEvents = new ArrayList<>();
        when(sp.addDataListener(any())).thenAnswer(invocation -> {
            final com.fazecast.jSerialComm.SerialPortDataListener listener = invocation.getArgument(0);
            if (listener != null) {
                listener.serialEvent(new com.fazecast.jSerialComm.SerialPortEvent(sp,
                        com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_CTS));
            }
            return true;
        });
        when(sp.getCTS()).thenReturn(true);
        SerialPort serialPort = createPort(sp);
        serialPort.addEventListener(receivedEvents::add);

        // The CTS event carries the current line state as its new value
        assertEquals(List.of(org.openhab.core.io.transport.serial.SerialPortEvent.CTS), receivedEvents.stream()
                .map(org.openhab.core.io.transport.serial.SerialPortEvent::getEventType).toList());
        assertTrue(receivedEvents.get(0).getNewValue());
    }

    @Test
    public void combinedSerialEventsAreDispatched() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        final List<org.openhab.core.io.transport.serial.SerialPortEvent> receivedEvents = new ArrayList<>();
        when(sp.addDataListener(any())).thenAnswer(invocation -> {
            final com.fazecast.jSerialComm.SerialPortDataListener listener = invocation.getArgument(0);
            if (listener != null) {
                // A listening event is a bitmask, so a single jSerialComm event can carry several event types
                listener.serialEvent(new com.fazecast.jSerialComm.SerialPortEvent(sp,
                        com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_AVAILABLE
                                | com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PARITY_ERROR));
            }
            return true;
        });
        SerialPort serialPort = createPort(sp);
        serialPort.addEventListener(receivedEvents::add);

        assertEquals(
                List.of(org.openhab.core.io.transport.serial.SerialPortEvent.DATA_AVAILABLE,
                        org.openhab.core.io.transport.serial.SerialPortEvent.PE),
                receivedEvents.stream().map(org.openhab.core.io.transport.serial.SerialPortEvent::getEventType)
                        .toList());
    }

    @Test
    public void unmappedSerialEventsAreIgnored() throws Exception {
        com.fazecast.jSerialComm.SerialPort sp = mock(com.fazecast.jSerialComm.SerialPort.class);
        final List<org.openhab.core.io.transport.serial.SerialPortEvent> receivedEvents = new ArrayList<>();
        when(sp.addDataListener(any())).thenAnswer(invocation -> {
            final com.fazecast.jSerialComm.SerialPortDataListener listener = invocation.getArgument(0);
            if (listener != null) {
                listener.serialEvent(new com.fazecast.jSerialComm.SerialPortEvent(sp,
                        com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_RECEIVED));
            }
            return true;
        });
        SerialPort serialPort = createPort(sp);
        serialPort.addEventListener(receivedEvents::add);

        assertTrue(receivedEvents.isEmpty());
    }
}
