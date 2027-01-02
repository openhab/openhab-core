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
package org.openhab.core.io.rest.core.item;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.i18n.UnitProvider;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.openhab.core.service.StateDescriptionService;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.transform.TransformationException;
import org.openhab.core.transform.TransformationHelper;
import org.openhab.core.transform.TransformationService;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateDescriptionFragmentBuilder;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/**
 * @author Kai Kreuzer - Initial contribution
 * @author Dan Cunningham - Tests for leaving out transformation patterns
 */
@NonNullByDefault
public class EnrichedItemDTOMapperTest extends JavaTest {

    private static final String INLINE_SCRIPT_PATTERN = "JS(|'pk-secret' + input):%s";

    @BeforeEach
    public void setup() {
        setupInterceptedLogger(EnrichedItemDTOMapper.class, LogLevel.DEBUG);
    }

    @Test
    public void testFiltering() {
        CoreItemFactory itemFactory = new CoreItemFactory(mock(UnitProvider.class));

        GroupItem group = new GroupItem("TestGroup");
        GroupItem subGroup = new GroupItem("TestSubGroup");
        GenericItem switchItem = itemFactory.createItem(CoreItemFactory.SWITCH, "TestSwitch");
        GenericItem numberItem = itemFactory.createItem(CoreItemFactory.NUMBER, "TestNumber");
        GenericItem stringItem = itemFactory.createItem(CoreItemFactory.STRING, "TestString");

        if (switchItem != null && numberItem != null && stringItem != null) {
            group.addMember(subGroup);
            group.addMember(switchItem);
            group.addMember(numberItem);
            subGroup.addMember(stringItem);
        }

        EnrichedGroupItemDTO dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, false, null, null, null,
                null);
        assertThat(dto.members.length, is(0));

        dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true, null, null, null, null);
        assertThat(dto.members.length, is(3));
        assertThat(((EnrichedGroupItemDTO) dto.members[0]).members.length, is(1));

        dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true,
                i -> CoreItemFactory.NUMBER.equals(i.getType()), null, null, null);
        assertThat(dto.members.length, is(1));

        dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true,
                i -> CoreItemFactory.NUMBER.equals(i.getType()) || i instanceof GroupItem, null, null, null);
        assertThat(dto.members.length, is(2));
        assertThat(((EnrichedGroupItemDTO) dto.members[0]).members.length, is(0));

        dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true,
                i -> CoreItemFactory.NUMBER.equals(i.getType()) || i instanceof GroupItem, null, null, null);
        assertThat(dto.members.length, is(2));
        assertThat(((EnrichedGroupItemDTO) dto.members[0]).members.length, is(0));

        dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true,
                i -> CoreItemFactory.NUMBER.equals(i.getType()) || i.getType().equals(CoreItemFactory.STRING)
                        || i instanceof GroupItem,
                null, null, null);
        assertThat(dto.members.length, is(2));
        assertThat(((EnrichedGroupItemDTO) dto.members[0]).members.length, is(1));
    }

    @Test
    public void testTransformationPatternIsOnlyKeptWhenAsked() {
        StringItem item = createItem("parcel", INLINE_SCRIPT_PATTERN);

        assertThat(getPattern(EnrichedItemDTOMapper.map(item, false, null, null, null, null)), is("%s"));
        assertThat(getPattern(EnrichedItemDTOMapper.map(item, false, null, null, null, null, false)), is("%s"));
        assertThat(getPattern(EnrichedItemDTOMapper.map(item, false, null, null, null, null, true)),
                is(INLINE_SCRIPT_PATTERN));

        // A pattern that ends with a line break still runs as a transformation, so it is cut too.
        StringItem itemWithLineBreak = createItem("parcel2", INLINE_SCRIPT_PATTERN + "\n");
        assertThat(getPattern(EnrichedItemDTOMapper.map(itemWithLineBreak, false, null, null, null, null)), is("%s"));

        StringItem itemWithUnit = createItem("parcel3", "JS(|input * 'pk-secret'.length):%.1f kg");
        assertThat(getPattern(EnrichedItemDTOMapper.map(itemWithUnit, false, null, null, null, null)), is("%.1f kg"));

        // The match is on the second line, so the first line can be part of a script.
        StringItem itemWithScriptOnTwoLines = createItem("parcel4",
                "JS(|var token='pk-secret';\ninput > 0?send(input):fail(token)\n):%s");
        assertThat(getPattern(EnrichedItemDTOMapper.map(itemWithScriptOnTwoLines, false, null, null, null, null)),
                is(""));

        StringItem itemWithFormat = createItem("weight", "%.1f kg");
        assertThat(getPattern(EnrichedItemDTOMapper.map(itemWithFormat, false, null, null, null, null)), is("%.1f kg"));
    }

    @Test
    public void testTransformationPatternOfGroupMembers() {
        GroupItem group = new GroupItem("parcels");
        group.addMember(createItem("parcel", INLINE_SCRIPT_PATTERN));

        EnrichedGroupItemDTO dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true, null, null, null, null,
                false);
        assertThat(getPattern(dto.members[0]), is("%s"));

        dto = (EnrichedGroupItemDTO) EnrichedItemDTOMapper.map(group, true, null, null, null, null, true);
        assertThat(getPattern(dto.members[0]), is(INLINE_SCRIPT_PATTERN));
    }

    @Test
    public void testTransformedStateIsLeftOutWhenItsFormatExceedsTheLimits() throws TransformationException {
        BundleContext bundleContext = mock(BundleContext.class);
        TransformationService transformationService = mock(TransformationService.class);
        when(transformationService.transform(anyString(), anyString()))
                .thenAnswer(invocation -> "mapped " + invocation.getArgument(1));
        @SuppressWarnings("unchecked")
        ServiceReference<TransformationService> serviceReference = mock(ServiceReference.class);
        when(serviceReference.getProperty(TransformationService.SERVICE_PROPERTY_NAME)).thenReturn("MAP");
        when(bundleContext.getService(serviceReference)).thenReturn(transformationService);
        TransformationHelper transformationHelper = new TransformationHelper(bundleContext);
        transformationHelper.setTransformationService(serviceReference);
        try {
            StringItem item = createItem("parcel", "MAP(x.map):%3s");
            item.setState(new StringType("x"));
            assertThat(EnrichedItemDTOMapper.map(item, false, null, null, null, null).transformedState,
                    is("mapped   x"));

            StringItem itemWithHugeWidth = createItem("parcel2", "MAP(x.map):%101s");
            itemWithHugeWidth.setState(new StringType("x"));
            assertThat(EnrichedItemDTOMapper.map(itemWithHugeWidth, false, null, null, null, null).transformedState,
                    is(nullValue()));

            verify(transformationService).transform("x.map", "  x");
            verifyNoMoreInteractions(transformationService);
            assertLogMessage(EnrichedItemDTOMapper.class, LogLevel.WARN,
                    "Not transforming the state of item 'parcel2': its format pattern is longer or uses more conversions or a larger width or precision than supported");
        } finally {
            transformationHelper.deactivate();
        }
    }

    private static StringItem createItem(String name, String pattern) {
        StateDescriptionService stateDescriptionService = mock(StateDescriptionService.class);
        when(stateDescriptionService.getStateDescription(name, null))
                .thenReturn(StateDescriptionFragmentBuilder.create().withPattern(pattern).build().toStateDescription());
        StringItem item = new StringItem(name);
        item.setStateDescriptionService(stateDescriptionService);
        return item;
    }

    private static @Nullable String getPattern(EnrichedItemDTO dto) {
        StateDescription stateDescription = dto.stateDescription;
        return stateDescription == null ? null : stateDescription.getPattern();
    }

    @Test
    public void testDirectRecursiveMembershipDoesNotThrowStackOverflowException() {
        GroupItem groupItem1 = new GroupItem("group1");
        GroupItem groupItem2 = new GroupItem("group2");

        groupItem1.addMember(groupItem2);
        groupItem2.addMember(groupItem1);

        assertDoesNotThrow(() -> EnrichedItemDTOMapper.map(groupItem1, true, null, null, null, null));

        assertLogMessage(EnrichedItemDTOMapper.class, LogLevel.ERROR,
                "Recursive group membership found: group1 is a member of group2, but it is also one of its ancestors.");
    }

    @Test
    public void testIndirectRecursiveMembershipDoesNotThrowStackOverflowException() {
        GroupItem groupItem1 = new GroupItem("group1");
        GroupItem groupItem2 = new GroupItem("group2");
        GroupItem groupItem3 = new GroupItem("group3");

        groupItem1.addMember(groupItem2);
        groupItem2.addMember(groupItem3);
        groupItem3.addMember(groupItem1);

        assertDoesNotThrow(() -> EnrichedItemDTOMapper.map(groupItem1, true, null, null, null, null));

        assertLogMessage(EnrichedItemDTOMapper.class, LogLevel.ERROR,
                "Recursive group membership found: group1 is a member of group3, but it is also one of its ancestors.");
    }

    @Test
    public void testDuplicateMembershipOfPlainItemsDoesNotTriggerWarning() {
        GroupItem groupItem1 = new GroupItem("group1");
        GroupItem groupItem2 = new GroupItem("group2");
        NumberItem numberItem = new NumberItem("number");

        groupItem1.addMember(groupItem2);
        groupItem1.addMember(numberItem);
        groupItem2.addMember(numberItem);

        EnrichedItemDTOMapper.map(groupItem1, true, null, null, null, null);

        assertNoLogMessage(EnrichedItemDTOMapper.class);
    }

    @Test
    public void testDuplicateMembershipOfGroupItemsDoesNotTriggerWarning() {
        GroupItem groupItem1 = new GroupItem("group1");
        GroupItem groupItem2 = new GroupItem("group2");
        GroupItem groupItem3 = new GroupItem("group3");

        groupItem1.addMember(groupItem2);
        groupItem1.addMember(groupItem3);
        groupItem2.addMember(groupItem3);

        EnrichedItemDTOMapper.map(groupItem1, true, null, null, null, null);

        assertNoLogMessage(EnrichedItemDTOMapper.class);
    }
}
