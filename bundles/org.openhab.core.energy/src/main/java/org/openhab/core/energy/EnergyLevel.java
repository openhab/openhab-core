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

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The ordered four-level site energy availability scale, from most restrictive ({@link #BLOCKED}) to most permissive
 * ({@link #OVERCAPACITY}).
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum EnergyLevel {

    /** The most restrictive level: the most expensive slots of the price schedule. */
    BLOCKED(0),

    /** The neutral level: neither expensive nor cheap, and no live surplus. */
    NORMAL(1),

    /** The "low price" level: cheap slots of the price schedule, or a moderate live surplus. */
    ENCOURAGED(2),

    /** The most permissive level: the cheapest slots of the price schedule, or a large live surplus. */
    OVERCAPACITY(3);

    private final int code;

    EnergyLevel(int code) {
        this.code = code;
    }

    /** Returns the numeric encoding of this level, 0 (blocked) through 3 (overcapacity). */
    public int code() {
        return code;
    }

    /** Tests whether this level is at least as permissive as the given one. */
    public boolean atLeast(EnergyLevel other) {
        return code >= other.code;
    }

    /**
     * Resolves a numeric level code back to its constant.
     *
     * @param code the numeric level code, 0 through 3
     * @return the matching level, or {@link Optional#empty()} if the code is out of range
     */
    public static Optional<EnergyLevel> fromCode(int code) {
        for (EnergyLevel level : values()) {
            if (level.code == code) {
                return Optional.of(level);
            }
        }
        return Optional.empty();
    }
}
