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
package org.openhab.core.energy.spi;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Tells which named program the program Item of a declaration selects, and when that changes. The declarations
 * themselves cannot read an Item, so this is what reads it for them.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ProgramSelector {

    /**
     * Returns the program an Item names now, and follows the Item from here on.
     *
     * @param itemName the program Item of a declaration
     * @return the name the Item carries, or {@code null} when it has no value or does not exist
     */
    @Nullable
    String selectedProgram(String itemName);

    /**
     * Adds a listener that hears of every change of an Item that {@link #selectedProgram(String)} was asked about.
     *
     * @param listener the listener to add
     */
    void addProgramListener(ProgramListener listener);

    /**
     * Removes a listener.
     *
     * @param listener the listener to remove
     */
    void removeProgramListener(ProgramListener listener);

    /**
     * Hears which program an Item names after a change.
     *
     * @author Stamate Viorel - Initial contribution
     */
    @FunctionalInterface
    interface ProgramListener {

        /**
         * Reports the program an Item names now.
         *
         * @param itemName the program Item
         * @param program the name the Item carries, or {@code null} when it has no value
         */
        void programSelected(String itemName, @Nullable String program);
    }
}
