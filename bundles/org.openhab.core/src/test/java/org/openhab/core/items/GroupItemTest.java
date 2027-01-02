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
package org.openhab.core.items;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.library.items.DimmerItem;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;

/**
 * The {@link GroupItemTest} contains tests for {@link GroupItem}
 *
 * @author Jan N. Klug - Initial contribution
 * @author Michael Weger - tests for toAcceptedState
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class GroupItemTest {
    private static final String ITEM_NAME = "test";

    private @Mock @NonNullByDefault({}) NumberItem baseItemMock;

    @Test
    public void testMetadataIsPropagatedToBaseItem() {
        GroupItem groupItem = new GroupItem(ITEM_NAME, baseItemMock, new GroupFunction.Equality());

        Metadata metadata = new Metadata(new MetadataKey("foo", ITEM_NAME), "foo", null);
        Metadata updatedMetadata = new Metadata(new MetadataKey("foo", ITEM_NAME), "bar", null);

        groupItem.addedMetadata(metadata);
        verify(baseItemMock).addedMetadata(eq(metadata));

        groupItem.updatedMetadata(metadata, updatedMetadata);
        verify(baseItemMock).updatedMetadata(eq(metadata), eq(updatedMetadata));

        groupItem.removedMetadata(updatedMetadata);
        verify(baseItemMock).removedMetadata(eq(updatedMetadata));
    }

    @Test
    public void testRemoveMemberRemovesGroupName() {
        GroupItem groupItem = new GroupItem(ITEM_NAME);
        SwitchItem member = new SwitchItem("member");
        member.addGroupName("otherGroup");

        groupItem.addMember(member);
        assertEquals(Set.of(member), groupItem.getMembers());
        assertEquals(List.of("otherGroup", ITEM_NAME), member.getGroupNames());

        groupItem.removeMember(member);
        assertEquals(Set.of(), groupItem.getMembers());
        assertEquals(List.of("otherGroup"), member.getGroupNames());
    }

    @Test
    public void testRemoveMemberRemovesGroupNameOfNonMember() {
        GroupItem groupItem = new GroupItem(ITEM_NAME);
        SwitchItem item = new SwitchItem("item");
        item.addGroupName(ITEM_NAME);

        groupItem.removeMember(item);
        assertEquals(List.of(), item.getGroupNames());
    }

    @Test
    public void testRemoveAllMembersRemovesGroupName() {
        GroupItem groupItem = new GroupItem(ITEM_NAME);
        SwitchItem member1 = new SwitchItem("member1");
        SwitchItem member2 = new SwitchItem("member2");
        groupItem.addMember(member1);
        groupItem.addMember(member2);

        groupItem.removeAllMembers();
        assertEquals(Set.of(), groupItem.getMembers());
        assertEquals(List.of(), member1.getGroupNames());
        assertEquals(List.of(), member2.getGroupNames());
    }

    @Test
    public void testDisposeKeepsGroupNameOnMembers() {
        GroupItem groupItem = new GroupItem(ITEM_NAME);
        SwitchItem member = new SwitchItem("member");
        groupItem.addMember(member);

        groupItem.dispose();
        assertEquals(Set.of(), groupItem.getMembers());
        assertEquals(List.of(ITEM_NAME), member.getGroupNames());
    }

    @Test
    public void testToAcceptedStateUsesTheBaseItem() {
        GroupItem groupItem = new GroupItem(ITEM_NAME, new DimmerItem("base"), new GroupFunction.Equality());

        assertEquals(PercentType.HUNDRED, groupItem.toAcceptedState(OnOffType.ON));
        assertEquals(new PercentType(25), groupItem.toAcceptedState(new PercentType(25)));
        assertNull(groupItem.toAcceptedState(new DecimalType(25)));
    }

    @Test
    public void testToAcceptedStateAcceptsAnyStateWithoutBaseItem() {
        GroupItem groupItem = new GroupItem(ITEM_NAME);

        assertEquals(OnOffType.ON, groupItem.toAcceptedState(OnOffType.ON));
        assertEquals(new DecimalType(25), groupItem.toAcceptedState(new DecimalType(25)));
    }
}
