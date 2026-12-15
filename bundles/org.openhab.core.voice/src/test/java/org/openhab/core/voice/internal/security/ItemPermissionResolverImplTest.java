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
package org.openhab.core.voice.internal.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.openhab.core.voice.security.ItemPermissionResolver.PERMISSION_PROPERTY;
import static org.openhab.core.voice.security.ItemPermissionResolver.SYSTEM_DEFAULT_SOURCE;
import static org.openhab.core.voice.security.ItemPermissionResolver.VOICE_SYSTEM_NAMESPACE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.voice.internal.VoiceConfigurationConstants;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.security.ItemPermissionResolver.ItemPermissionDetails;

/**
 * Tests for {@link ItemPermissionResolver}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
public class ItemPermissionResolverImplTest {
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistry;
    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistry;

    private @NonNullByDefault({}) ItemPermissionResolverImpl itemAccessResolver;
    private SwitchItem item = new SwitchItem("TestItem");

    @BeforeEach
    public void setUp() {
        itemAccessResolver = new ItemPermissionResolverImpl(itemRegistry, metadataRegistry,
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION,
                        VoiceConfigurationConstants.DEFAULT_IMPLICIT_ITEM_ACCESS.name()));
        item = new SwitchItem("TestItem");
    }

    @AfterEach
    public void tearDown() {
        itemAccessResolver.dispose();
        itemAccessResolver = null;
    }

    @Test
    public void testPermissionIsNotCached() {
        stubMetadata(item.getName(), ItemPermission.READ_WRITE);
        assertTrue(itemAccessResolver.isAccessible(item));

        stubMetadata(item.getName(), ItemPermission.NO_ACCESS);
        assertFalse(itemAccessResolver.isAccessible(item));
    }

    @Test
    public void testGroupMembershipAddedWithoutRegistryEventIsRespected() {
        GroupItem denyGroup = new GroupItem("DenyGroup");
        lenient().when(itemRegistry.get("DenyGroup")).thenReturn(denyGroup);
        stubMetadata("DenyGroup", ItemPermission.NO_ACCESS);

        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(item));

        // adds the group name to the Item without the ItemRegistry notifying its listeners
        denyGroup.addMember(item);

        assertEquals(ItemPermission.NO_ACCESS, itemAccessResolver.getPermission(item));
        assertFalse(itemAccessResolver.isAccessible(item));
    }

    @Test
    public void testAccessChangeListenerNotifiedOnItemRegistryChange() {
        int[] notifications = new int[1];
        itemAccessResolver.addItemAccessChangeListener(() -> notifications[0]++);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<RegistryChangeListener<Item>> listenerCaptor = ArgumentCaptor
                .forClass(RegistryChangeListener.class);
        verify(itemRegistry).addRegistryChangeListener(listenerCaptor.capture());
        listenerCaptor.getValue().added(item);
        listenerCaptor.getValue().updated(item, item);
        listenerCaptor.getValue().removed(item);

        assertEquals(3, notifications[0]);
    }

    @Test
    public void testAccessChangeListenerNotNotifiedOnOtherMetadataNamespace() {
        int[] notifications = new int[1];
        itemAccessResolver.addItemAccessChangeListener(() -> notifications[0]++);
        Metadata metadata = new Metadata(new MetadataKey("otherNamespace", item.getName()), "", Map.of());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<RegistryChangeListener<Metadata>> listenerCaptor = ArgumentCaptor
                .forClass(RegistryChangeListener.class);
        verify(metadataRegistry).addRegistryChangeListener(listenerCaptor.capture());
        listenerCaptor.getValue().added(metadata);
        listenerCaptor.getValue().updated(metadata, metadata);
        listenerCaptor.getValue().removed(metadata);

        assertEquals(0, notifications[0]);
    }

    @Test
    public void testAccessChangeListenerNotifiedOnImplicitAccessChange() {
        int[] notifications = new int[1];
        itemAccessResolver.addItemAccessChangeListener(() -> notifications[0]++);

        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));

        assertEquals(1, notifications[0]);
    }

    @Test
    public void testAccessChangeListenerNotifiedOnVoiceSystemMetadataChange() {
        int[] notifications = new int[1];
        itemAccessResolver.addItemAccessChangeListener(() -> notifications[0]++);
        Metadata metadata = new Metadata(new MetadataKey(VOICE_SYSTEM_NAMESPACE, item.getName()), "", Map.of());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<RegistryChangeListener<Metadata>> listenerCaptor = ArgumentCaptor
                .forClass(RegistryChangeListener.class);
        verify(metadataRegistry).addRegistryChangeListener(listenerCaptor.capture());
        listenerCaptor.getValue().updated(metadata, metadata);

        assertEquals(1, notifications[0]);
    }

    @Test
    public void testExplicitAllowOnItem() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));
        stubMetadata(item.getName(), ItemPermission.READ_WRITE);

        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(item));
        assertEquals(item.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testExplicitDenyOnItem() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));
        stubMetadata(item.getName(), ItemPermission.NO_ACCESS);

        assertFalse(itemAccessResolver.isAccessible(item));
        assertEquals(ItemPermission.NO_ACCESS, itemAccessResolver.getPermission(item));
        assertEquals(item.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testInheritAllowFromParentGroup() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));
        item.addGroupName("ParentGroup");
        GroupItem parentGroup = new GroupItem("ParentGroup");
        when(itemRegistry.get("ParentGroup")).thenReturn(parentGroup);
        stubMetadata("ParentGroup", ItemPermission.READ_WRITE);

        assertTrue(itemAccessResolver.isAccessible(parentGroup));
        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(item));
        assertEquals(parentGroup.getName(), itemAccessResolver.getItemPermissionDetails(parentGroup).source());
        assertEquals(parentGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testInheritDenyFromParentGroup() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));
        item.addGroupName("ParentGroup");
        GroupItem parentGroup = new GroupItem("ParentGroup");
        when(itemRegistry.get("ParentGroup")).thenReturn(parentGroup);
        stubMetadata("ParentGroup", ItemPermission.NO_ACCESS);

        assertFalse(itemAccessResolver.isAccessible(parentGroup));
        assertFalse(itemAccessResolver.isAccessible(item));
        assertEquals(ItemPermission.NO_ACCESS, itemAccessResolver.getPermission(item));
        assertEquals(parentGroup.getName(), itemAccessResolver.getItemPermissionDetails(parentGroup).source());
        assertEquals(parentGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testMergingDenyHasPriorityOverAllow() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));

        item.addGroupName("DenyGroup");
        item.addGroupName("AllowGroup");

        GroupItem denyGroup = new GroupItem("DenyGroup");
        GroupItem allowGroup = new GroupItem("AllowGroup");

        lenient().when(itemRegistry.get("DenyGroup")).thenReturn(denyGroup);
        lenient().when(itemRegistry.get("AllowGroup")).thenReturn(allowGroup);

        stubMetadata("DenyGroup", ItemPermission.NO_ACCESS);
        stubMetadata("AllowGroup", ItemPermission.READ_WRITE);

        // Even though one group allows, the other denies, and no-access has priority.
        assertFalse(itemAccessResolver.isAccessible(item));
        assertEquals(ItemPermission.NO_ACCESS, itemAccessResolver.getPermission(item));
        assertEquals(denyGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testMergingReadOnlyPriority() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));

        item.addGroupName("ReadOnlyGroup");
        item.addGroupName("ReadWriteGroup");

        GroupItem readOnlyGroup = new GroupItem("ReadOnlyGroup");
        GroupItem readWriteGroup = new GroupItem("ReadWriteGroup");

        lenient().when(itemRegistry.get("ReadOnlyGroup")).thenReturn(readOnlyGroup);
        lenient().when(itemRegistry.get("ReadWriteGroup")).thenReturn(readWriteGroup);

        stubMetadata("ReadOnlyGroup", ItemPermission.READ_ONLY);
        stubMetadata("ReadWriteGroup", ItemPermission.READ_WRITE);

        // READ_ONLY has priority over READ_WRITE in same layer.
        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(item));
        assertEquals(readOnlyGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testMultiLevelInheritance() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));

        item.addGroupName("ParentGroup");
        GroupItem parentGroup = new GroupItem("ParentGroup");
        parentGroup.addGroupName("GrandparentGroup");
        GroupItem grandparentGroup = new GroupItem("GrandparentGroup");

        lenient().when(itemRegistry.get("ParentGroup")).thenReturn(parentGroup);
        lenient().when(itemRegistry.get("GrandparentGroup")).thenReturn(grandparentGroup);

        // Parent has no metadata, grandparent allows
        stubMetadata("GrandparentGroup", ItemPermission.READ_WRITE);

        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(grandparentGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testFallbackToSystemDefaultTrue() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(SYSTEM_DEFAULT_SOURCE, itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testFallbackToSystemDefaultFalse() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));

        assertFalse(itemAccessResolver.isAccessible(item));
        assertEquals(SYSTEM_DEFAULT_SOURCE, itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testCircularGroupMembership() {
        item.addGroupName("GroupA");
        GroupItem groupA = new GroupItem("GroupA");
        groupA.addGroupName("GroupB");
        GroupItem groupB = new GroupItem("GroupB");
        groupB.addGroupName("GroupA"); // Circular

        lenient().when(itemRegistry.get("GroupA")).thenReturn(groupA);
        lenient().when(itemRegistry.get("GroupB")).thenReturn(groupB);

        // No explicit allow/deny, should fallback to default
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));
        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(SYSTEM_DEFAULT_SOURCE, itemAccessResolver.getItemPermissionDetails(item).source());
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));
        assertFalse(itemAccessResolver.isAccessible(item));
        assertEquals(SYSTEM_DEFAULT_SOURCE, itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testGrandparentAllowParentDeny() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        item.addGroupName("ParentGroup");
        GroupItem parentGroup = new GroupItem("ParentGroup");
        parentGroup.addGroupName("GrandparentGroup");
        GroupItem grandparentGroup = new GroupItem("GrandparentGroup");

        lenient().when(itemRegistry.get("ParentGroup")).thenReturn(parentGroup);
        lenient().when(itemRegistry.get("GrandparentGroup")).thenReturn(grandparentGroup);

        stubMetadata("ParentGroup", ItemPermission.NO_ACCESS);
        stubMetadata("GrandparentGroup", ItemPermission.READ_WRITE);

        // Parent denies, which should have priority over grandparent allowing.
        assertFalse(itemAccessResolver.isAccessible(item));
        assertEquals(parentGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testGrandparentDenyParentAllow() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        item.addGroupName("ParentGroup");
        GroupItem parentGroup = new GroupItem("ParentGroup");
        parentGroup.addGroupName("GrandparentGroup");
        GroupItem grandparentGroup = new GroupItem("GrandparentGroup");

        lenient().when(itemRegistry.get("ParentGroup")).thenReturn(parentGroup);
        lenient().when(itemRegistry.get("GrandparentGroup")).thenReturn(grandparentGroup);

        stubMetadata("ParentGroup", ItemPermission.READ_WRITE);
        stubMetadata("GrandparentGroup", ItemPermission.NO_ACCESS);

        // Parent allows, which should have priority over grandparent denying.
        assertTrue(itemAccessResolver.isAccessible(item));
        assertEquals(parentGroup.getName(), itemAccessResolver.getItemPermissionDetails(item).source());
    }

    @Test
    public void testGroupWithWritableMembersIsWritable() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        GroupItem group = new GroupItem("Group");
        group.addMember(item);
        group.addMember(new SwitchItem("OtherItem"));
        lenient().when(itemRegistry.get("Group")).thenReturn(group);

        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(group));
        assertEquals(SYSTEM_DEFAULT_SOURCE, itemAccessResolver.getItemPermissionDetails(group).source());
    }

    @Test
    public void testGroupWithNoAccessMemberIsReadOnly() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        GroupItem group = new GroupItem("Group");
        SwitchItem deniedItem = new SwitchItem("DeniedItem");
        group.addMember(item);
        group.addMember(deniedItem);
        lenient().when(itemRegistry.get("Group")).thenReturn(group);
        stubMetadata("DeniedItem", ItemPermission.NO_ACCESS);

        // A command sent to the group would be forwarded to the denied member, so the group must not be writable.
        assertTrue(itemAccessResolver.isAccessible(group));
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(group));
        assertEquals(deniedItem.getName(), itemAccessResolver.getItemPermissionDetails(group).source());
        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(item));
        assertEquals(ItemPermission.NO_ACCESS, itemAccessResolver.getPermission(deniedItem));
    }

    @Test
    public void testIsAccessibleDoesNotResolveGroupMembers() {
        GroupItem group = spy(new GroupItem("Group"));
        group.addMember(item);
        lenient().when(itemRegistry.get("Group")).thenReturn(group);

        assertTrue(itemAccessResolver.isAccessible(group));
        verify(group, never()).getMembers();

        stubMetadata("Group", ItemPermission.NO_ACCESS);
        assertFalse(itemAccessResolver.isAccessible(group));
        assertFalse(itemAccessResolver.isAccessible(item));
    }

    @Test
    public void testGroupWithExplicitReadWriteAndReadOnlyMemberIsReadOnly() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.NO_ACCESS.name()));

        GroupItem group = new GroupItem("Group");
        SwitchItem readOnlyItem = new SwitchItem("ReadOnlyItem");
        group.addMember(item);
        group.addMember(readOnlyItem);
        lenient().when(itemRegistry.get("Group")).thenReturn(group);
        stubMetadata("Group", ItemPermission.READ_WRITE);
        stubMetadata("ReadOnlyItem", ItemPermission.READ_ONLY);

        // The restriction of the member has priority over the explicit configuration of the group.
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(group));
        assertEquals(readOnlyItem.getName(), itemAccessResolver.getItemPermissionDetails(group).source());
        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(item));
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(readOnlyItem));
    }

    @Test
    public void testGroupWithReadOnlyNestedMemberIsReadOnly() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        GroupItem outerGroup = new GroupItem("OuterGroup");
        GroupItem innerGroup = new GroupItem("InnerGroup");
        outerGroup.addMember(innerGroup);
        innerGroup.addMember(item);
        lenient().when(itemRegistry.get("OuterGroup")).thenReturn(outerGroup);
        lenient().when(itemRegistry.get("InnerGroup")).thenReturn(innerGroup);
        stubMetadata(item.getName(), ItemPermission.READ_ONLY);

        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(innerGroup));
        assertEquals(item.getName(), itemAccessResolver.getItemPermissionDetails(innerGroup).source());
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(outerGroup));
        assertEquals(item.getName(), itemAccessResolver.getItemPermissionDetails(outerGroup).source());
    }

    @Test
    public void testGroupWithMemberDeniedByOtherGroupIsReadOnly() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        GroupItem group = new GroupItem("Group");
        GroupItem denyGroup = new GroupItem("DenyGroup");
        group.addMember(item);
        denyGroup.addMember(item);
        lenient().when(itemRegistry.get("Group")).thenReturn(group);
        lenient().when(itemRegistry.get("DenyGroup")).thenReturn(denyGroup);
        stubMetadata("DenyGroup", ItemPermission.NO_ACCESS);

        // The member inherits the restriction from its other parent group.
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(group));
        assertEquals(denyGroup.getName(), itemAccessResolver.getItemPermissionDetails(group).source());
    }

    @Test
    public void testCircularGroupMembershipOfMembers() {
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));

        GroupItem groupA = new GroupItem("GroupA");
        GroupItem groupB = new GroupItem("GroupB");
        groupA.addMember(groupB);
        groupB.addMember(groupA); // Circular
        groupB.addMember(item);
        lenient().when(itemRegistry.get("GroupA")).thenReturn(groupA);
        lenient().when(itemRegistry.get("GroupB")).thenReturn(groupB);

        assertEquals(ItemPermission.READ_WRITE, itemAccessResolver.getPermission(groupA));
        assertEquals(SYSTEM_DEFAULT_SOURCE, itemAccessResolver.getItemPermissionDetails(groupA).source());

        stubMetadata(item.getName(), ItemPermission.NO_ACCESS);
        itemAccessResolver.modified(
                Map.of(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION, ItemPermission.READ_WRITE.name()));
        assertEquals(ItemPermission.READ_ONLY, itemAccessResolver.getPermission(groupA));
        assertEquals(item.getName(), itemAccessResolver.getItemPermissionDetails(groupA).source());
    }

    @Test
    public void testBulkResolutionEqualsResolutionPerItem() {
        GroupItem home = new GroupItem("gHome");
        GroupItem floor = new GroupItem("gFloor");
        GroupItem kitchen = new GroupItem("gKitchen");
        GroupItem fridge = new GroupItem("gFridge");
        GroupItem garage = new GroupItem("gGarage");
        GroupItem lights = new GroupItem("gLights");
        GroupItem loop = new GroupItem("gLoop");
        GroupItem loopInner = new GroupItem("gLoopInner");
        SwitchItem fridgeTemperature = new SwitchItem("FridgeTemperature");
        SwitchItem fridgePower = new SwitchItem("FridgePower");
        SwitchItem kitchenLight = new SwitchItem("KitchenLight");
        SwitchItem garageLight = new SwitchItem("GarageLight");
        SwitchItem garageDoor = new SwitchItem("GarageDoor");
        SwitchItem loopDenied = new SwitchItem("LoopDenied");
        SwitchItem orphan = new SwitchItem("Orphan");
        home.addMember(floor);
        home.addMember(garage);
        floor.addMember(kitchen);
        kitchen.addMember(fridge);
        kitchen.addMember(kitchenLight);
        fridge.addMember(fridgeTemperature);
        fridge.addMember(fridgePower);
        garage.addMember(garageDoor);
        garage.addMember(garageLight);
        lights.addMember(kitchenLight);
        lights.addMember(garageLight);
        // circular: resolving gLoop resolves gLoopInner while gLoop is still being resolved
        loop.addMember(loopInner);
        loop.addMember(loopDenied);
        loopInner.addMember(loop);
        orphan.addGroupName("MissingGroup");
        List<Item> items = List.of(home, floor, kitchen, fridge, garage, lights, loop, loopInner, fridgeTemperature,
                fridgePower, kitchenLight, garageLight, garageDoor, loopDenied, orphan);
        Map<String, Item> itemsByName = new HashMap<>();
        items.forEach(i -> itemsByName.put(i.getName(), i));
        lenient().when(itemRegistry.get(anyString())).thenAnswer(i -> itemsByName.get(i.getArgument(0)));
        stubMetadata("gHome", ItemPermission.READ_WRITE);
        stubMetadata("gGarage", ItemPermission.NO_ACCESS);
        stubMetadata("gLights", ItemPermission.READ_ONLY);
        stubMetadata("FridgeTemperature", ItemPermission.READ_ONLY);
        stubMetadata("LoopDenied", ItemPermission.NO_ACCESS);

        for (List<Item> order : List.of(items, items.reversed())) {
            ItemPermissionResolverImpl.Resolution resolution = itemAccessResolver.new Resolution();
            for (Item i : order) {
                assertEquals(itemAccessResolver.getItemPermissionDetails(i), resolution.getItemPermissionDetails(i),
                        i.getName());
            }
            assertEquals(order.stream().filter(itemAccessResolver::isAccessible).toList(),
                    itemAccessResolver.getAccessibleItems(order));
        }

        assertEquals(new ItemPermissionDetails(ItemPermission.READ_ONLY, "FridgeTemperature"),
                itemAccessResolver.getItemPermissionDetails(home));
        assertEquals(new ItemPermissionDetails(ItemPermission.READ_ONLY, "gLights"),
                itemAccessResolver.getItemPermissionDetails(kitchenLight));
        assertEquals(new ItemPermissionDetails(ItemPermission.NO_ACCESS, "gGarage"),
                itemAccessResolver.getItemPermissionDetails(garageLight));
        assertEquals(new ItemPermissionDetails(ItemPermission.READ_ONLY, "LoopDenied"),
                itemAccessResolver.getItemPermissionDetails(loop));
        assertEquals(new ItemPermissionDetails(ItemPermission.READ_ONLY, "LoopDenied"),
                itemAccessResolver.getItemPermissionDetails(loopInner));
        assertEquals(new ItemPermissionDetails(ItemPermission.READ_WRITE, SYSTEM_DEFAULT_SOURCE),
                itemAccessResolver.getItemPermissionDetails(orphan));
        assertEquals(List.of(home, floor, kitchen, fridge, lights, loop, loopInner, fridgeTemperature, fridgePower,
                kitchenLight, orphan), itemAccessResolver.getAccessibleItems(items));
    }

    @Test
    public void testBulkResolutionRespectsGroupMembershipAddedWithoutRegistryEvent() {
        GroupItem group = new GroupItem("Group");
        GroupItem denyGroup = new GroupItem("DenyGroup");
        SwitchItem otherItem = new SwitchItem("OtherItem");
        group.addMember(otherItem);
        lenient().when(itemRegistry.get("Group")).thenReturn(group);
        lenient().when(itemRegistry.get("DenyGroup")).thenReturn(denyGroup);
        stubMetadata("DenyGroup", ItemPermission.NO_ACCESS);
        List<Item> items = List.of(group, denyGroup, item, otherItem);

        assertEquals(List.of(group, item, otherItem), itemAccessResolver.getAccessibleItems(items));

        // adds the group name to the Items without the ItemRegistry notifying its listeners
        denyGroup.addMember(item);
        denyGroup.addMember(otherItem);

        assertEquals(List.of(group), itemAccessResolver.getAccessibleItems(items));
        assertEquals(new ItemPermissionDetails(ItemPermission.READ_ONLY, "DenyGroup"),
                itemAccessResolver.getItemPermissionDetails(group));
    }

    private void stubMetadata(String itemName, ItemPermission permission) {
        MetadataKey key = new MetadataKey(VOICE_SYSTEM_NAMESPACE, itemName);
        Map<String, Object> config = new HashMap<>();
        config.put(PERMISSION_PROPERTY, permission.name());
        Metadata metadata = new Metadata(key, "", config);
        lenient().when(metadataRegistry.get(key)).thenReturn(metadata);
    }
}
