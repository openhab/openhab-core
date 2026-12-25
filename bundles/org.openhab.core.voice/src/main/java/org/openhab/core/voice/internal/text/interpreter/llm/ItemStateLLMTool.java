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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.types.State;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParam;
import org.openhab.core.voice.text.interpreter.llm.LLMToolParamType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The {@link ItemStateLLMTool} is an {@link LLMTool} that allows to get the state of an item.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
@Component(service = LLMTool.class, immediate = true)
public class ItemStateLLMTool implements LLMTool {
    public static final String ID = "item-get-state";

    private final ItemRegistry itemRegistry;
    private final ItemPermissionResolver itemPermissionResolver;
    private final TimeZoneProvider timeZoneProvider;

    @Activate
    public ItemStateLLMTool(final @Reference ItemRegistry itemRegistry,
            final @Reference ItemPermissionResolver itemPermissionResolver,
            final @Reference TimeZoneProvider timeZoneProvider) {
        this.itemRegistry = itemRegistry;
        this.itemPermissionResolver = itemPermissionResolver;
        this.timeZoneProvider = timeZoneProvider;
    }

    @Override
    public String getUID() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return "Get State";
    }

    @Override
    public String getShortDescription(@Nullable Locale locale) {
        return "Returns current state of Item(s).";
    }

    @Override
    public String getDescription(@Nullable Locale locale) {
        return """
                Returns the current state of Item(s).
                Item states can be retrieved by:
                - Item name(s)
                - Group name: returns members' states
                Optionally, returned Item states can be filtered by a specified state.
                """;
    }

    @Override
    public List<LLMToolParam> getParamDescriptions(@Nullable Locale locale) {
        return List.of(
                new LLMToolParam("itemNames", LLMToolParamType.STRING, "Comma-separated list of Item names", List.of(),
                        false),
                new LLMToolParam("groupName", LLMToolParamType.STRING, "Name of Group Item whose members to return",
                        List.of(), false),
                new LLMToolParam("stateFilter", LLMToolParamType.STRING,
                        "Filter returned Items by this state, e.g. \"ON\", \"OPEN\"", List.of(), false));
    }

    @Override
    public String call(Map<String, Object> params, @Nullable Locale locale) throws LLMToolException {
        Object itemNamesObj = params.get("itemNames");
        Object groupNameObj = params.get("groupName");
        if (!(itemNamesObj instanceof String) && !(groupNameObj instanceof String)) {
            throw new LLMToolException("Parameter 'itemNames' or 'groupName' must be specified.");
        }
        if (itemNamesObj instanceof String && groupNameObj instanceof String) {
            throw new LLMToolException("Either parameter 'itemNames' or 'groupName' must be specified, but not both.");
        }

        String stateFilter = null;
        if (params.get("stateFilter") instanceof String stateFilterStr) {
            stateFilter = stateFilterStr;
        }

        List<Item> items = new ArrayList<>();

        if (itemNamesObj instanceof String itemNamesStr) {
            Set<String> itemNames = Arrays.stream(itemNamesStr.split(",")) //
                    .map(String::trim) //
                    .map(LLMToolUtil::removeDotPrefix) //
                    .collect(Collectors.toCollection(LinkedHashSet::new)); // Use LinkedHashSet to retain order
            for (String itemName : itemNames) {
                items.add(LLMToolUtil.resolveAndValidateItem(itemRegistry, itemPermissionResolver, itemName).item());
            }
        } else if (groupNameObj instanceof String groupNameStr) {
            Item group = LLMToolUtil.resolveAndValidateItem(itemRegistry, itemPermissionResolver, groupNameStr).item();
            if (!(group instanceof GroupItem groupItem)) {
                throw new LLMToolException("Parameter 'groupName' must name a Group Item.");
            }
            items.addAll(groupItem.getMembers().stream().filter(itemPermissionResolver::isAccessible).toList());
        }

        if (items.isEmpty()) {
            throw new LLMToolException("No items found.");
        }

        // the caller already knows the name of a single requested Item, whereas it needs the names of Group members
        boolean stateOnly = itemNamesObj instanceof String && items.size() == 1;

        StringBuilder sb = new StringBuilder();
        for (Item item : items) {
            State state = item.getState();
            if (stateFilter != null && !stateFilter.equals(state.toString())) {
                continue;
            }
            String formattedState = LLMToolUtil.formatItemState(item, state, locale, timeZoneProvider.getTimeZone());
            if (stateOnly) {
                return formattedState;
            }
            // escape line breaks, so a multi-line state cannot be mistaken for the state of another Item
            sb.append(item.getName()).append(": ").append(formattedState.replaceAll("\\R", "\\\\n")).append("\n");
        }

        return sb.toString();
    }
}
