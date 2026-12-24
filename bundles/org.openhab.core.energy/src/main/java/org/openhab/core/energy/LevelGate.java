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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The "run at level &ge; N" coupling between a Simple consumer and the shared site {@link EnergyLevel} signal.
 *
 * @param minimumLevel the lowest site level at which the engine may run the consumer
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record LevelGate(EnergyLevel minimumLevel) {

    private static final LevelGate ALWAYS = new LevelGate(EnergyLevel.BLOCKED);

    /** Returns the gate that permits engine-initiated operation at any site level. */
    public static LevelGate always() {
        return ALWAYS;
    }

    /**
     * Returns the gate that permits engine-initiated operation from the given level upwards.
     *
     * @param minimumLevel the lowest site level at which the consumer may run
     */
    public static LevelGate atLeast(EnergyLevel minimumLevel) {
        return new LevelGate(minimumLevel);
    }

    /** Tests whether this gate permits engine-initiated operation at the given site level. */
    public boolean permits(EnergyLevel currentLevel) {
        return currentLevel.atLeast(minimumLevel);
    }
}
