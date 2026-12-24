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
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A normalized load curve: the characteristic draw of a program as a fraction of rated power over relative time.
 * <p>
 * The samples are evenly spaced across {@link BatchProfile#runtime()}; a flat program is the single sample
 * {@code 1.0}.
 *
 * @param samples the fractions of rated power, program start first
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record LoadCurve(List<Double> samples) {

    /**
     * Validates the curve and takes a defensive immutable copy of the sample list.
     *
     * @throws IllegalArgumentException if the curve is empty, a sample is negative or not finite, or every sample is
     *             zero
     */
    public LoadCurve {
        if (samples.isEmpty()) {
            throw new IllegalArgumentException("samples must not be empty");
        }
        double total = 0;
        for (Double sample : samples) {
            double value = sample;
            if (!Double.isFinite(value) || value < 0) {
                throw new IllegalArgumentException("samples must be finite and not negative but held " + sample);
            }
            total += value;
        }
        if (total == 0) {
            throw new IllegalArgumentException("samples must not be all zero");
        }
        samples = List.copyOf(samples);
    }

    /**
     * Creates a curve from the given fractions of rated power, program start first.
     *
     * @param samples the fractions of rated power
     */
    public static LoadCurve of(double... samples) {
        List<Double> boxed = new ArrayList<>(samples.length);
        for (double sample : samples) {
            boxed.add(sample);
        }
        return new LoadCurve(boxed);
    }

    /** Returns the number of samples. */
    public int size() {
        return samples.size();
    }

    /** Returns the mean fraction of rated power over the whole program. */
    public double meanFraction() {
        double sum = samples.stream().mapToDouble(Double::doubleValue).sum();
        return Double.isInfinite(sum) ? samples.stream().mapToDouble(sample -> sample / samples.size()).sum()
                : sum / samples.size();
    }

    /** Returns the highest fraction of rated power the program reaches. */
    public double peakFraction() {
        return samples.stream().mapToDouble(Double::doubleValue).max().orElse(0);
    }

    /**
     * Returns the wall-clock duration each sample covers, given the total program runtime.
     *
     * @param runtime the total program runtime
     */
    public Duration sampleInterval(Duration runtime) {
        return runtime.dividedBy(samples.size());
    }
}
