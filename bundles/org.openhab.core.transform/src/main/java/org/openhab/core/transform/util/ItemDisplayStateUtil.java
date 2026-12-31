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
package org.openhab.core.transform.util;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.IllegalFormatException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.Item;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.transform.TransformationException;
import org.openhab.core.transform.TransformationHelper;
import org.openhab.core.transform.TransformationService;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateOption;
import org.openhab.core.types.UnDefType;
import org.openhab.core.types.util.UnitUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Utility class for getting the display state of an Item from its {@link StateDescription}.
 *
 * @author Florian Hotze - Initial contribution (extracted from SseItemStatesEventBuilder)
 * @author Kai Kreuzer - Linear-time transformation matching
 * @author Dan Cunningham - Remove the transformation from a pattern
 * @author Kai Kreuzer - Bound the width, precision and number of conversions of patterns
 */
@NonNullByDefault
public class ItemDisplayStateUtil {

    private static final Logger LOGGER = LoggerFactory.getLogger(ItemDisplayStateUtil.class);

    /**
     * The largest length of a pattern that is applied. {@link java.util.Formatter} parses it with a regular expression
     * whose run time grows with the square of the length for a long run of zeros, which can be flags as well as digits
     * of the width.
     */
    private static final int MAX_PATTERN_LENGTH = 500;

    /**
     * The largest width and precision of a conversion in a pattern that is applied. A pattern can come from an item
     * label that a device supplied, and {@link java.util.Formatter} pads the result to the width and adds as many
     * digits as the precision asks for, so {@code %999999999s} would build a string of a billion characters.
     */
    private static final int MAX_WIDTH_OR_PRECISION = 100;

    /**
     * The largest number of conversions in a pattern that is applied. Each conversion adds up to its width or the
     * length of its argument, and {@code %1$s} adds the whole value again, so without this limit the result would
     * still grow with the length of the pattern.
     */
    private static final int MAX_CONVERSIONS = 20;

    /**
     * Finds the conversions of a pattern, with the width in group 1 and the precision in group 2, as
     * {@link java.util.Formatter} parses them: up to and including the conversion character, which can also be
     * {@code %}. {@code %%} is such a conversion, and so is {@code %5%}, which pads a percent sign to the width.
     * The possessive quantifiers keep the run time linear.
     */
    private static final Pattern CONVERSION_PATTERN = Pattern
            .compile("%(?:\\d++\\$)?[-#+ 0,(<]*+(\\d++)?(?:\\.(\\d++))?[tT]?[a-zA-Z%]");

    // QuantityType replaces %unit% with this conversion before it formats its value
    private static final String UNIT_CONVERSION = "%2$s";

    // HSBType replaces one of them with %s before it formats its value
    private static final String HSB_PLACEHOLDER = "%hsb%";
    private static final String RGB_PLACEHOLDER = "%rgb%";

    /**
     * RegEx to extract and parse a transformation function call, e.g., <code>MAP(en.map):%s</code>
     * Start at each line boundary so a failed match never retries overlapping suffixes of that line.
     * The first opening parenthesis and the last closing delimiter determine the function argument.
     */
    public static final Pattern EXTRACT_TRANSFORM_FUNCTION_PATTERN = Pattern
            .compile("(?m)^([^(\\r\\n\\x{85}\\x{2028}\\x{2029}]*+)\\((.*)\\):(.*)");

    /**
     * Removes the transformation from a pattern and keeps only its format part, for example {@code %s} of
     * {@code MAP(en.map):%s}. The rest of a transformation pattern can contain the script of an inline
     * transformation, so only administrators should get it. A pattern without a transformation is returned
     * unchanged. When the transformation does not start the pattern, or other text follows it on later lines, an
     * empty string is returned, since that text can be part of a script.
     *
     * @param pattern the pattern
     * @return the format part of a transformation pattern, an empty string when the pattern holds more than the
     *         transformation (see above), or the pattern itself when it holds no transformation
     * @since 5.3.0
     */
    public static String withoutTransformation(String pattern) {
        Matcher matcher = EXTRACT_TRANSFORM_FUNCTION_PATTERN.matcher(pattern);
        if (!matcher.find()) {
            return pattern;
        }
        return matcher.start() == 0 && pattern.substring(matcher.end()).isBlank() ? matcher.group(3) : "";
    }

    /**
     * Transform an arbitrary value with a transformation service
     *
     * @param serviceName the name of the transformation service
     * @param function the name of the transformation function
     * @param value the value to transform
     * @return the transformed state, can be null if the transformation function returns null
     * @throws TransformationException when state formatting failed, the transformation service is unavailable, or the
     *             transformation failed
     */
    public static @Nullable String transform(String serviceName, String function, String value)
            throws TransformationException {
        TransformationService transformation = TransformationHelper.getTransformationService(serviceName);
        if (transformation != null) {
            try {
                return transformation.transform(function, value);
            } catch (RuntimeException e) {
                throw new TransformationException(
                        "Transformation service of type '" + serviceName + "' threw an exception: " + e.getMessage(),
                        e);
            }
        } else {
            throw new TransformationException("Transformation service of type '" + serviceName + "' is not available.");
        }
    }

    /**
     * Transform an Item state with a transformation service
     *
     * @param serviceName the name of the transformation service
     * @param function the name of the transformation function
     * @param format the format to apply to the state before applying the transformation function
     * @param state the state to transform
     * @return the transformed state, can be null if the transformation function returns null
     * @throws TransformationException when state formatting failed, the format exceeds the limits of
     *             {@link #exceedsFormatLimits(String)}, the transformation service is unavailable, or the
     *             transformation failed
     */
    public static @Nullable String transform(String serviceName, String function, String format, State state,
            ZoneId zoneId) throws TransformationException {
        if (exceedsFormatLimits(format)) {
            throw new TransformationException("The format has more than " + MAX_PATTERN_LENGTH
                    + " characters, more than " + MAX_CONVERSIONS + " conversions or a width or precision above "
                    + MAX_WIDTH_OR_PRECISION + ", which is not supported");
        }
        String effectiveFormat = state instanceof UnDefType ? "%s" : format;
        try {
            if (state instanceof DateTimeType dtt) {
                return transform(serviceName, function, dtt.format(format, zoneId));
            } else {
                return transform(serviceName, function, state.format(effectiveFormat));
            }
        } catch (IllegalArgumentException e) {
            throw new TransformationException("Cannot format state '" + state + "' to format '" + effectiveFormat + "'",
                    e);
        }
    }

    /**
     * Get the display state of an item.
     *
     * @param item the item
     * @param locale the locale
     * @param zoneId the timezone id
     * @return the display state
     */
    public static @Nullable String getDisplayState(Item item, @Nullable Locale locale, ZoneId zoneId) {
        return getDisplayState(item, item.getState(), locale, zoneId);
    }

    /**
     * Get the display state of an item for a given state.
     *
     * @param item the item
     * @param state the state
     * @param locale the locale
     * @param zoneId the timezone id
     * @return the display state
     */
    public static @Nullable String getDisplayState(Item item, State state, @Nullable Locale locale, ZoneId zoneId) {
        StateDescription stateDescription = item.getStateDescription(locale);
        if (stateDescription == null) {
            return state.toString();
        }
        return formatState(item.getName(), stateDescription.getPattern(), stateDescription.getOptions(), state, zoneId);
    }

    /**
     * Format a state with the provided pattern. A pattern that exceeds the limits of
     * {@link #exceedsFormatLimits(String)} is not applied, and the state is returned as it is.
     *
     * @param pattern the pattern to format
     * @param state the state
     * @param zoneId the timezone id
     * @return the display state
     */
    public static @Nullable String formatState(String itemName, @Nullable String pattern, List<StateOption> options,
            State state, ZoneId zoneId) {
        String displayState = state.toString();

        // First check if the pattern is a transformation
        Matcher matcher;
        if (pattern != null && (matcher = EXTRACT_TRANSFORM_FUNCTION_PATTERN.matcher(pattern)).find()) {
            String format = matcher.group(3);
            if (exceedsFormatLimits(format)) {
                logFormatLimitsExceeded(itemName);
                return displayState;
            }
            try {
                String type = matcher.group(1);
                String function = matcher.group(2);

                displayState = transform(type, function, format, state, zoneId);
                if (displayState == null) {
                    displayState = state.toString();
                }
            } catch (TransformationException e) {
                LOGGER.warn("Failed transforming the state '{}' on item '{}' with pattern '{}': {}", state, itemName,
                        pattern, e.getMessage());
            }
        }
        // If no transformation, NULL/UNDEF state is returned as "NULL"/"UNDEF" without considering anything else
        else if (!(state instanceof UnDefType)) {
            if (pattern != null && exceedsFormatLimits(pattern)) {
                logFormatLimitsExceeded(itemName);
                return displayState;
            }
            boolean optionMatched = false;
            if (!options.isEmpty()) {
                // Prefer an exact match over the numeric fallback, regardless of the option order
                String label = findExactOptionLabel(options, state.toString());
                if (label == null) {
                    // Fall back to the first numerically matching option (e.g. option "0" vs. state "0.0")
                    label = findNumericOptionLabel(options, state);
                }
                if (label != null) {
                    optionMatched = true;
                    try {
                        displayState = pattern == null ? label : String.format(pattern, label);
                    } catch (IllegalFormatException e) {
                        LOGGER.debug(
                                "Unable to format option label '{}' of item {} using format pattern '{}': {}, displaying option label",
                                label, itemName, pattern, e.getMessage());
                        displayState = label;
                    }
                }
            }
            if (pattern != null && !optionMatched) {
                // if it's not a transformation pattern and there is no matching state option,
                // then it must be a format string
                if (state instanceof QuantityType quantityState) {
                    // sanity convert current state to the item state description unit in case it was
                    // updated in the meantime. The item state is still in the "original" unit while the
                    // state description will display the new unit:
                    Unit<?> patternUnit = UnitUtils.parseUnit(pattern);
                    if (patternUnit != null && !quantityState.getUnit().equals(patternUnit)) {
                        quantityState = quantityState.toInvertibleUnit(patternUnit);
                    }

                    if (quantityState != null) {
                        state = quantityState;
                    }
                }

                // The following exception handling has been added to work around a Java bug with formatting
                // numbers. See http://bugs.sun.com/view_bug.do?bug_id=6476425
                // This also handles IllegalFormatConversionException, which is a subclass of
                // IllegalArgument.
                try {
                    if (state instanceof DateTimeType dateTimeState) {
                        displayState = dateTimeState.format(pattern, zoneId);
                    } else {
                        displayState = state.format(pattern);
                    }
                } catch (IllegalArgumentException e) {
                    LOGGER.warn(
                            "Unable to format value '{}' of item {} using format pattern '{}': {}, displaying raw state",
                            state, itemName, pattern, e.getMessage());
                    displayState = state.toString();
                }
            }
        }

        return displayState;
    }

    /**
     * Checks whether formatting a value with the pattern can take long or make the result much longer than the pattern
     * and the value: through a pattern of more than 500 characters, through a conversion with a width or precision
     * above 100, which pads the result or adds digits up to that number of characters, or through more than 20
     * conversions, each of which can add the whole value again. The pattern is checked as {@link java.util.Formatter}
     * parses it, and also as the state types change it before they format their value: {@link QuantityType} replaces
     * {@code %unit%} with {@code %2$s}, and {@code HSBType} replaces {@code %hsb%} or {@code %rgb%} with {@code %s}.
     * Such a replacement can make the following text a conversion of its own.
     *
     * @param pattern the pattern, only its format part if it contains a transformation
     * @return true if the pattern must not be applied
     * @since 5.3.1
     */
    public static boolean exceedsFormatLimits(String pattern) {
        return pattern.length() > MAX_PATTERN_LENGTH //
                || exceedsLimitsAsParsed(pattern)
                || exceedsLimitsAsParsed(pattern.replace(UnitUtils.UNIT_PLACEHOLDER, UNIT_CONVERSION))
                || exceedsLimitsAsParsed(pattern.replace(HSB_PLACEHOLDER, "%s"))
                || exceedsLimitsAsParsed(pattern.replace(RGB_PLACEHOLDER, "%s"));
    }

    private static boolean exceedsLimitsAsParsed(String pattern) {
        // A percent sign that does not start a valid conversion makes Formatter reject the whole pattern before it
        // formats anything, so skipping it cannot miss a conversion that is applied.
        Matcher matcher = CONVERSION_PATTERN.matcher(pattern);
        int conversions = 0;
        while (matcher.find()) {
            if (++conversions > MAX_CONVERSIONS || exceedsLimit(matcher.group(1)) || exceedsLimit(matcher.group(2))) {
                return true;
            }
        }
        return false;
    }

    private static void logFormatLimitsExceeded(String itemName) {
        // neither the pattern nor the state is logged, as both can be long and come from a device
        LOGGER.warn(
                "Unable to format the state of item {}: its format pattern has more than {} characters, more than {} conversions or a width or precision above {}, displaying raw state",
                itemName, MAX_PATTERN_LENGTH, MAX_CONVERSIONS, MAX_WIDTH_OR_PRECISION);
    }

    private static boolean exceedsLimit(@Nullable String number) {
        // more than three digits would be too large anyway, and parsing them could overflow
        return number != null && (number.length() > 3 || Integer.parseInt(number) > MAX_WIDTH_OR_PRECISION);
    }

    /**
     * Check whether a state option value is numerically equal to a decimal state, e.g., option "0" vs. state "0.0".
     *
     * @param optionValue the state option value
     * @param state the current state
     * @return true if the state is a {@link DecimalType} and the option value parses to the same number
     */
    private static boolean matchesNumericOption(String optionValue, State state) {
        if (!(state instanceof DecimalType decimalState)) {
            return false;
        }
        try {
            return new BigDecimal(optionValue).compareTo(decimalState.toBigDecimal()) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Find the label of the first state option whose value exactly equals the given state string.
     *
     * @param options the state options
     * @param stateString the state's string representation
     * @return the label of the matching option, or null if no labelled option matches
     */
    private static @Nullable String findExactOptionLabel(List<StateOption> options, String stateString) {
        for (StateOption option : options) {
            String label = option.getLabel();
            if (label != null && option.getValue().equals(stateString)) {
                return label;
            }
        }
        return null;
    }

    /**
     * Find the label of the first state option whose value is numerically equal to the given state.
     *
     * @param options the state options
     * @param state the current state
     * @return the label of the matching option, or null if no labelled option matches
     */
    private static @Nullable String findNumericOptionLabel(List<StateOption> options, State state) {
        for (StateOption option : options) {
            String label = option.getLabel();
            if (label != null && matchesNumericOption(option.getValue(), state)) {
                return label;
            }
        }
        return null;
    }
}
