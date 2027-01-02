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
package org.openhab.core.voice.internal.text.interpreter.llm;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.transform.util.ItemDisplayStateUtil;
import org.openhab.core.types.State;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.UnrecoverableLLMToolException;

/**
 * Utility class for LLM tool implementations.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
final class LLMToolUtil {
    private LLMToolUtil() {
    }

    /**
     * Resolves an item by its item name and validates that it exists and HLIs have access to it.
     *
     * @param itemRegistry
     * @param itemPermissionResolver
     * @param itemName
     * @return the resolved item and its permission
     * @throws LLMToolException if the item does not exist, or HLIs have no access to it
     */
    public static ItemAndPermission resolveAndValidateItem(ItemRegistry itemRegistry,
            ItemPermissionResolver itemPermissionResolver, String itemName) throws LLMToolException {
        Item item;
        try {
            item = itemRegistry.getItem(LLMToolUtil.removeDotPrefix(itemName));
        } catch (ItemNotFoundException e) {
            throw new UnrecoverableLLMToolException("Item not found: " + itemName, e);
        }

        ItemPermission permission = itemPermissionResolver.getPermission(item);
        if (permission == ItemPermission.NO_ACCESS) {
            throw new UnrecoverableLLMToolException("Item not found: " + itemName);
        }

        return new ItemAndPermission(item, permission);
    }

    /**
     * Resolves an item from the <code>itemName</code> parameter and validates that it exists and HLIs have access to
     * it.
     *
     * @param itemRegistry
     * @param itemPermissionResolver
     * @param params the {@link org.openhab.core.voice.text.interpreter.llm.LLMTool#call(Map, Locale)} parameters
     * @return the resolved item and its permission
     * @throws LLMToolException if the <code>itemName</code> parameter is missing, the item does not exist, or HLIs have
     *             no access to it
     */
    public static ItemAndPermission resolveAndValidateItem(ItemRegistry itemRegistry,
            ItemPermissionResolver itemPermissionResolver, Map<String, Object> params) throws LLMToolException {
        Object itemNameObj = params.get("itemName");
        if (!(itemNameObj instanceof String itemName)) {
            throw new LLMToolException("Missing or invalid required parameter 'itemName'");
        }

        return resolveAndValidateItem(itemRegistry, itemPermissionResolver, itemName);
    }

    /**
     * Removes the dot prefix of Item names, commonly added by LLMs when copying Item names over from the system prompt.
     *
     * @param itemName item name, optionally prefixed with dots: <code>...ItemName</code>
     * @return item name without the dot prefix: <code>ItemName</code>
     */
    public static String removeDotPrefix(String itemName) {
        int lastDot = itemName.lastIndexOf('.');
        if (lastDot != -1) {
            return itemName.substring(lastDot + 1);
        }
        return itemName;
    }

    /**
     * Parses a time string into a {@link ZonedDateTime}.
     * <p>
     * Supports:
     * <ul>
     * <li>{@code "now"} (case-insensitive)</li>
     * <li>Relative ISO-8601 duration or period prefixed with '+' or '-' (e.g. {@code "-PT4H"}, {@code "+P1D"})</li>
     * <li>Absolute ISO-8601 timestamp with or without time-zone</li>
     * </ul>
     *
     * @param timeStr the string to parse
     * @param now the reference time for relative expressions
     * @param zoneId the timezone to use when parsing absolute timestamps without offset/timezone
     * @return the parsed {@link ZonedDateTime}
     * @throws LLMToolException if the time string cannot be parsed
     */
    public static ZonedDateTime parseTime(String timeStr, ZonedDateTime now, ZoneId zoneId) throws LLMToolException {
        String trimmed = timeStr.trim();
        if ("now".equalsIgnoreCase(trimmed)) {
            return now;
        }

        if (trimmed.startsWith("+") || trimmed.startsWith("-")) {
            boolean negative = trimmed.startsWith("-");
            String durationStr = trimmed.substring(1);
            try {
                Duration duration = Duration.parse(durationStr);
                return negative ? now.minus(duration) : now.plus(duration);
            } catch (DateTimeParseException e) {
                try {
                    Period period = Period.parse(durationStr);
                    return negative ? now.minus(period) : now.plus(period);
                } catch (DateTimeParseException pe) {
                    throw new LLMToolException("Invalid ISO duration offset: " + timeStr, pe);
                }
            }
        }

        try {
            return ZonedDateTime.parse(trimmed).withZoneSameInstant(zoneId);
        } catch (DateTimeParseException e1) {
            try {
                return LocalDateTime.parse(trimmed).atZone(zoneId);
            } catch (DateTimeParseException e2) {
                throw new LLMToolException("Failed to parse timestamp '" + timeStr + "': " + e2.getMessage(), e2);
            }
        }
    }

    /**
     * Formats a timestamp using the given locale. If the locale is null, the default locale is used.
     * 
     * @param timestamp the timestamp to format
     * @param locale the locale to use for formatting the timestamp
     * @return the formatted timestamp
     */
    public static String formatTimestamp(ZonedDateTime timestamp, @Nullable Locale locale) {
        Locale effectiveLocale = locale != null ? locale : Locale.getDefault();
        DateTimeFormatter formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG)
                .withLocale(effectiveLocale);
        return timestamp.format(formatter);
    }

    /**
     * Formats an Item's state:
     *
     * <ul>
     * <li>if displayState is not null and differs rawState: <code>displayState (rawState)</code></li>
     * <li>else: <code>rawState</code></li>
     * </ul>
     *
     * @param item the item to get the state description from
     * @param state the state to format
     * @param locale the locale to use for formatting the displayState
     * @param zoneId the timezone to use for formatting the displayState
     * @return the formatted state
     */
    public static String formatItemState(Item item, State state, @Nullable Locale locale, ZoneId zoneId) {
        String rawState = state.toString();
        String displayState = ItemDisplayStateUtil.getDisplayState(item, state, locale, zoneId);

        if (displayState != null && !displayState.equals(rawState)) {
            return displayState + " (" + rawState + ")";
        }

        return rawState;
    }

    /**
     * Formats an Item's state:
     *
     * <ul>
     * <li>if displayState is not null and differs rawState: <code>displayState (rawState)</code></li>
     * <li>else: <code>rawState</code></li>
     * </ul>
     *
     * @param item the item which state to format depending on its state description
     * @param locale the locale to use for formatting the displayState
     * @param zoneId the timezone to use for formatting the displayState
     * @return the formatted state
     */
    public static String formatItemState(Item item, @Nullable Locale locale, ZoneId zoneId) {
        return formatItemState(item, item.getState(), locale, zoneId);
    }

    public record ItemAndPermission(Item item, ItemPermission permission) {
    }
}
