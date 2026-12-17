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
package org.openhab.core.library.types;

import java.io.Serial;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.DecimalFormat;
import java.text.NumberFormat;
import java.text.ParsePosition;
import java.util.IllegalFormatConversionException;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.types.Command;
import org.openhab.core.types.PrimitiveType;
import org.openhab.core.types.State;

/**
 * The decimal type uses a BigDecimal internally and thus can be used for
 * integers, longs and floating point numbers alike.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Florian Hotze - Bound the length of numbers
 */
@NonNullByDefault
public class DecimalType extends Number implements PrimitiveType, State, Command, Comparable<DecimalType> {

    @Serial
    private static final long serialVersionUID = 4226845847123464690L;
    protected static final BigDecimal BIG_DECIMAL_HUNDRED = BigDecimal.valueOf(100);

    /**
     * Maximum length of a number written without exponent, as {@link #toFullString()} does, and of a string to parse.
     * It is far above the exact expansion of any double (at most 1,076 characters) and of any IEEE 754 decimal128 value
     * (at most 6,179 characters), but keeps a few characters in scientific notation such as {@code 1E20000000} from
     * expanding to millions of digits, which then take minutes to hours to parse again.
     */
    static final int MAX_LENGTH = 10_000;

    public static final DecimalType ZERO = new DecimalType(0);

    protected BigDecimal value;

    public DecimalType() {
        this(BigDecimal.ZERO);
    }

    /**
     * Creates a new {@link DecimalType} with the given value.
     *
     * @param value a number
     * @throws NumberFormatException when the number is neither a {@link DecimalType} nor a {@link QuantityType} and
     *             written without exponent would be longer than 10,000 characters
     */
    public DecimalType(Number value) {
        if (value instanceof QuantityType type) {
            this.value = type.toBigDecimal();
        } else if (value instanceof DecimalType type) {
            this.value = type.toBigDecimal();
        } else if (value instanceof BigDecimal decimal) {
            this.value = validateLength(decimal);
        } else if (value instanceof BigInteger integer) {
            this.value = validateLength(new BigDecimal(integer));
        } else {
            this.value = validateLength(new BigDecimal(value.toString()));
        }
    }

    /**
     * Creates a new {@link DecimalType} with the given value.
     * The English locale is used to determine (decimal/grouping) separator characters.
     *
     * @param value the value representing a number
     * @throws NumberFormatException when the number could not be parsed to a {@link BigDecimal}, or when the value or
     *             the number written without exponent would be longer than 10,000 characters
     */
    public DecimalType(String value) {
        this(value, Locale.ENGLISH);
    }

    /**
     * Creates a new {@link DecimalType} with the given value.
     *
     * @param value the value representing a number
     * @param locale the locale used to determine (decimal/grouping) separator characters
     * @throws NumberFormatException when the number could not be parsed to a {@link BigDecimal}, or when the value or
     *             the number written without exponent would be longer than 10,000 characters
     */
    public DecimalType(String value, Locale locale) {
        validateLength(value);
        DecimalFormat df = (DecimalFormat) NumberFormat.getInstance(locale);
        df.setParseBigDecimal(true);
        ParsePosition position = new ParsePosition(0);
        BigDecimal parsedValue = (BigDecimal) df.parseObject(value.toUpperCase(locale), position);
        if (parsedValue == null || position.getErrorIndex() != -1 || position.getIndex() < value.length()) {
            throw new NumberFormatException("Invalid BigDecimal value: " + value);
        }
        this.value = validateLength(parsedValue);
    }

    /**
     * Creates a {@link DecimalType} from a value derived inside this package, e.g. by a conversion or a group function.
     * Unlike the public constructors, it does not apply {@link #MAX_LENGTH}, which only bounds external input.
     *
     * @param value the derived value
     * @return a new {@link DecimalType}
     */
    static DecimalType derived(BigDecimal value) {
        DecimalType decimal = new DecimalType();
        decimal.value = value;
        return decimal;
    }

    /**
     * Ensures that a string is short enough to be parsed as a number, as parsing takes time quadratic in its length.
     *
     * @param value the string to parse
     * @throws NumberFormatException when the string is longer than {@link #MAX_LENGTH}
     */
    static void validateLength(String value) {
        if (value.length() > MAX_LENGTH) {
            throw new NumberFormatException("Value is longer than " + MAX_LENGTH + " characters");
        }
    }

    /**
     * Ensures that a number written without exponent, as {@link #toFullString()} does, is at most {@link #MAX_LENGTH}
     * characters long.
     *
     * A zero with a negative scale, such as {@code 0E+20000}, is written as {@code 0} and therefore accepted. If the
     * scale is beyond what a non-zero number of at most {@link #MAX_LENGTH} characters can have, the zero is returned
     * with scale 0, because some operations, e.g. a division with a fixed scale, fail for a zero with a huge negative
     * scale. Any other zero keeps its scale, as it determines the scale of results calculated from it, e.g. in
     * {@link org.openhab.core.util.ColorUtil}.
     *
     * @param value the number
     * @return the given number, or zero with scale 0 for a zero with a huge negative scale
     * @throws NumberFormatException when the number written without exponent would be longer than {@link #MAX_LENGTH}
     */
    static BigDecimal validateLength(BigDecimal value) {
        if (value.signum() == 0 && value.scale() <= -MAX_LENGTH) {
            return BigDecimal.ZERO;
        }
        // the length of toPlainString(), computed without expanding the number
        long scale = value.scale();
        long length = Math.max(value.precision() - scale, 1) + Math.max(scale, 0) + (scale > 0 ? 1 : 0)
                + (value.signum() < 0 ? 1 : 0);
        if (length > MAX_LENGTH) {
            throw new NumberFormatException(
                    "Value is longer than " + MAX_LENGTH + " characters when written without exponent");
        }
        return value;
    }

    @Override
    public String toString() {
        return toFullString();
    }

    @Override
    public String toFullString() {
        return value.toPlainString();
    }

    /**
     * Static access to {@link DecimalType#DecimalType(String)}.
     *
     * @param value the non null value representing a number
     * @return a new {@link DecimalType}
     * @throws NumberFormatException when the number could not be parsed to a {@link BigDecimal}, or when the value or
     *             the number written without exponent would be longer than 10,000 characters
     */
    public static DecimalType valueOf(String value) {
        return new DecimalType(value);
    }

    @Override
    public String format(String pattern) {
        // The value could be an integer value. Try to convert to BigInteger in
        // order to have access to more conversion formats.
        try {
            return String.format(pattern, value.toBigIntegerExact());
        } catch (ArithmeticException ae) {
            // Could not convert to integer value without loss of
            // information. Fall through to default behavior.
        } catch (IllegalFormatConversionException ifce) {
            // The conversion is not valid for the type BigInteger. This
            // happens, if the format is like "%.1f" but the value is an
            // integer. Fall through to default behavior.
        }

        return String.format(pattern, value);
    }

    public BigDecimal toBigDecimal() {
        return value;
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + value.hashCode();
        return result;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (!(obj instanceof DecimalType)) {
            return false;
        }
        DecimalType other = (DecimalType) obj;
        return value.compareTo(other.value) == 0;
    }

    @Override
    public int compareTo(DecimalType o) {
        return value.compareTo(o.toBigDecimal());
    }

    @Override
    public double doubleValue() {
        return value.doubleValue();
    }

    @Override
    public float floatValue() {
        return value.floatValue();
    }

    @Override
    public int intValue() {
        return value.intValue();
    }

    @Override
    public long longValue() {
        return value.longValue();
    }

    protected <T extends State> @Nullable T defaultConversion(@Nullable Class<T> target) {
        return State.super.as(target);
    }

    @Override
    public <T extends State> @Nullable T as(@Nullable Class<T> target) {
        if (target == OnOffType.class) {
            return target.cast(OnOffType.from(!equals(ZERO)));
        } else if (target == PercentType.class) {
            return target.cast(PercentType.derived(toBigDecimal().multiply(BIG_DECIMAL_HUNDRED)));
        } else if (target == UpDownType.class) {
            if (equals(ZERO)) {
                return target.cast(UpDownType.UP);
            } else if (toBigDecimal().compareTo(BigDecimal.ONE) == 0) {
                return target.cast(UpDownType.DOWN);
            } else {
                return null;
            }
        } else if (target == OpenClosedType.class) {
            if (equals(ZERO)) {
                return target.cast(OpenClosedType.CLOSED);
            } else if (toBigDecimal().compareTo(BigDecimal.ONE) == 0) {
                return target.cast(OpenClosedType.OPEN);
            } else {
                return null;
            }
        } else if (target == HSBType.class) {
            return target.cast(new HSBType(DecimalType.ZERO, PercentType.ZERO,
                    PercentType.derived(this.toBigDecimal().multiply(BIG_DECIMAL_HUNDRED))));
        } else if (target == DateTimeType.class) {
            return target.cast(new DateTimeType(value.toString()));
        } else {
            return defaultConversion(target);
        }
    }
}
