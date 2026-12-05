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
package org.openhab.core.automation.internal.module.handler;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openhab.core.automation.Trigger;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.events.EventFilter;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.test.java.JavaTest;
import org.osgi.framework.BundleContext;

/**
 * Test cases for {@link GroupStateTriggerHandler}
 *
 * @author Jan N. Klug - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
class GroupStateTriggerHandlerTest extends JavaTest {
    private @Mock @NonNullByDefault({}) Trigger moduleMock;
    private @Mock @NonNullByDefault({}) BundleContext contextMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;

    @Test
    public void testWarningLoggedWhenConfigurationInvalid() {
        when(moduleMock.getConfiguration()).thenReturn(new Configuration());
        when(moduleMock.getId()).thenReturn("triggerId");
        setupInterceptedLogger(GroupStateTriggerHandler.class, LogLevel.WARN);

        new GroupStateTriggerHandler(moduleMock, "ruleId", contextMock, itemRegistryMock);

        stopInterceptedLogger(GroupStateTriggerHandler.class);

        assertLogMessage(GroupStateTriggerHandler.class, LogLevel.WARN,
                "GroupStateTrigger triggerId of rule ruleId has no groupName configured and will not work.");
    }

    @Test
    public void testNoWarningLoggedWhenConfigurationValid() {
        when(moduleMock.getConfiguration())
                .thenReturn(new Configuration(Map.of(GroupStateTriggerHandler.CFG_GROUPNAME, "name")));
        when(moduleMock.getId()).thenReturn("triggerId");
        setupInterceptedLogger(GroupStateTriggerHandler.class, LogLevel.WARN);

        new GroupStateTriggerHandler(moduleMock, "ruleId", contextMock, itemRegistryMock);

        stopInterceptedLogger(GroupStateTriggerHandler.class);

        assertLogMessage(GroupStateTriggerHandler.class, LogLevel.WARN,
                "Group 'name' needed for rule 'ruleId' is missing. Trigger 'triggerId' will not work.");
    }

    @Test
    public void testFilterAcceptsStateUpdateOfMember() {
        EventFilter filter = createFilter(GroupStateTriggerHandler.UPDATE_MODULE_TYPE_ID, group("group", "member"));

        assertTrue(filter.apply(ItemEventFactory.createStateUpdatedEvent("member", OnOffType.ON, null)));
    }

    @Test
    public void testFilterRejectsStateUpdateOfNonMember() {
        EventFilter filter = createFilter(GroupStateTriggerHandler.UPDATE_MODULE_TYPE_ID, group("group", "member"));

        assertFalse(filter.apply(ItemEventFactory.createStateUpdatedEvent("other", OnOffType.ON, null)));
    }

    @Test
    public void testFilterRejectsStateUpdateOfUnknownItem() {
        EventFilter filter = createFilter(GroupStateTriggerHandler.UPDATE_MODULE_TYPE_ID, group("group", "member"));

        assertFalse(filter.apply(ItemEventFactory.createStateUpdatedEvent("unknown", OnOffType.ON, null)));
    }

    @Test
    public void testFilterAcceptsStateChangeOfMember() {
        EventFilter filter = createFilter(GroupStateTriggerHandler.CHANGE_MODULE_TYPE_ID, group("group", "member"));

        assertTrue(filter.apply(
                ItemEventFactory.createStateChangedEvent("member", OnOffType.ON, OnOffType.OFF, null, null, null)));
    }

    @Test
    public void testFilterPassesItemLifecycleEvents() {
        EventFilter filter = createFilter(GroupStateTriggerHandler.UPDATE_MODULE_TYPE_ID, group("group", "member"));

        assertTrue(filter.apply(ItemEventFactory.createAddedEvent(new GroupItem("group"))));
        assertTrue(filter.apply(ItemEventFactory.createRemovedEvent(new GroupItem("group"))));
        assertTrue(filter.apply(ItemEventFactory.createAddedEvent(item("member", "group"))));
        assertTrue(filter.apply(ItemEventFactory.createUpdateEvent(item("member", "group"), item("member", "group"))));
    }

    @Test
    public void testFilterTracksGroupMembershipChanges() {
        when(moduleMock.getConfiguration())
                .thenReturn(new Configuration(Map.of(GroupStateTriggerHandler.CFG_GROUPNAME, "group")));
        when(moduleMock.getTypeUID()).thenReturn(GroupStateTriggerHandler.UPDATE_MODULE_TYPE_ID);
        GroupItem group = group("group");
        when(itemRegistryMock.get("group")).thenReturn(group);
        GroupStateTriggerHandler handler = new GroupStateTriggerHandler(moduleMock, "ruleId", contextMock,
                itemRegistryMock);
        EventFilter filter = Objects.requireNonNull(handler.getEventFilter());

        assertFalse(filter.apply(ItemEventFactory.createStateUpdatedEvent("member", OnOffType.ON, null)));

        group.addMember(item("member", "group"));
        handler.receive(ItemEventFactory.createAddedEvent(item("member", "group")));

        assertTrue(filter.apply(ItemEventFactory.createStateUpdatedEvent("member", OnOffType.ON, null)));
    }

    private EventFilter createFilter(String typeUID, GroupItem group) {
        when(moduleMock.getConfiguration())
                .thenReturn(new Configuration(Map.of(GroupStateTriggerHandler.CFG_GROUPNAME, group.getName())));
        when(moduleMock.getTypeUID()).thenReturn(typeUID);
        when(itemRegistryMock.get(group.getName())).thenReturn(group);
        return Objects.requireNonNull(
                new GroupStateTriggerHandler(moduleMock, "ruleId", contextMock, itemRegistryMock).getEventFilter());
    }

    private static GroupItem group(String name, String... memberNames) {
        GroupItem group = new GroupItem(name);
        for (String memberName : memberNames) {
            group.addMember(item(memberName, name));
        }
        return group;
    }

    private static Item item(String name, String groupName) {
        SwitchItem item = new SwitchItem(name);
        item.addGroupName(groupName);
        return item;
    }
}
