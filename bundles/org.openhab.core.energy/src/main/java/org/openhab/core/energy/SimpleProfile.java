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

import java.time.Duration;
import java.util.Optional;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * An ON/OFF consumer - a DHW boiler, an immersion-heater stage, a fridge, a dumb resistive load.
 *
 * @param onThreshold the surplus above which the device may be switched on, or {@code null} if not declared
 * @param ratedPower the power the device draws while it is on, or {@code null} if not declared
 * @param minOn the shortest time the device stays on once switched on, or {@code null} if not declared
 * @param maxOn the longest time the device may stay on, or {@code null} if not declared
 * @param minOff the shortest time the device stays off once switched off, or {@code null} if not declared
 * @param maxOff the longest time the device may stay off, or {@code null} if not declared
 * @param levelGate the site level from which the device may run, never {@code null}
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record SimpleProfile(@Nullable QuantityType<Power> onThreshold, @Nullable QuantityType<Power> ratedPower,
        @Nullable Duration minOn, @Nullable Duration maxOn, @Nullable Duration minOff, @Nullable Duration maxOff,
        LevelGate levelGate) implements PowerProfile {

    /**
     * Validates the profile.
     *
     * @throws IllegalArgumentException if a power is not a power, a duration is negative, or a minimum exceeds its
     *             matching maximum
     */
    public SimpleProfile {
        QuantityType<Power> threshold = onThreshold;
        if (threshold != null) {
            ModelChecks.requireCompatible(threshold, Units.WATT, "onThreshold");
            ModelChecks.requireNotNegative(threshold, "onThreshold");
        }
        QuantityType<Power> rated = ratedPower;
        if (rated != null) {
            ModelChecks.requireCompatible(rated, Units.WATT, "ratedPower");
            ModelChecks.requireNotNegative(rated, "ratedPower");
        }
        ModelChecks.requireNotNegative(minOn, "minOn");
        ModelChecks.requireNotNegative(maxOn, "maxOn");
        ModelChecks.requireNotNegative(minOff, "minOff");
        ModelChecks.requireNotNegative(maxOff, "maxOff");
        ModelChecks.requireOrdered(minOn, maxOn, "minOn", "maxOn");
        ModelChecks.requireOrdered(minOff, maxOff, "minOff", "maxOff");
    }

    /** Creates an unprotected profile that may run at any site level. */
    public static SimpleProfile plain() {
        return new SimpleProfile(null, null, null, null, null, null, LevelGate.always());
    }

    /**
     * Creates an unprotected profile with the given level gate.
     *
     * @param levelGate the site level from which the device may run
     */
    public static SimpleProfile withGate(LevelGate levelGate) {
        return new SimpleProfile(null, null, null, null, null, null, levelGate);
    }

    /**
     * Creates an unprotected profile with a surplus on-threshold, in watts.
     *
     * @param thresholdWatts the surplus above which the device may be switched on
     */
    public static SimpleProfile switchingAt(double thresholdWatts) {
        return new SimpleProfile(new QuantityType<>(thresholdWatts, Units.WATT), null, null, null, null, null,
                LevelGate.always());
    }

    /**
     * Returns the power figure of this profile: its declared rated power, or the on-threshold when no rated power is
     * declared.
     */
    public Optional<QuantityType<Power>> powerFigure() {
        QuantityType<Power> rated = ratedPower;
        return rated != null ? Optional.of(rated) : Optional.ofNullable(onThreshold);
    }

    /** Tests whether the power figure is inferred from the on-threshold rather than declared. */
    public boolean ratingIsInferred() {
        return ratedPower == null && onThreshold != null;
    }

    @Override
    public Kind kind() {
        return Kind.SIMPLE;
    }
}
