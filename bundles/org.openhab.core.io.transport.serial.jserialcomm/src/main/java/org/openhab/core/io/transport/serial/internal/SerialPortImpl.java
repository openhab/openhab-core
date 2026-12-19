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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.TooManyListenersException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.io.transport.serial.SerialPort;
import org.openhab.core.io.transport.serial.SerialPortEventListener;
import org.openhab.core.io.transport.serial.UnsupportedCommOperationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortEvent;

/**
 * Specific serial port implementation.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortImpl implements SerialPort {

    private final Logger logger = LoggerFactory.getLogger(SerialPortImpl.class);

    private final com.fazecast.jSerialComm.SerialPort sp;

    private final ListenerDataListener dataListener = new ListenerDataListener();

    private boolean notifyOnDataAvailable;
    private boolean notifyOnBreakInterrupt;
    private boolean notifyOnFramingError;
    private boolean notifyOnOverrunError;
    private boolean notifyOnParityError;
    private boolean notifyOnOutputEmpty;
    private boolean notifyOnCTS;
    private boolean notifyOnDSR;
    private boolean notifyOnRingIndicator;
    private boolean notifyOnCarrierDetect;

    private @Nullable SerialPortEventListener eventListener;

    /**
     * Constructor.
     *
     * @param sp the underlying serial port implementation
     */
    public SerialPortImpl(final com.fazecast.jSerialComm.SerialPort sp) {
        this.sp = sp;
    }

    @Override
    public void close() {
        sp.closePort();
    }

    @Override
    public void setSerialPortParams(int baudrate, int dataBits, int stopBits, int parity)
            throws UnsupportedCommOperationException {
        if (!sp.setComPortParameters(baudrate, dataBits, stopBits, parity)) {
            throw new UnsupportedCommOperationException();
        }
    }

    @Override
    public int getBaudRate() {
        return sp.getBaudRate();
    }

    @Override
    public int getDataBits() {
        return sp.getNumDataBits();
    }

    @Override
    public int getStopBits() {
        return sp.getNumStopBits();
    }

    @Override
    public int getParity() {
        return switch (sp.getParity()) {
            case com.fazecast.jSerialComm.SerialPort.NO_PARITY -> PARITY_NONE;
            case com.fazecast.jSerialComm.SerialPort.ODD_PARITY -> PARITY_ODD;
            case com.fazecast.jSerialComm.SerialPort.EVEN_PARITY -> PARITY_EVEN;
            case com.fazecast.jSerialComm.SerialPort.MARK_PARITY -> PARITY_MARK;
            case com.fazecast.jSerialComm.SerialPort.SPACE_PARITY -> PARITY_SPACE;
            default -> PARITY_NONE;
        };
    }

    @Override
    public @Nullable InputStream getInputStream() throws IOException {
        return sp.getInputStream();
    }

    @Override
    public @Nullable OutputStream getOutputStream() throws IOException {
        return sp.getOutputStream();
    }

    @Override
    public String getName() {
        return PortNameUtil.getSystemPortName(sp);
    }

    @Override
    public synchronized void addEventListener(SerialPortEventListener listener) throws TooManyListenersException {
        if (eventListener != null) {
            throw new TooManyListenersException();
        }
        eventListener = listener;
        if (!sp.addDataListener(dataListener)) {
            eventListener = null;
            throw new TooManyListenersException();
        }
    }

    @Override
    public synchronized void removeEventListener() {
        eventListener = null;
        sp.removeDataListener();
    }

    @Override
    public synchronized void notifyOnDataAvailable(boolean enable) {
        this.notifyOnDataAvailable = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnBreakInterrupt(boolean enable) {
        this.notifyOnBreakInterrupt = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnFramingError(boolean enable) {
        this.notifyOnFramingError = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnOverrunError(boolean enable) {
        this.notifyOnOverrunError = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnParityError(boolean enable) {
        this.notifyOnParityError = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnOutputEmpty(boolean enable) {
        this.notifyOnOutputEmpty = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnCTS(boolean enable) {
        this.notifyOnCTS = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnDSR(boolean enable) {
        this.notifyOnDSR = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnRingIndicator(boolean enable) {
        this.notifyOnRingIndicator = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnCarrierDetect(boolean enable) {
        this.notifyOnCarrierDetect = enable;
        refreshDataListener();
    }

    @Override
    public void enableReceiveTimeout(int timeout) throws UnsupportedCommOperationException {
        if (timeout < 0) {
            throw new IllegalArgumentException(String.format("timeout must be non negative (is: %d)", timeout));
        }
        if (!sp.setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_READ_SEMI_BLOCKING, timeout, 0)) {
            throw new UnsupportedCommOperationException();
        }
    }

    @Override
    public void disableReceiveTimeout() {
        sp.setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_NONBLOCKING, 0, 0);
    }

    @Override
    public void setFlowControlMode(int flowcontrolRtsctsOut) throws UnsupportedCommOperationException {
        int flowControl;
        if ((flowcontrolRtsctsOut & (FLOWCONTROL_RTSCTS_IN | FLOWCONTROL_RTSCTS_OUT)) > 0) {
            flowControl = com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_RTS_ENABLED
                    | com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_CTS_ENABLED;
        } else if ((flowcontrolRtsctsOut & FLOWCONTROL_XONXOFF_IN) > 0) {
            flowControl = com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_IN_ENABLED;
        } else if ((flowcontrolRtsctsOut & FLOWCONTROL_XONXOFF_OUT) > 0) {
            flowControl = com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_OUT_ENABLED;
        } else {
            flowControl = com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_DISABLED;
        }
        if (!sp.setFlowControl(flowControl)) {
            throw new UnsupportedCommOperationException();
        }
    }

    @Override
    public int getFlowControlMode() {
        int flowControlSettings = sp.getFlowControlSettings();
        int flowControl = 0;
        if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_RTS_ENABLED) > 0
                && (flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_CTS_ENABLED) > 0) {
            flowControl = FLOWCONTROL_RTSCTS_IN | FLOWCONTROL_RTSCTS_OUT;
        } else if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_IN_ENABLED) > 0) {
            flowControl = FLOWCONTROL_XONXOFF_IN;
        } else if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_OUT_ENABLED) > 0) {
            flowControl = FLOWCONTROL_XONXOFF_OUT;
        }
        return flowControl;
    }

    @Override
    public void enableReceiveThreshold(int threshold) throws UnsupportedCommOperationException {
        // jSerialComm does not support a receive threshold
        throw new UnsupportedCommOperationException();
    }

    @Override
    public void setRTS(boolean rts) {
        sp.setDTRandRTS(sp.getDTR(), rts);
    }

    @Override
    public boolean isRTS() {
        return sp.getRTS();
    }

    @Override
    public void setDTR(boolean state) {
        sp.setDTRandRTS(state, sp.getRTS());
    }

    @Override
    public boolean isDTR() {
        return sp.getDTR();
    }

    @Override
    public boolean isCTS() {
        return sp.getCTS();
    }

    @Override
    public boolean isDSR() {
        return sp.getDSR();
    }

    @Override
    public boolean isCD() {
        return sp.getDCD();
    }

    @Override
    public boolean isRI() {
        return sp.getRI();
    }

    @Override
    public void sendBreak(int duration) {
        if (duration < 0) {
            throw new IllegalArgumentException(String.format("duration must be non negative (is: %d)", duration));
        }
        if (!sp.setBreak()) {
            logger.debug("Could not set break on port {}", getName());
            return;
        }
        try {
            if (duration > 0) {
                Thread.sleep(duration);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            sp.clearBreak();
        }
    }

    /**
     * Re-registers the data listener if one is registered so that its listening events match the current
     * notification settings.
     */
    private void refreshDataListener() {
        if (eventListener != null) {
            sp.removeDataListener();
            if (!sp.addDataListener(dataListener)) {
                logger.debug("Could not re-add SerialPortDataListener to SerialPort {}", getName());
                eventListener = null;
            }
        }
    }

    /**
     * Computes the jSerialComm listening events for the current notification settings.
     *
     * <p>
     * The port disconnected event is always enabled so that the listener is notified when the port is removed, even
     * if no other event is of interest.
     */
    private int getListeningEventMask() {
        int listeningEvents = com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PORT_DISCONNECTED;
        if (notifyOnDataAvailable) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_AVAILABLE;
        }
        if (notifyOnBreakInterrupt) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_BREAK_INTERRUPT;
        }
        if (notifyOnFramingError) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_FRAMING_ERROR;
        }
        if (notifyOnOverrunError) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_FIRMWARE_OVERRUN_ERROR
                    | com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_SOFTWARE_OVERRUN_ERROR;
        }
        if (notifyOnParityError) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_PARITY_ERROR;
        }
        if (notifyOnOutputEmpty) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DATA_WRITTEN;
        }
        if (notifyOnCTS) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_CTS;
        }
        if (notifyOnDSR) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_DSR;
        }
        if (notifyOnRingIndicator) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_RING_INDICATOR;
        }
        if (notifyOnCarrierDetect) {
            listeningEvents |= com.fazecast.jSerialComm.SerialPort.LISTENING_EVENT_CARRIER_DETECT;
        }
        return listeningEvents;
    }

    private class ListenerDataListener implements SerialPortDataListener {
        @Override
        public int getListeningEvents() {
            return getListeningEventMask();
        }

        @Override
        public void serialEvent(final @Nullable SerialPortEvent event) {
            if (event == null) {
                return;
            }
            SerialPortEventListener listener = eventListener;
            if (listener == null) {
                return;
            }
            Integer mappedType = SerialPortEventImpl.map(event.getEventType());
            if (mappedType == null) {
                logger.debug("Ignoring unmapped serial event of type {} on port {}", event.getEventType(), getName());
                return;
            }
            listener.serialEvent(new SerialPortEventImpl(mappedType));
        }
    }
}
