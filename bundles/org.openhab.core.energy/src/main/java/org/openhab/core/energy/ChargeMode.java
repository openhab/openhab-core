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
package org.openhab.core.energy;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * How eagerly the engine runs a consumer, chosen by the user and switchable at runtime through an Item. The electrical
 * limits of the site apply in every mode: a mode widens or narrows what the planner asks for, never what the fuse
 * allows.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ChargeMode {

    /** The planner decides: surplus, declared demand and deadline, as for a consumer that declares no mode. */
    AUTO,

    /** Never run the consumer; a running one is stopped. */
    OFF,

    /** Run on spare solar only: below the minimum the consumer stops, whatever the profile says. */
    SURPLUS,

    /** Always run at the minimum and add spare solar on top: the consumer never pauses. */
    MINSURPLUS,

    /** Run at the maximum the electrical limits allow, whatever the surplus. */
    FAST;

    /**
     * Returns the word a declaration or a mode Item uses for this mode.
     *
     * @return the lower-case name
     */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Reads a mode from the word a declaration or a mode Item uses, in any case.
     *
     * @param text the word
     * @return the mode, or empty when the word names none
     */
    public static Optional<ChargeMode> parse(String text) {
        String trimmed = text.trim();
        return Arrays.stream(values()).filter(mode -> mode.key().equalsIgnoreCase(trimmed)).findFirst();
    }
}
