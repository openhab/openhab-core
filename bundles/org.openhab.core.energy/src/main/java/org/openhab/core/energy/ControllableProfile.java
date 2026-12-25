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

import javax.measure.quantity.ElectricCurrent;
import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A consumer that takes a continuous setpoint between a minimum and a maximum - an EV charger being the archetype.
 * <p>
 * The owner declares with {@link BelowMinimum} what is wanted while the surplus offered to the device is below its
 * minimum: that the device is stopped, or that it is held at its minimum and the
 * difference drawn from the grid.
 *
 * @param min the lowest setpoint the device accepts while running, in watts or amperes
 * @param max the highest setpoint the device accepts, in the same dimension as {@code min}
 * @param belowMinimum what the owner wants while the surplus offered to the device stays below {@code min}
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ControllableProfile(QuantityType<?> min, QuantityType<?> max,
        BelowMinimum belowMinimum) implements PowerProfile {

    /**
     * What the owner of a setpoint consumer wants while the surplus offered to it stays below its minimum.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public enum BelowMinimum {

        /**
         * Solar only: the device is not to run on less than a surplus that covers its minimum.
         */
        STOP,

        /**
         * Minimum plus solar: the minimum is a floor, and below it the device is to keep running on grid power.
         */
        HOLD;

        /**
         * Returns the word a declaration uses for this choice.
         *
         * @return the lower-case name
         */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        /**
         * Reads the choice from the word a declaration uses, in any case.
         *
         * @param text the declared word
         * @return the choice, or empty when the word names none
         */
        public static Optional<BelowMinimum> parse(String text) {
            String trimmed = text.trim();
            return Arrays.stream(values()).filter(value -> value.key().equalsIgnoreCase(trimmed)).findFirst();
        }
    }

    /**
     * Validates the profile.
     *
     * @throws IllegalArgumentException if the bounds are not both powers or both currents, if {@code min} is negative,
     *             or if {@code min} exceeds {@code max}
     */
    public ControllableProfile {
        boolean power = min.getUnit().isCompatible(Units.WATT) && max.getUnit().isCompatible(Units.WATT);
        boolean current = min.getUnit().isCompatible(Units.AMPERE) && max.getUnit().isCompatible(Units.AMPERE);
        if (!power && !current) {
            throw new IllegalArgumentException(
                    "min and max must both be powers or both be currents but were " + min + " and " + max);
        }
        ModelChecks.requireNotNegative(min, "min");
        ModelChecks.requireOrdered(min, max, "min", "max");
    }

    /**
     * Creates a profile that stops the device below its minimum.
     *
     * @param min the lowest setpoint the device accepts while running, in watts or amperes
     * @param max the highest setpoint the device accepts, in the same dimension as {@code min}
     */
    public ControllableProfile(QuantityType<?> min, QuantityType<?> max) {
        this(min, max, BelowMinimum.STOP);
    }

    /**
     * Returns a copy of this profile with another choice below the minimum.
     *
     * @param choice what the owner wants while the surplus stays below the minimum
     * @return the copy
     */
    public ControllableProfile withBelowMinimum(BelowMinimum choice) {
        return new ControllableProfile(min, max, choice);
    }

    /**
     * Tests whether the owner wants the device stopped, rather than held at its minimum, while the surplus is short.
     *
     * @return {@code true} for {@link BelowMinimum#STOP}
     */
    public boolean stopsBelowMinimum() {
        return belowMinimum == BelowMinimum.STOP;
    }

    /**
     * Creates a power-bounded profile that stops the device below its minimum.
     *
     * @param minWatts the lowest setpoint while running, in watts
     * @param maxWatts the highest setpoint, in watts
     */
    public static ControllableProfile watts(double minWatts, double maxWatts) {
        return new ControllableProfile(new QuantityType<Power>(minWatts, Units.WATT),
                new QuantityType<Power>(maxWatts, Units.WATT));
    }

    /**
     * Creates a current-bounded profile that stops the device below its minimum.
     *
     * @param minAmperes the lowest setpoint while running, in amperes
     * @param maxAmperes the highest setpoint, in amperes
     */
    public static ControllableProfile amperes(double minAmperes, double maxAmperes) {
        return new ControllableProfile(new QuantityType<ElectricCurrent>(minAmperes, Units.AMPERE),
                new QuantityType<ElectricCurrent>(maxAmperes, Units.AMPERE));
    }

    /** Tests whether the bounds are expressed as powers. */
    public boolean isPowerBased() {
        return min.getUnit().isCompatible(Units.WATT);
    }

    /** Tests whether the bounds are expressed as electric currents. */
    public boolean isCurrentBased() {
        return min.getUnit().isCompatible(Units.AMPERE);
    }

    @Override
    public Kind kind() {
        return Kind.CONTROLLABLE;
    }
}
