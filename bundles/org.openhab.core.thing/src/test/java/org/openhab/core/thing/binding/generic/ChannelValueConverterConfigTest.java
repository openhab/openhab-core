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
package org.openhab.core.thing.binding.generic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;

/**
 * The {@link ChannelValueConverterConfigTest} contains tests for the {@link ChannelValueConverterConfig}
 *
 * @author Duc Nguyen Tien - Initial contribution
 */
@NonNullByDefault
public class ChannelValueConverterConfigTest {

    @Test
    public void openClosedValuesAreMappedToStates() {
        ChannelValueConverterConfig config = new ChannelValueConverterConfig();
        config.openValue = "o";
        config.closedValue = "c";
        config.onValue = "on";

        assertEquals(OpenClosedType.OPEN, config.fixedValueToState("o"));
        assertEquals(OpenClosedType.CLOSED, config.fixedValueToState("c"));
        assertEquals(OnOffType.ON, config.fixedValueToState("on"));
        assertEquals("on", config.commandToFixedValue(OnOffType.ON));
    }
}
