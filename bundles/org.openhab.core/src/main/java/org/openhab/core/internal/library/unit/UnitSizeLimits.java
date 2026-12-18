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
package org.openhab.core.internal.library.unit;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;

import tech.units.indriya.unit.AnnotatedUnit;
import tech.units.indriya.unit.ProductUnit;
import tech.units.indriya.unit.TransformedUnit;

/**
 * Limits the size of units parsed from strings.
 * <p>
 * The units library parses unit strings cheaply, but converting a unit applies the converter of each of its factors
 * once per exponent, with numbers that grow in every step: converting {@code K·Qrad^5000} takes many seconds, a larger
 * exponent overflows the stack. Raising a unit to a power while parsing also recurses once per exponent, and exponent
 * digits are accumulated in an {@code int} that may overflow. Unit strings are therefore checked before and the
 * resulting unit after parsing.
 * <p>
 * The limits are far above units in practical use: {@code W/(m²·K)} has an exponent sum of 4, and the longest unit
 * string formatted from a product, quotient or squared product of two units known to openHAB has 21 characters and an
 * exponent sum of 20. Within the limits, the conversion of a unit takes milliseconds at most.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public final class UnitSizeLimits {

    /**
     * The maximum sum of the absolute exponents of a parsed unit, see {@link #checkUnit(Unit)}, and the maximum value
     * of
     * a single exponent or root in a unit string.
     */
    private static final int MAX_EXPONENT = 32;

    /**
     * The maximum length of a unit string.
     * Many factors with small exponents (e.g. {@code *999999999/999999998} repeated) are expensive to convert as well.
     */
    private static final int MAX_UNIT_LENGTH = 100;

    private UnitSizeLimits() {
        // utility class
    }

    /**
     * Checks a unit string before it is parsed by {@link tech.units.indriya.format.SimpleUnitFormat}.
     * It rejects strings longer than {@link #MAX_UNIT_LENGTH} and exponents or roots above {@link #MAX_EXPONENT},
     * in all notations accepted by the parser ({@code ^n}, {@code **n}, superscripts {@code ¹²³} and {@code n:m}).
     *
     * @param unit the unit string
     * @throws IllegalArgumentException if a limit is exceeded
     */
    public static void checkUnitString(CharSequence unit) {
        int length = unit.length();
        if (length > MAX_UNIT_LENGTH) {
            throw new IllegalArgumentException("Unit is too long: " + length + " characters");
        }
        int i = 0;
        while (i < length) {
            char c = unit.charAt(i);
            if (c == '^') {
                i = checkExponent(unit, i + 1);
            } else if (c == '*' && i + 1 < length && unit.charAt(i + 1) == '*') {
                i = checkExponent(unit, i + 2);
            } else if (superscriptValue(c) >= 0) {
                i = checkExponent(unit, i);
            } else {
                i++;
            }
        }
    }

    /**
     * Checks a parsed unit: the sum of the absolute exponents of its factors must not exceed {@link #MAX_EXPONENT}.
     * A factor that is itself a power or product contributes its exponent multiplied by its own exponent sum, e.g.
     * {@code ((m^2)*10)^3} has the sum 6, {@code W/(m²·K)} has the sum 4.
     *
     * @param unit the unit
     * @return the given unit
     * @throws IllegalArgumentException if the exponent sum exceeds {@link #MAX_EXPONENT}
     */
    public static <U extends Unit<?>> U checkUnit(U unit) {
        if (exponentSum(unit) > MAX_EXPONENT) {
            throw new IllegalArgumentException("Unit exponents are too large: " + unit);
        }
        return unit;
    }

    /**
     * Mirrors how {@code SimpleUnitFormat} reads an exponent: digits and superscripts {@code ¹²³} are accumulated,
     * {@code -} may appear anywhere and {@code :} starts the root.
     *
     * @return the index after the exponent
     */
    private static int checkExponent(CharSequence unit, int start) {
        int i = checkExponentDigits(unit, start);
        if (i < unit.length() && unit.charAt(i) == ':') {
            i = checkExponentDigits(unit, i + 1);
        }
        return Math.max(i, start + 1);
    }

    private static int checkExponentDigits(CharSequence unit, int start) {
        int value = 0;
        int i = start;
        while (i < unit.length()) {
            char c = unit.charAt(i);
            int digit = c >= '0' && c <= '9' ? c - '0' : superscriptValue(c);
            if (digit >= 0) {
                value = value * 10 + digit;
                if (value > MAX_EXPONENT) {
                    throw new IllegalArgumentException("Unit exponent is too large: " + unit);
                }
            } else if (c != '-') {
                break;
            }
            i++;
        }
        return i;
    }

    private static int superscriptValue(char c) {
        return switch (c) {
            case '¹' -> 1;
            case '²' -> 2;
            case '³' -> 3;
            default -> -1;
        };
    }

    /**
     * Sums up the exponents of the structure the parser builds: products and units derived by a factor or offset.
     * Other units (base units, alternate units like {@code W}) are defined in code and count as single factors; their
     * definitions are not expanded, as they are not repeated by the converter of a power of them.
     */
    private static long exponentSum(Unit<?> unit) {
        if (unit instanceof ProductUnit<?> productUnit) {
            long sum = 0;
            for (int i = 0; i < productUnit.getUnitCount(); i++) {
                sum += Math.abs((long) productUnit.getUnitPow(i)) * Math.max(1, exponentSum(productUnit.getUnit(i)));
                if (sum > MAX_EXPONENT) {
                    // stop early, which also keeps the sum from overflowing
                    return MAX_EXPONENT + 1;
                }
            }
            return sum;
        } else if (unit instanceof TransformedUnit<?> transformedUnit) {
            return exponentSum(transformedUnit.getParentUnit());
        } else if (unit instanceof AnnotatedUnit<?> annotatedUnit) {
            return exponentSum(annotatedUnit.getActualUnit());
        }
        return 0;
    }
}
