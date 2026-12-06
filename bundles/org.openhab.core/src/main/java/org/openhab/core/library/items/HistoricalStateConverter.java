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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.types.State;

/** Converts historical states without updating the item or publishing events. */
@NonNullByDefault
public final class HistoricalStateConverter {
    private HistoricalStateConverter() {
    }

    /**
     * Returns the converted state, or {@code null} if the item cannot accept it.
     */
    public static @Nullable State convert(Item item, State state) {
        return switch (item) {
            case GroupItem group -> {
                Item baseItem = group.getBaseItem();
                yield baseItem == null ? state : convert(baseItem, state);
            }
            case ColorItem color -> color.convertColorState(state, null);
            case DimmerItem dimmer -> dimmer.convertDimmerState(state);
            case SwitchItem switchItem -> switchItem.convertSwitchState(state);
            case RollershutterItem shutter -> shutter.convertRollershutterState(state);
            case NumberItem number -> number.convertNumberState(state);
            case DateTimeItem dateTime -> dateTime.convertDateTimeState(state);
            default -> GenericItem.acceptsStateType(item.getAcceptedDataTypes(), state) ? state : null;
        };
    }
}
