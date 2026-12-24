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
package org.openhab.core.energy.util;

import java.time.Duration;
import java.util.Set;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.QuantityType;

/**
 * Argument checks shared by the participant model records.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class ModelChecks {

    /** The lowest phase index a declaration may name. */
    public static final int MIN_PHASE = 1;

    /** The highest phase index a declaration may name. */
    public static final int MAX_PHASE = 3;

    private ModelChecks() {
    }

    /** Requires a string to be non-blank and returns it trimmed. */
    public static String requireText(String value, String name) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return trimmed;
    }

    /** Requires every phase index of a declaration to be one of the integer indices 1, 2 and 3. */
    public static Set<Integer> requirePhases(Set<Integer> phases) {
        for (Integer phase : phases) {
            if (phase < MIN_PHASE || phase > MAX_PHASE) {
                throw new IllegalArgumentException(
                        "phases are the integer indices " + MIN_PHASE + ".." + MAX_PHASE + " but was " + phase);
            }
        }
        return phases;
    }

    /** Requires a phase index to be one of the integer indices 1, 2 and 3. */
    public static int requirePhase(int phase) {
        requirePhases(Set.of(phase));
        return phase;
    }

    /** Requires a quantity to be expressed in a unit compatible with the given reference unit. */
    public static void requireCompatible(QuantityType<?> value, Unit<?> referenceUnit, String name) {
        if (!value.getUnit().isCompatible(referenceUnit)) {
            throw new IllegalArgumentException(
                    name + " must be expressed in a unit compatible with " + referenceUnit + " but was " + value);
        }
    }

    /** A sign is only meaningful on a linear scale, which a unit such as dBm is not. */
    private static double inSystemUnit(QuantityType<?> value) {
        QuantityType<?> converted = value.toUnit(value.getUnit().getSystemUnit());
        return converted != null ? converted.doubleValue() : value.doubleValue();
    }

    /** Requires a quantity to be zero or greater. */
    public static void requireNotNegative(QuantityType<?> value, String name) {
        if (inSystemUnit(value) < 0) {
            throw new IllegalArgumentException(name + " must not be negative but was " + value);
        }
    }

    /** Requires a quantity to be greater than zero. */
    public static void requirePositive(QuantityType<?> value, String name) {
        if (inSystemUnit(value) <= 0) {
            throw new IllegalArgumentException(name + " must be positive but was " + value);
        }
    }

    /** Requires an optional duration to be zero or greater. */
    public static void requireNotNegative(@Nullable Duration value, String name) {
        if (value != null && value.isNegative()) {
            throw new IllegalArgumentException(name + " must not be negative but was " + value);
        }
    }

    /** Requires an optional duration to be greater than zero, and returns it unchanged. */
    public static @Nullable Duration requirePositiveOrNull(@Nullable Duration value, String name) {
        if (value != null && (value.isNegative() || value.isZero())) {
            throw new IllegalArgumentException(name + " must be positive but was " + value);
        }
        return value;
    }

    /** Requires an optional quantity to be zero or greater, and returns it unchanged. */
    public static @Nullable QuantityType<?> requireNonNegativeOrNull(@Nullable QuantityType<?> value, String name) {
        if (value != null) {
            requireNotNegative(value, name);
        }
        return value;
    }

    /** Requires two optional durations to be ordered, when both are present. */
    public static void requireOrdered(@Nullable Duration lower, @Nullable Duration upper, String lowerName,
            String upperName) {
        if (lower != null && upper != null && lower.compareTo(upper) > 0) {
            throw new IllegalArgumentException(
                    lowerName + " (" + lower + ") must not exceed " + upperName + " (" + upper + ")");
        }
    }

    /** Requires two quantities of the same dimension to be ordered. */
    public static void requireOrdered(QuantityType<?> lower, QuantityType<?> upper, String lowerName,
            String upperName) {
        if (toDouble(lower, upper.getUnit(), lowerName) > upper.doubleValue()) {
            throw new IllegalArgumentException(
                    lowerName + " (" + lower + ") must not exceed " + upperName + " (" + upper + ")");
        }
    }

    /** Converts a quantity to the given unit and returns its numeric value. */
    public static double toDouble(QuantityType<?> value, Unit<?> targetUnit, String name) {
        QuantityType<?> converted = value.toUnit(targetUnit);
        if (converted == null) {
            throw new IllegalArgumentException(name + " (" + value + ") cannot be converted to " + targetUnit);
        }
        return converted.doubleValue();
    }
}
