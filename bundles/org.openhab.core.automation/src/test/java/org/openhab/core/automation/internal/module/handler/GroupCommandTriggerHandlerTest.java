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
 * Test cases for {@link GroupCommandTriggerHandler}
 *
 * @author Jan N. Klug - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
class GroupCommandTriggerHandlerTest extends JavaTest {
    private @Mock @NonNullByDefault({}) Trigger moduleMock;
    private @Mock @NonNullByDefault({}) BundleContext contextMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;

    @Test
    public void testWarningLoggedWhenConfigurationInvalid() {
        when(moduleMock.getConfiguration()).thenReturn(new Configuration());
        when(moduleMock.getId()).thenReturn("triggerId");
        setupInterceptedLogger(GroupCommandTriggerHandler.class, LogLevel.WARN);

        new GroupCommandTriggerHandler(moduleMock, "ruleId", contextMock, itemRegistryMock);

        stopInterceptedLogger(GroupCommandTriggerHandler.class);

        assertLogMessage(GroupCommandTriggerHandler.class, LogLevel.WARN,
                "GroupCommandTrigger triggerId of rule ruleId has no groupName configured and will not work.");
    }

    @Test
    public void testNoWarningLoggedWhenConfigurationValid() {
        when(moduleMock.getConfiguration())
                .thenReturn(new Configuration(Map.of(GroupCommandTriggerHandler.CFG_GROUPNAME, "name")));
        when(moduleMock.getId()).thenReturn("triggerId");
        setupInterceptedLogger(GroupCommandTriggerHandler.class, LogLevel.WARN);

        new GroupCommandTriggerHandler(moduleMock, "ruleId", contextMock, itemRegistryMock);

        stopInterceptedLogger(GroupCommandTriggerHandler.class);

        assertLogMessage(GroupCommandTriggerHandler.class, LogLevel.WARN,
                "Group 'name' needed for rule 'ruleId' is missing. Trigger 'triggerId' will not work.");
    }

    @Test
    public void testFilterAcceptsCommandToMember() {
        EventFilter filter = createFilter();
        when(itemRegistryMock.get("member")).thenReturn(item("member", "group"));

        assertTrue(filter.apply(ItemEventFactory.createCommandEvent("member", OnOffType.ON)));
    }

    @Test
    public void testFilterRejectsCommandToNonMember() {
        EventFilter filter = createFilter();
        when(itemRegistryMock.get("other")).thenReturn(item("other", "otherGroup"));

        assertFalse(filter.apply(ItemEventFactory.createCommandEvent("other", OnOffType.ON)));
    }

    @Test
    public void testFilterRejectsCommandToUnknownItem() {
        EventFilter filter = createFilter();

        assertFalse(filter.apply(ItemEventFactory.createCommandEvent("unknown", OnOffType.ON)));
    }

    @Test
    public void testFilterFollowsGroupMembership() {
        EventFilter filter = createFilter();
        SwitchItem member = new SwitchItem("member");
        when(itemRegistryMock.get("member")).thenReturn(member);
        assertFalse(filter.apply(ItemEventFactory.createCommandEvent("member", OnOffType.ON)));

        // no item registry event, like a script calling addMember()
        new GroupItem("group").addMember(member);
        assertTrue(filter.apply(ItemEventFactory.createCommandEvent("member", OnOffType.ON)));
    }

    @Test
    public void testFilterAcceptsEventIfLookupFails() {
        EventFilter filter = createFilter();
        when(itemRegistryMock.get("member")).thenThrow(new NullPointerException());

        assertTrue(filter.apply(ItemEventFactory.createCommandEvent("member", OnOffType.ON)));
    }

    @Test
    public void testFilterAcceptsOnlyAddedOrRemovedGroup() {
        EventFilter filter = createFilter();

        assertTrue(filter.apply(ItemEventFactory.createAddedEvent(new GroupItem("group"))));
        assertTrue(filter.apply(ItemEventFactory.createRemovedEvent(new GroupItem("group"))));
        assertFalse(filter.apply(ItemEventFactory.createAddedEvent(item("member", "group"))));
    }

    private EventFilter createFilter() {
        when(moduleMock.getConfiguration())
                .thenReturn(new Configuration(Map.of(GroupCommandTriggerHandler.CFG_GROUPNAME, "group")));
        return Objects.requireNonNull(
                new GroupCommandTriggerHandler(moduleMock, "ruleId", contextMock, itemRegistryMock).getEventFilter());
    }

    private static Item item(String name, String groupName) {
        SwitchItem item = new SwitchItem(name);
        item.addGroupName(groupName);
        return item;
    }
}
