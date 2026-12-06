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
import static org.junit.jupiter.api.Assertions.assertNull;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.HSBType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.UpDownType;
import org.openhab.core.types.State;

/**
 *
 * @author Hans Hazelius - Initial contribution
 * @author Stefan Triller - Tests for type conversions
 */
@NonNullByDefault
public class RollershutterItemTest {

    @Test
    public void setStateStateDownReturnPercent100() {
        RollershutterItem sut = new RollershutterItem("Test");
        State state = UpDownType.DOWN;
        sut.setState(state);
        assertEquals(PercentType.HUNDRED, sut.getState());
    }

    @Test
    public void setStateStateUpReturnPercent0() {
        RollershutterItem sut = new RollershutterItem("Test");
        State state = UpDownType.UP;
        sut.setState(state);
        assertEquals(PercentType.ZERO, sut.getState());
    }

    @Test
    public void setStateStatePercent50ReturnPercent50() {
        RollershutterItem sut = new RollershutterItem("Test");
        State state = new PercentType(50);
        sut.setState(state);
        assertEquals(state, sut.getState());
    }

    @Test
    public void setStateStateHSB50ReturnPercent50() {
        // HSB supported because it is a sub-type of PercentType
        RollershutterItem sut = new RollershutterItem("Test");
        State state = new HSBType("5,23,42");
        sut.setState(state);
        assertEquals(new PercentType(42), sut.getState());
    }

    @Test
    public void setStateStateUndef() {
        RollershutterItem sut = new RollershutterItem("Test");
        StateUtil.testUndefStates(sut);
    }

    @Test
    public void testAcceptedStates() {
        RollershutterItem item = new RollershutterItem("testItem");
        StateUtil.testAcceptedStates(item);
    }

    @Test
    public void convertsOnlyAcceptedRollershutterStates() {
        RollershutterItem item = new RollershutterItem("Test");
        item.setState(PercentType.ZERO);
        assertEquals(PercentType.HUNDRED, item.convertRollershutterState(UpDownType.DOWN));
        assertEquals(PercentType.ZERO, item.convertRollershutterState(UpDownType.UP));
        assertNull(item.convertRollershutterState(new DecimalType(50)));
        assertEquals(PercentType.ZERO, item.getState());
    }
}
