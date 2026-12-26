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
 * How the user wants a consumer to be run, declared once or switchable at runtime through an Item.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ChargeMode {

    /** No preference: the same as declaring no mode, so the profile, demand and deadline stand on their own. */
    AUTO,

    /** The consumer is not to run. */
    OFF,

    /** Run on spare solar only: below the minimum the consumer is not to run, whatever the profile says. */
    SURPLUS,

    /** Run at the minimum at least and add spare solar on top: the consumer is not to pause. */
    MINSURPLUS,

    /** Run at the maximum, whatever the surplus. */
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
