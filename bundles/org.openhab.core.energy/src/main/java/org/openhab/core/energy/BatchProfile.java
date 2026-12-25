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

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A consumer running a fixed program that must not be interrupted once started - a dishwasher or a washing machine.
 *
 * @param ratedPower the power the program draws at full load
 * @param runtime the wall-clock length of the program
 * @param loadCurve the normalized draw over the program, or {@code null} for a flat program
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record BatchProfile(QuantityType<Power> ratedPower, Duration runtime,
        @Nullable LoadCurve loadCurve) implements PowerProfile {

    /**
     * Validates the profile.
     *
     * @throws IllegalArgumentException if the rated power is not a positive power, the runtime is not positive, or the
     *             rated power scaled by the load curve's peak is too large for a finite number of watts
     */
    public BatchProfile {
        ModelChecks.requireCompatible(ratedPower, Units.WATT, "ratedPower");
        ModelChecks.requirePositive(ratedPower, "ratedPower");
        LoadCurve curve = loadCurve;
        // The mean never exceeds the peak, so this also keeps meanPower() finite.
        double peakWatts = ModelChecks.toDouble(ratedPower, Units.WATT, "ratedPower")
                * (curve == null ? 1.0 : curve.peakFraction());
        if (!Double.isFinite(peakWatts)) {
            throw new IllegalArgumentException(
                    "ratedPower " + ratedPower + " scaled by the load curve's peak is not a finite power");
        }
        if (runtime.isNegative() || runtime.isZero()) {
            throw new IllegalArgumentException("runtime must be positive but was " + runtime);
        }
    }

    /**
     * Creates a flat program.
     *
     * @param watts the power the program draws, in watts
     * @param runtime the wall-clock length of the program
     */
    public static BatchProfile flat(double watts, Duration runtime) {
        return new BatchProfile(new QuantityType<>(watts, Units.WATT), runtime, null);
    }

    /**
     * Returns the mean fraction of rated power over the program: the load curve's mean, or {@code 1.0} for a flat
     * program.
     */
    public double meanFraction() {
        LoadCurve curve = loadCurve;
        return curve == null ? 1.0 : curve.meanFraction();
    }

    /**
     * Returns the highest fraction of rated power the program reaches: the load curve's peak, or {@code 1.0} for a flat
     * program.
     */
    public double peakFraction() {
        LoadCurve curve = loadCurve;
        return curve == null ? 1.0 : curve.peakFraction();
    }

    /**
     * Returns the power figure the electrical-limit floor books while admitting this program: rated power scaled by the
     * curve's peak, which is the worst moment the site has to carry.
     */
    public QuantityType<Power> admissionPower() {
        return new QuantityType<>(ModelChecks.toDouble(ratedPower, Units.WATT, "ratedPower") * peakFraction(),
                Units.WATT);
    }

    /** Returns the power figure this program draws on average over its run: rated power scaled by the curve's mean. */
    public QuantityType<Power> meanPower() {
        return new QuantityType<>(ModelChecks.toDouble(ratedPower, Units.WATT, "ratedPower") * meanFraction(),
                Units.WATT);
    }

    @Override
    public Kind kind() {
        return Kind.BATCH;
    }
}
