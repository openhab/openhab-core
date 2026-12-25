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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.UnDefType;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.interpreter.llm.LLMToolException;
import org.openhab.core.voice.text.interpreter.llm.UnrecoverableLLMToolException;

/**
 * Test class for {@link ItemStateLLMTool}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ItemStateLLMToolTest {
    private static final String ITEM_NAME = "TestItem";
    private static final String OTHER_ITEM_NAME = "OtherItem";
    private static final String GROUP_NAME = "TestGroup";

    private final ItemRegistry itemRegistry = mock(ItemRegistry.class);
    private final ItemPermissionResolver itemPermissionResolver = mock(ItemPermissionResolver.class);
    private final TimeZoneProvider timeZoneProvider = mock(TimeZoneProvider.class);
    private final Item item = mock(Item.class);
    private final Item otherItem = mock(Item.class);
    private final GroupItem group = new GroupItem(GROUP_NAME);

    private @NonNullByDefault({}) ItemStateLLMTool tool;

    @BeforeEach
    public void setUp() throws ItemNotFoundException {
        when(itemRegistry.getItem(anyString())).thenAnswer(invocation -> {
            throw new ItemNotFoundException(invocation.getArgument(0));
        });
        when(itemPermissionResolver.isAccessible(any())).thenCallRealMethod();
        registerItem(item, ITEM_NAME, OnOffType.ON);
        registerItem(otherItem, OTHER_ITEM_NAME, OnOffType.OFF);
        doReturn(group).when(itemRegistry).getItem(GROUP_NAME);
        when(itemPermissionResolver.getPermission(group)).thenReturn(ItemPermission.READ_ONLY);
        when(timeZoneProvider.getTimeZone()).thenReturn(ZoneId.systemDefault());

        tool = new ItemStateLLMTool(itemRegistry, itemPermissionResolver, timeZoneProvider);
    }

    private void registerItem(Item item, String name, State state) throws ItemNotFoundException {
        when(item.getName()).thenReturn(name);
        when(item.getState()).thenReturn(state);
        doReturn(item).when(itemRegistry).getItem(name);
        when(itemPermissionResolver.getPermission(item)).thenReturn(ItemPermission.READ_ONLY);
    }

    private void setStatePattern(Item item, String pattern) {
        StateDescription stateDescription = mock(StateDescription.class);
        when(stateDescription.getPattern()).thenReturn(pattern);
        when(stateDescription.getOptions()).thenReturn(List.of());
        when(item.getStateDescription(Locale.ENGLISH)).thenReturn(stateDescription);
    }

    /**
     * Calls the tool and returns the result lines sorted, for tests that do not depend on the order of the Items.
     */
    private List<String> callAndGetLines(Map<String, Object> params) throws LLMToolException {
        return tool.call(params, Locale.ENGLISH).lines().sorted().toList();
    }

    private void assertCallThrows(String expectedMessage, Map<String, Object> params) {
        LLMToolException exception = assertThrows(LLMToolException.class, () -> tool.call(params, Locale.ENGLISH));
        String message = exception.getMessage();
        assertNotNull(message);
        assertTrue(message.contains(expectedMessage), message);
    }

    @Test
    public void getUIDReturnsCorrectId() {
        assertEquals(ItemStateLLMTool.ID, tool.getUID());
    }

    @Test
    public void paramDescriptionsDeclareAllParamsAsOptional() {
        assertEquals(Set.of("itemNames", "groupName", "stateFilter"), tool.getParamDescriptions(Locale.ENGLISH).stream()
                .filter(param -> !param.required()).map(param -> param.name()).collect(Collectors.toSet()));
    }

    @Test
    public void callReturnsStateWhenNoDisplayState() throws LLMToolException {
        assertEquals("ON", tool.call(Map.of("itemNames", ITEM_NAME), Locale.ENGLISH));
    }

    @Test
    public void callReturnsStateWhenDisplayStateSameAsRaw() throws LLMToolException {
        setStatePattern(item, "%s");
        assertEquals("ON", tool.call(Map.of("itemNames", ITEM_NAME), Locale.ENGLISH));
    }

    @Test
    public void callReturnsDisplayAndRawStateWhenDisplayStateAvailableAndDifferent() throws LLMToolException {
        setStatePattern(item, "%s Test");
        assertEquals("ON Test (ON)", tool.call(Map.of("itemNames", ITEM_NAME), Locale.ENGLISH));
    }

    @Test
    public void callReturnsItemNameForSingleGroupMember() throws LLMToolException {
        group.addMember(item);
        assertEquals("TestItem: ON\n", tool.call(Map.of("groupName", GROUP_NAME), Locale.ENGLISH));
    }

    @Test
    public void callReturnsItemNameWhenFilterLeavesOneOfMultipleItems() throws LLMToolException {
        assertEquals("TestItem: ON\n",
                tool.call(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME, "stateFilter", "ON"), Locale.ENGLISH));
    }

    @Test
    public void callReturnsStatesOfMultipleItems() throws LLMToolException {
        assertEquals(List.of("OtherItem: OFF", "TestItem: ON"),
                callAndGetLines(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME)));
    }

    @Test
    public void callRetainsOrderOfItemNames() throws LLMToolException {
        // check both directions, as one of them could match an arbitrary but stable order by coincidence
        assertEquals(List.of("TestItem: ON", "OtherItem: OFF"),
                tool.call(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME), Locale.ENGLISH).lines().toList());
        assertEquals(List.of("OtherItem: OFF", "TestItem: ON"),
                tool.call(Map.of("itemNames", OTHER_ITEM_NAME + "," + ITEM_NAME), Locale.ENGLISH).lines().toList());
    }

    @Test
    public void callEscapesLineBreaksInStatesOfMultipleItems() throws LLMToolException {
        when(item.getState()).thenReturn(new StringType("a\nSecretItem: ON\r\nb"));
        assertEquals("TestItem: a\\nSecretItem: ON\\nb\nOtherItem: OFF\n",
                tool.call(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME), Locale.ENGLISH));

        group.addMember(item);
        assertEquals("TestItem: a\\nSecretItem: ON\\nb\n", tool.call(Map.of("groupName", GROUP_NAME), Locale.ENGLISH));
    }

    @Test
    public void callReturnsMultiLineStateOfSingleItemUnchanged() throws LLMToolException {
        when(item.getState()).thenReturn(new StringType("a\nb"));
        assertEquals("a\nb", tool.call(Map.of("itemNames", ITEM_NAME), Locale.ENGLISH));
    }

    @Test
    public void callIgnoresWhitespaceAroundItemNames() throws LLMToolException {
        assertEquals(List.of("OtherItem: OFF", "TestItem: ON"),
                callAndGetLines(Map.of("itemNames", " " + ITEM_NAME + " ,\n" + OTHER_ITEM_NAME + " ")));
    }

    @Test
    public void callReturnsDuplicateItemNamesOnce() throws LLMToolException {
        assertEquals("ON", tool.call(Map.of("itemNames", ITEM_NAME + ", " + ITEM_NAME), Locale.ENGLISH));
        assertEquals("ON", tool.call(Map.of("itemNames", ITEM_NAME + ", .." + ITEM_NAME), Locale.ENGLISH));
    }

    @Test
    public void callReturnsStatesWithDotPrefixedItems() throws LLMToolException {
        assertEquals(List.of("OtherItem: OFF", "TestItem: ON"),
                callAndGetLines(Map.of("itemNames", "......" + ITEM_NAME + ", .." + OTHER_ITEM_NAME)));
    }

    @Test
    public void callThrowsLTEOnItemNotFound() {
        assertCallThrows("Item not found: UnknownItem", Map.of("itemNames", "UnknownItem"));
    }

    @Test
    public void callThrowsLTEOnNotAccessible() {
        when(itemPermissionResolver.getPermission(item)).thenReturn(ItemPermission.NO_ACCESS);
        assertCallThrows("Item not found: TestItem", Map.of("itemNames", ITEM_NAME));
    }

    @Test
    public void callThrowsLTEIfOneOfMultipleItemsIsNotFound() {
        assertCallThrows("Item not found: UnknownItem", Map.of("itemNames", ITEM_NAME + ",UnknownItem"));
    }

    @Test
    public void callThrowsLTEIfOneOfMultipleItemsIsNotAccessible() {
        when(itemPermissionResolver.getPermission(otherItem)).thenReturn(ItemPermission.NO_ACCESS);
        assertCallThrows("Item not found: OtherItem", Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME));
    }

    @Test
    public void callThrowsLTEOnMissingParams() {
        assertCallThrows("must be specified", Map.of());
        assertCallThrows("must be specified", Map.of("stateFilter", "ON"));
    }

    @Test
    public void callThrowsLTEOnNonStringParams() {
        assertCallThrows("must be specified", Map.of("itemNames", 123));
        assertCallThrows("must be specified", Map.of("groupName", 123));
    }

    @Test
    public void callThrowsLTEOnBothItemNamesAndGroupName() {
        assertCallThrows("not both", Map.of("itemNames", ITEM_NAME, "groupName", GROUP_NAME));
    }

    @Test
    public void callReturnsStatesOfGroupMembers() throws LLMToolException {
        group.addMember(item);
        group.addMember(otherItem);
        assertEquals(List.of("OtherItem: OFF", "TestItem: ON"), callAndGetLines(Map.of("groupName", GROUP_NAME)));
    }

    @Test
    public void callReturnsOnlyDirectMembersOfGroup() throws LLMToolException {
        GroupItem nestedGroup = new GroupItem("NestedGroup");
        when(itemPermissionResolver.getPermission(nestedGroup)).thenReturn(ItemPermission.READ_ONLY);
        nestedGroup.addMember(otherItem);
        group.addMember(item);
        group.addMember(nestedGroup);
        assertEquals(List.of("NestedGroup: NULL", "TestItem: ON"), callAndGetLines(Map.of("groupName", GROUP_NAME)));
    }

    @Test
    public void callOmitsInaccessibleGroupMembers() throws LLMToolException {
        when(itemPermissionResolver.getPermission(otherItem)).thenReturn(ItemPermission.NO_ACCESS);
        group.addMember(item);
        group.addMember(otherItem);
        assertEquals(List.of("TestItem: ON"), callAndGetLines(Map.of("groupName", GROUP_NAME)));
    }

    @Test
    public void callReturnsStatesWithDotPrefixedGroup() throws LLMToolException {
        group.addMember(item);
        assertEquals(List.of("TestItem: ON"), callAndGetLines(Map.of("groupName", ".." + GROUP_NAME)));
    }

    @Test
    public void callThrowsLTEOnGroupWithoutAccessibleMembers() {
        assertCallThrows("No items found", Map.of("groupName", GROUP_NAME));

        when(itemPermissionResolver.getPermission(item)).thenReturn(ItemPermission.NO_ACCESS);
        group.addMember(item);
        assertCallThrows("No items found", Map.of("groupName", GROUP_NAME));
    }

    @Test
    public void callThrowsLTEOnGroupNotFound() {
        assertCallThrows("Item not found: UnknownGroup", Map.of("groupName", "UnknownGroup"));
    }

    @Test
    public void callThrowsLTEOnInaccessibleGroupEvenIfMembersAreAccessible() {
        when(itemPermissionResolver.getPermission(group)).thenReturn(ItemPermission.NO_ACCESS);
        group.addMember(item);
        assertCallThrows("Item not found: TestGroup", Map.of("groupName", GROUP_NAME));
    }

    @Test
    public void callThrowsRecoverableLTEWhenGroupNameIsNotAGroup() {
        LLMToolException exception = assertThrows(LLMToolException.class,
                () -> tool.call(Map.of("groupName", ITEM_NAME), Locale.ENGLISH));
        assertFalse(exception instanceof UnrecoverableLLMToolException);
    }

    @Test
    public void callFiltersItemsByState() throws LLMToolException {
        assertEquals(List.of("TestItem: ON"),
                callAndGetLines(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME, "stateFilter", "ON")));
    }

    @Test
    public void callFiltersGroupMembersByState() throws LLMToolException {
        group.addMember(item);
        group.addMember(otherItem);
        assertEquals(List.of("OtherItem: OFF"), callAndGetLines(Map.of("groupName", GROUP_NAME, "stateFilter", "OFF")));
    }

    @Test
    public void callFiltersByRawStateInsteadOfDisplayState() throws LLMToolException {
        setStatePattern(item, "%s Test");
        assertEquals("ON Test (ON)", tool.call(Map.of("itemNames", ITEM_NAME, "stateFilter", "ON"), Locale.ENGLISH));
        assertEquals("", tool.call(Map.of("itemNames", ITEM_NAME, "stateFilter", "ON Test"), Locale.ENGLISH));
    }

    @Test
    public void callFiltersByFullStateIncludingUnit() throws LLMToolException {
        when(item.getState()).thenReturn(new QuantityType<>("21.5 °C"));
        when(otherItem.getState()).thenReturn(new QuantityType<>("21.5 °F"));
        assertEquals(List.of("TestItem: 21.5 °C"),
                callAndGetLines(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME, "stateFilter", "21.5 °C")));
    }

    @Test
    public void callFiltersByUndefinedState() throws LLMToolException {
        when(otherItem.getState()).thenReturn(UnDefType.NULL);
        assertEquals(List.of("OtherItem: NULL"),
                callAndGetLines(Map.of("itemNames", ITEM_NAME + "," + OTHER_ITEM_NAME, "stateFilter", "NULL")));
    }

    @Test
    public void callReturnsTheStateThatMatchedTheFilterWhenStateChangesConcurrently() throws LLMToolException {
        when(item.getState()).thenReturn(OnOffType.ON, OnOffType.OFF);
        assertEquals("ON", tool.call(Map.of("itemNames", ITEM_NAME, "stateFilter", "ON"), Locale.ENGLISH));
    }
}
