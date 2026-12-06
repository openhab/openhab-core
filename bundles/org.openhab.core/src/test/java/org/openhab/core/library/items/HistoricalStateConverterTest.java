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
package org.openhab.core.library.items;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.PlayPauseType;
import org.openhab.core.library.types.PointType;
import org.openhab.core.library.types.RawType;
import org.openhab.core.library.types.StringListType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.types.UpDownType;
import org.openhab.core.types.State;

@NonNullByDefault
class HistoricalStateConverterTest {
    @Test
    void acceptsAndRejectsStatesAcrossCoreItemTypes() {
        assertConversion(new CallItem("Call"), new StringListType("123", "456"));
        assertConversion(new ColorItem("Color"), OnOffType.ON);
        assertConversion(new ContactItem("Contact"), OpenClosedType.OPEN);
        assertConversion(new DateTimeItem("DateTime"), new DateTimeType(Instant.EPOCH));
        assertConversion(new DimmerItem("Dimmer"), OnOffType.ON);
        assertConversion(new ImageItem("Image"), new RawType(new byte[] { 1 }, "image/png"));
        assertConversion(new LocationItem("Location"), new PointType("23,42"));
        assertConversion(new NumberItem("Number"), new DecimalType(50));
        assertConversion(new PlayerItem("Player"), PlayPauseType.PLAY);
        assertConversion(new RollershutterItem("Shutter"), UpDownType.DOWN);
        assertConversion(new StringItem("String"), new StringType("text"));
        assertConversion(new SwitchItem("Switch"), OnOffType.ON);
    }

    private static void assertConversion(Item item, State input) {
        State originalState = item.getState();
        State converted = HistoricalStateConverter.convert(item, input);
        assertNotNull(converted, item.getName());
        assertEquals(converted, HistoricalStateConverter.convert(item, converted), item.getName());
        State rejected = item instanceof ImageItem ? OnOffType.ON : new RawType(new byte[] { 2 }, "image/png");
        assertNull(HistoricalStateConverter.convert(item, rejected), item.getName());
        assertEquals(originalState, item.getState(), item.getName());
    }

    @Test
    void typedGroupUsesBaseItemRulesWithoutUpdatingEitherItem() {
        DimmerItem baseItem = new DimmerItem("Base");
        GroupItem group = new GroupItem("Group", baseItem);
        group.setState(PercentType.ZERO);

        assertEquals(PercentType.HUNDRED, HistoricalStateConverter.convert(group, OnOffType.ON));
        assertNull(HistoricalStateConverter.convert(group, new DecimalType(50)));
        assertEquals(PercentType.ZERO, group.getState());
        assertEquals(PercentType.ZERO, baseItem.getState());
    }

    @Test
    void untypedGroupKeepsTheSuppliedState() {
        GroupItem group = new GroupItem("Group");
        DecimalType state = new DecimalType(50);
        assertEquals(state, HistoricalStateConverter.convert(group, state));
    }
}
