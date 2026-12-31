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
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.UnDefType;

/**
 *
 * @author Simon Kaufmann - Initial contribution
 * @author Stefan Triller - test with on/off type
 * @author Michael Weger - tests for toAcceptedState
 */
@NonNullByDefault
public class ColorItemTest {

    @Test
    public void testSetStateWithHSBType() {
        ColorItem item = new ColorItem("test");
        item.setState(new HSBType(new DecimalType(75), new PercentType(75), new PercentType(75)));
        assertEquals(new HSBType(new DecimalType(75), new PercentType(75), new PercentType(75)), item.getState());
    }

    @Test
    public void testSetStateWithPercentType() {
        ColorItem item = new ColorItem("test");
        item.setState(new PercentType(50));
        assertEquals(new HSBType(new DecimalType(0), new PercentType(0), new PercentType(50)), item.getState());
    }

    @Test
    public void testSetStateWithOnOffType() {
        ColorItem item = new ColorItem("test");
        item.setState(OnOffType.ON);
        assertEquals(new HSBType("0,0,100"), item.getState());
        item.setState(OnOffType.OFF);
        assertEquals(new HSBType("0,0,0"), item.getState());
    }

    @Test
    public void testUndefType() {
        ColorItem item = new ColorItem("test");
        StateUtil.testUndefStates(item);
    }

    @Test
    public void testAcceptedStates() {
        ColorItem item = new ColorItem("test");
        StateUtil.testAcceptedStates(item);
    }

    @Test
    public void testUpdateStateWithPercentType() {
        ColorItem item = new ColorItem("test");
        item.setState(new HSBType(new DecimalType(75), new PercentType(75), new PercentType(75)));

        item.setState(new PercentType(50));
        assertEquals(new HSBType(new DecimalType(75), new PercentType(75), new PercentType(50)), item.getState());
    }

    @Test
    public void testToAcceptedStateConvertsToHSBType() {
        ColorItem item = new ColorItem("test");
        HSBType hsb = new HSBType(new DecimalType(75), new PercentType(75), new PercentType(75));

        assertEquals(hsb, item.toAcceptedState(hsb));
        assertEquals(new HSBType("0,0,100"), item.toAcceptedState(OnOffType.ON));
        assertEquals(new HSBType("0,0,0"), item.toAcceptedState(OnOffType.OFF));
        assertEquals(new HSBType("0,0,50"), item.toAcceptedState(new PercentType(50)));
        assertEquals(UnDefType.UNDEF, item.toAcceptedState(UnDefType.UNDEF));
    }

    @Test
    public void testToAcceptedStateIgnoresTheCurrentState() {
        ColorItem item = new ColorItem("test");
        item.setState(new HSBType(new DecimalType(75), new PercentType(75), new PercentType(75)));

        // setState keeps the current hue and saturation, toAcceptedState must not, as the state belongs to another
        // point in time
        assertEquals(new HSBType("0,0,50"), item.toAcceptedState(new PercentType(50)));
        assertEquals(new HSBType(new DecimalType(75), new PercentType(75), new PercentType(75)), item.getState());
    }

    @Test
    public void testToAcceptedStateRejectsNotAcceptedState() {
        ColorItem item = new ColorItem("test");

        assertNull(item.toAcceptedState(new DecimalType(50)));
        assertNull(item.toAcceptedState(new StringType("test")));
    }
}
