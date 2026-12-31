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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.io.transport.serial.PortInUseException;
import org.openhab.core.io.transport.serial.SerialPort;

/**
 * Tests for class {@link SerialPortIdentifierImpl}.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class SerialPortIdentifierImplTest {

    private final com.fazecast.jSerialComm.SerialPort port = mock(com.fazecast.jSerialComm.SerialPort.class);

    // Unique port name so that the static ownership registry does not interfere between tests
    private final String portName = "/dev/ttyUSB-" + System.identityHashCode(port);

    private @Nullable SerialPort openedPort;

    @BeforeEach
    public void setUp() {
        when(port.getSystemPortPath()).thenReturn(portName);
    }

    @AfterEach
    public void tearDown() throws Exception {
        // Release any port that is still open so that the next test starts with a clean state
        if (openedPort != null) {
            openedPort.close();
            openedPort = null;
        }
    }

    private SerialPort open(final String owner, final int timeout) throws PortInUseException {
        final SerialPort serialPort = new SerialPortIdentifierImpl(port).open(owner, timeout);
        openedPort = serialPort;
        return serialPort;
    }

    @Test
    public void openSetsOwnership() throws Exception {
        when(port.openPort()).thenReturn(true);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        assertFalse(identifier.isCurrentlyOwned());
        assertNull(identifier.getCurrentOwner());
        SerialPort serialPort = open("owner", 1000);
        assertEquals("owner", identifier.getCurrentOwner());
        assertTrue(identifier.isCurrentlyOwned());
        serialPort.close();
        assertNull(identifier.getCurrentOwner());
        assertFalse(identifier.isCurrentlyOwned());
    }

    @Test
    public void secondOpenIsRejected() throws Exception {
        when(port.openPort()).thenReturn(true);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        SerialPort serialPort = open("owner", 1000);
        try {
            assertThrows(PortInUseException.class, () -> identifier.open("other", 0));
        } finally {
            serialPort.close();
        }
        // The port can be opened again after it was closed
        assertDoesNotThrow(() -> open("other", 0).close());
    }

    @Test
    public void ownershipIsSharedBetweenIdentifiersOfTheSamePort() throws Exception {
        // Each port lookup creates a new jSerialComm port object, so the identifiers must be based on
        // distinct objects to reflect real usage
        final com.fazecast.jSerialComm.SerialPort otherNativePort = mock(com.fazecast.jSerialComm.SerialPort.class);
        when(port.openPort()).thenReturn(true);
        when(otherNativePort.getSystemPortPath()).thenReturn(portName);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        SerialPortIdentifierImpl otherIdentifier = new SerialPortIdentifierImpl(otherNativePort);
        SerialPort serialPort = identifier.open("owner", 1000);
        openedPort = serialPort;
        try {
            assertTrue(otherIdentifier.isCurrentlyOwned());
            assertEquals("owner", otherIdentifier.getCurrentOwner());
            // The second open fails without even trying to open the native port
            assertThrows(PortInUseException.class, () -> otherIdentifier.open("other", 0));
            verify(otherNativePort, never()).openPort();
        } finally {
            serialPort.close();
        }
        assertFalse(otherIdentifier.isCurrentlyOwned());
        assertNull(otherIdentifier.getCurrentOwner());
    }

    @Test
    public void openingWaitsForTimeout() throws Exception {
        when(port.openPort()).thenReturn(false);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        final long start = System.currentTimeMillis();
        assertThrows(PortInUseException.class, () -> identifier.open("owner", 100));
        // The native open was retried until the deadline instead of failing after the first attempt
        verify(port, atLeast(2)).openPort();
        assertTrue(System.currentTimeMillis() - start >= 100,
                () -> "open() gave up after " + (System.currentTimeMillis() - start) + " ms");
    }

    @Test
    public void openingWithTimeoutSucceedsWhenPortIsReleasedInTime() throws Exception {
        // The native open always succeeds; the ownership registry rejects the second acquisition until the first
        // port is closed
        when(port.openPort()).thenReturn(true);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        SerialPort serialPort = open("owner", 1000);
        // Run the second acquisition in a worker and release the port only after the worker has entered the retry
        // wait, so the test synchronizes on an observable condition instead of a fixed delay
        final AtomicReference<SerialPort> result = new AtomicReference<>();
        final AtomicReference<Exception> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                result.set(identifier.open("other", 5_000));
            } catch (Exception e) {
                failure.set(e);
            }
        });
        thread.start();
        waitFor(() -> thread.getState() == Thread.State.TIMED_WAITING, 5_000);
        try {
            serialPort.close();
            waitFor(() -> !thread.isAlive(), 5_000);
            assertNull(failure.get(),
                    () -> "second open failed: " + (failure.get() != null ? failure.get().toString() : ""));
            openedPort = result.get();
            assertNotNull(openedPort, "second open did not complete in time");
        } finally {
            thread.join(5_000);
            // Clean up whichever port is still open
            if (openedPort != null) {
                openedPort.close();
            }
        }
    }

    @Test
    public void openingWithSmallTimeoutDoesNotExceedWaitingPeriod() throws Exception {
        when(port.openPort()).thenReturn(false);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        // Record the time of each native attempt so the retry sleep can be measured directly
        final List<Long> openAttemptTimes = new ArrayList<>();
        when(port.openPort()).thenAnswer(invocation -> {
            openAttemptTimes.add(System.nanoTime());
            return false;
        });
        assertThrows(PortInUseException.class, () -> identifier.open("owner", 20));
        assertTrue(openAttemptTimes.size() >= 2, "open() did not retry before failing");
        // The time between two attempts is the retry sleep. It must be clipped to the remaining timeout;
        // an unclipped retry sleeps the full retry delay, which Thread.sleep guarantees not to wake early
        final long retrySleepNanos = openAttemptTimes.get(1) - openAttemptTimes.get(0);
        assertTrue(retrySleepNanos < TimeUnit.MILLISECONDS.toNanos(100),
                () -> "retry sleep took " + TimeUnit.NANOSECONDS.toMillis(retrySleepNanos) + " ms");
    }

    @Test
    public void openingInterruptedRestoresInterruptFlag() throws Exception {
        when(port.openPort()).thenReturn(false);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        // The worker records the interrupt status after open() threw so the restoration is asserted, not assumed
        final AtomicBoolean interrupted = new AtomicBoolean();
        Thread thread = new Thread(() -> {
            try {
                identifier.open("owner", 10_000);
                throw new AssertionError("open() did not throw");
            } catch (PortInUseException e) {
                // expected
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        thread.start();
        // Wait until the thread is blocked in the retry loop
        waitFor(() -> thread.getState() == Thread.State.TIMED_WAITING, 5_000);
        thread.interrupt();
        thread.join(5_000);
        assertFalse(thread.isAlive());
        assertTrue(interrupted.get(), "interrupt flag was not restored in the interrupted thread");
    }

    @Test
    public void repeatedCloseIsNoOp() throws Exception {
        when(port.openPort()).thenReturn(true);
        SerialPortIdentifierImpl identifier = new SerialPortIdentifierImpl(port);
        SerialPort serialPort = open("owner", 1000);
        serialPort.close();
        serialPort.close();
        assertFalse(identifier.isCurrentlyOwned());
        assertNull(identifier.getCurrentOwner());
        // The port was closed only once
        verify(port, times(1)).closePort();
    }

    private static void waitFor(final java.util.function.BooleanSupplier condition, final long timeoutMs)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Condition not met within " + timeoutMs + " ms");
            }
            Thread.sleep(10);
        }
    }
}
