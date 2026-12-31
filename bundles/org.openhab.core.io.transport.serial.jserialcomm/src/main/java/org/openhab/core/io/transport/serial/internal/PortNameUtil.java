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

import com.fazecast.jSerialComm.SerialPort;

/**
 * Utility to determine the openHAB port name of a jSerialComm port.
 *
 * @author Chaz Kettleson - Initial contribution
 */
@NonNullByDefault
public class PortNameUtil {

    /**
     * Gets the name of the port as it is referenced by the openHAB serial transport.
     *
     * <p>
     * On Windows the system port name (e.g. {@code COM5}) is used, on all other platforms the system port path (e.g.
     * {@code /dev/ttyUSB0}).
     *
     * @param sp the serial port
     * @return the name of the port
     */
    public static String getSystemPortName(final SerialPort sp) {
        // The platform must be determined from os.name and not from the name itself: jSerialComm can report a
        // COM-style system name even for Unix device paths (e.g. "/dev/custom/COM5" reports "COM5")
        final @Nullable String osName = System.getProperty("os.name");
        return getSystemPortName(sp, osName != null ? osName : "");
    }

    /**
     * Gets the name of the port for the given platform.
     *
     * @param sp the serial port
     * @param osName the value of the {@code os.name} system property
     * @return the name of the port
     */
    static String getSystemPortName(final SerialPort sp, final String osName) {
        // On Windows the system name (e.g. "COM5") is the port name. On other platforms the device path must be
        // used so that distinct device paths do not share a name.
        if (osName.startsWith("Windows")) {
            final @Nullable String systemPortName = sp.getSystemPortName();
            if (systemPortName != null) {
                return systemPortName;
            }
        }
        final @Nullable String systemPortPath = sp.getSystemPortPath();
        return systemPortPath != null ? systemPortPath : "";
    }
}
