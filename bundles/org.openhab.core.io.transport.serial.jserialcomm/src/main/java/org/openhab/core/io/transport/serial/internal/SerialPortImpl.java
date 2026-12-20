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

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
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
    private final SerialPortIdentifierImpl identifier;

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

    private @Nullable volatile SerialPortEventListener eventListener;

    private volatile boolean closed;

    // Guards the listener lifecycle. The listener methods of this port join the native jSerialComm event thread
    // (while removing the listener or closing the port), so an event callback must not call them again: like
    // jSerialComm itself requires, a callback should buffer events and process them on a separate thread.
    // Calling them from within serialEvent would deadlock: the join cannot finish while the callback holds the
    // event thread, and the callback needs this lock to return.
    private final Object listenerLock = new Object();

    // Serializes the read-modify-write on the DTR and RTS lines: jSerialComm has no individual line setter, so
    // an unguarded setter would sample the companion line and could undo a concurrent update of it
    private final Object lineLock = new Object();

    /**
     * Constructor.
     *
     * @param sp the underlying serial port implementation
     * @param identifier the identifier this port was opened through
     */
    public SerialPortImpl(final com.fazecast.jSerialComm.SerialPort sp, final SerialPortIdentifierImpl identifier) {
        this.sp = sp;
        this.identifier = identifier;
        initializeReceiveTimeout();
    }

    @Override
    public void close() {
        synchronized (listenerLock) {
            if (closed) {
                return;
            }
            closed = true;
            eventListener = null;
            // Removing the listener during closure keeps the native registration from restarting on a later reopen
            // of the port and from delivering stale events to this closed port.
            sp.removeDataListener();
            sp.closePort();
        }
        identifier.releaseOwnership(this);
    }

    @Override
    public void setSerialPortParams(final int baudrate, final int dataBits, final int stopBits, final int parity)
            throws UnsupportedCommOperationException {
        if (stopBits != STOPBITS_1 && stopBits != STOPBITS_2 && stopBits != STOPBITS_1_5) {
            throw new UnsupportedCommOperationException();
        }
        if (parity < PARITY_NONE || parity > PARITY_SPACE) {
            throw new UnsupportedCommOperationException();
        }
        if (!sp.setComPortParameters(baudrate, dataBits, toJSerialCommStopBits(stopBits),
                toJSerialCommParity(parity))) {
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
        return switch (sp.getNumStopBits()) {
            case com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT -> STOPBITS_1;
            case com.fazecast.jSerialComm.SerialPort.TWO_STOP_BITS -> STOPBITS_2;
            case com.fazecast.jSerialComm.SerialPort.ONE_POINT_FIVE_STOP_BITS -> STOPBITS_1_5;
            default -> STOPBITS_1;
        };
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
        if (closed) {
            return null;
        }
        final InputStream jSerialCommInputStream = sp.getInputStream();
        // jSerialComm reports a read timeout as an exception. Translate the timeout into a completed read as
        // expected from the openHAB API.
        return new FilteredInputStream(jSerialCommInputStream) {
            @Override
            public int read() throws IOException {
                try {
                    return super.read();
                } catch (com.fazecast.jSerialComm.SerialPortTimeoutException e) {
                    return -1;
                }
            }

            @Override
            public int read(byte @Nullable [] b, int off, int len) throws IOException {
                try {
                    return super.read(b, off, len);
                } catch (com.fazecast.jSerialComm.SerialPortTimeoutException e) {
                    return 0;
                }
            }
        };
    }

    @Override
    public @Nullable OutputStream getOutputStream() throws IOException {
        if (closed) {
            return null;
        }
        return sp.getOutputStream();
    }

    @Override
    public String getName() {
        return PortNameUtil.getSystemPortName(sp);
    }

    @Override
    public void addEventListener(final SerialPortEventListener listener) throws TooManyListenersException {
        synchronized (listenerLock) {
            if (eventListener != null || closed) {
                throw new TooManyListenersException();
            }
            eventListener = listener;
            if (!sp.addDataListener(dataListener)) {
                eventListener = null;
                throw new TooManyListenersException();
            }
        }
    }

    @Override
    public void removeEventListener() {
        synchronized (listenerLock) {
            if (eventListener == null) {
                return;
            }
            sp.removeDataListener();
            eventListener = null;
        }
    }

    /**
     * Re-registers the data listener so that its listening events match the current notification settings.
     *
     * <p>
     * jSerialComm only evaluates the listening events when the data listener is registered, so a notification change
     * requires the listener to be re-registered.
     *
     * <p>
     * The re-registration is done while holding the listener lock and not the monitor of this instance: jSerialComm
     * joins the native event thread while removing the listener, and a running event callback may re-enter this port.
     */
    private void refreshDataListener() {
        synchronized (listenerLock) {
            if (eventListener == null || closed) {
                return;
            }
            sp.removeDataListener();
            if (!sp.addDataListener(dataListener)) {
                logger.debug("Could not re-add SerialPortDataListener to SerialPort {}", getName());
                eventListener = null;
            }
        }
    }

    @Override
    public synchronized void notifyOnDataAvailable(final boolean enable) {
        this.notifyOnDataAvailable = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnBreakInterrupt(final boolean enable) {
        this.notifyOnBreakInterrupt = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnFramingError(final boolean enable) {
        this.notifyOnFramingError = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnOverrunError(final boolean enable) {
        this.notifyOnOverrunError = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnParityError(final boolean enable) {
        this.notifyOnParityError = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnOutputEmpty(final boolean enable) {
        this.notifyOnOutputEmpty = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnCTS(final boolean enable) {
        this.notifyOnCTS = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnDSR(final boolean enable) {
        this.notifyOnDSR = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnRingIndicator(final boolean enable) {
        this.notifyOnRingIndicator = enable;
        refreshDataListener();
    }

    @Override
    public synchronized void notifyOnCarrierDetect(final boolean enable) {
        this.notifyOnCarrierDetect = enable;
        refreshDataListener();
    }

    @Override
    public void enableReceiveTimeout(final int timeout) throws UnsupportedCommOperationException {
        if (timeout < 0) {
            throw new IllegalArgumentException(String.format("timeout must be non negative (is: %d)", timeout));
        }
        if (closed) {
            return;
        }
        if (!sp.setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_READ_SEMI_BLOCKING, timeout, 0)) {
            throw new UnsupportedCommOperationException();
        }
    }

    @Override
    public void disableReceiveTimeout() {
        if (closed) {
            return;
        }
        initializeReceiveTimeout();
    }

    @Override
    public void setFlowControlMode(final int flowcontrolRtsctsOut) throws UnsupportedCommOperationException {
        final int flowControl = toJSerialCommFlowControl(flowcontrolRtsctsOut);
        if (flowControl < 0) {
            throw new UnsupportedCommOperationException();
        }
        if (!sp.setFlowControl(flowControl)) {
            throw new UnsupportedCommOperationException();
        }
    }

    @Override
    public int getFlowControlMode() {
        final int flowControlSettings = sp.getFlowControlSettings();
        int flowControl = 0;
        // Flow control on input means the port drives RTS to flow control the remote transmitter (jSerialComm RTS
        // flag); flow control on output means the port honors CTS (jSerialComm CTS flag)
        if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_RTS_ENABLED) > 0) {
            flowControl |= FLOWCONTROL_RTSCTS_IN;
        }
        if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_CTS_ENABLED) > 0) {
            flowControl |= FLOWCONTROL_RTSCTS_OUT;
        }
        if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_IN_ENABLED) > 0) {
            flowControl |= FLOWCONTROL_XONXOFF_IN;
        }
        if ((flowControlSettings & com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_OUT_ENABLED) > 0) {
            flowControl |= FLOWCONTROL_XONXOFF_OUT;
        }
        return flowControl;
    }

    @Override
    public void enableReceiveThreshold(int threshold) throws UnsupportedCommOperationException {
        // jSerialComm does not support a receive threshold
        throw new UnsupportedCommOperationException();
    }

    @Override
    public void setRTS(final boolean rts) {
        synchronized (lineLock) {
            sp.setDTRandRTS(sp.getDTR(), rts);
        }
    }

    @Override
    public boolean isRTS() {
        return sp.getRTS();
    }

    @Override
    public void setDTR(final boolean state) {
        synchronized (lineLock) {
            sp.setDTRandRTS(state, sp.getRTS());
        }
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
    public void sendBreak(final int duration) {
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
     * Sets the initial timeout configuration.
     *
     * <p>
     * A disabled receive timeout corresponds to a blocking read in jSerialComm terms: a zero timeout in semi-blocking
     * mode waits indefinitely for data, while non-blocking mode reads without waiting for incoming data. The negative
     * write timeout disables the write timeout as jSerialComm does not allow a zero write timeout.
     */
    private void initializeReceiveTimeout() {
        sp.setComPortTimeouts(com.fazecast.jSerialComm.SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 0, -1);
    }

    /**
     * Translates an openHAB stop bit value to the jSerialComm constant.
     */
    private static int toJSerialCommStopBits(final int stopBits) {
        return switch (stopBits) {
            case STOPBITS_1 -> com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT;
            case STOPBITS_2 -> com.fazecast.jSerialComm.SerialPort.TWO_STOP_BITS;
            case STOPBITS_1_5 -> com.fazecast.jSerialComm.SerialPort.ONE_POINT_FIVE_STOP_BITS;
            default -> com.fazecast.jSerialComm.SerialPort.ONE_STOP_BIT;
        };
    }

    /**
     * Translates an openHAB parity value to the jSerialComm constant.
     */
    private static int toJSerialCommParity(final int parity) {
        return switch (parity) {
            case PARITY_NONE -> com.fazecast.jSerialComm.SerialPort.NO_PARITY;
            case PARITY_ODD -> com.fazecast.jSerialComm.SerialPort.ODD_PARITY;
            case PARITY_EVEN -> com.fazecast.jSerialComm.SerialPort.EVEN_PARITY;
            case PARITY_MARK -> com.fazecast.jSerialComm.SerialPort.MARK_PARITY;
            case PARITY_SPACE -> com.fazecast.jSerialComm.SerialPort.SPACE_PARITY;
            default -> com.fazecast.jSerialComm.SerialPort.NO_PARITY;
        };
    }

    /**
     * Translates an openHAB flow control mode to the jSerialComm constants.
     *
     * <p>
     * Flow control on input means the port drives RTS to flow control the remote transmitter (jSerialComm RTS flag);
     * flow control on output means the port honors CTS (jSerialComm CTS flag).
     *
     * @return the jSerialComm flow control value or -1 if the mode is unsupported
     */
    private static int toJSerialCommFlowControl(final int flowcontrolRtsctsOut) {
        final int unsupported = flowcontrolRtsctsOut
                & ~(FLOWCONTROL_RTSCTS_IN | FLOWCONTROL_RTSCTS_OUT | FLOWCONTROL_XONXOFF_IN | FLOWCONTROL_XONXOFF_OUT);
        if (unsupported > 0) {
            return -1;
        }
        int flowControl = com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_DISABLED;
        if ((flowcontrolRtsctsOut & FLOWCONTROL_RTSCTS_IN) > 0) {
            flowControl |= com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_RTS_ENABLED;
        }
        if ((flowcontrolRtsctsOut & FLOWCONTROL_RTSCTS_OUT) > 0) {
            flowControl |= com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_CTS_ENABLED;
        }
        if ((flowcontrolRtsctsOut & FLOWCONTROL_XONXOFF_IN) > 0) {
            flowControl |= com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_IN_ENABLED;
        }
        if ((flowcontrolRtsctsOut & FLOWCONTROL_XONXOFF_OUT) > 0) {
            flowControl |= com.fazecast.jSerialComm.SerialPort.FLOW_CONTROL_XONXOFF_OUT_ENABLED;
        }
        return flowControl;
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
            final SerialPortEventListener listener = eventListener;
            if (listener == null) {
                return;
            }
            // The event type is a bitmask, so a single jSerialComm event can carry several openHAB events.
            final List<SerialPortEventImpl> events = SerialPortEventImpl.map(event.getEventType(), sp);
            for (final SerialPortEventImpl mappedEvent : events) {
                listener.serialEvent(mappedEvent);
            }
        }
    }

    /**
     * Input stream that reports a closed or disconnected port as the end of the stream.
     *
     * <p>
     * jSerialComm's input stream reports a closed or disconnected port by throwing an {@link EOFException}, which is
     * an {@link IOException} and would thus be treated as an error by callers.
     */
    private static class FilteredInputStream extends InputStream {

        private final InputStream delegate;

        FilteredInputStream(final InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            try {
                return delegate.read();
            } catch (EOFException e) {
                return -1;
            }
        }

        @Override
        public int read(byte @Nullable [] b, int off, int len) throws IOException {
            try {
                return delegate.read(b, off, len);
            } catch (EOFException e) {
                return 0;
            }
        }

        @Override
        public int available() throws IOException {
            try {
                return delegate.available();
            } catch (EOFException e) {
                return 0;
            }
        }

        @Override
        public void close() throws IOException {
            // Closing the jSerialComm stream only disables timeout exceptions and must not close the port
        }
    }
}
