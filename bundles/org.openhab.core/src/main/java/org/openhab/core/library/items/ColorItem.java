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

import java.math.BigDecimal;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.HSBType;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.openhab.core.types.UnDefType;

/**
 * A ColorItem can be used for color values, e.g. for LED lights
 *
 * @author Kai Kreuzer - Initial contribution
 */
@NonNullByDefault
public class ColorItem extends DimmerItem {

    private static final List<Class<? extends State>> ACCEPTED_DATA_TYPES = List.of(HSBType.class, PercentType.class,
            OnOffType.class, UnDefType.class);
    private static final List<Class<? extends Command>> ACCEPTED_COMMAND_TYPES = List.of(HSBType.class,
            PercentType.class, OnOffType.class, IncreaseDecreaseType.class, RefreshType.class);

    public ColorItem(String name) {
        super(CoreItemFactory.COLOR, name);
    }

    /**
     * Send an HSBType command to the item.
     *
     * @param command the command to be sent
     */
    public void send(HSBType command) {
        internalSend(command, null);
    }

    /**
     * Send an HSBType command to the item.
     *
     * @param command the command to be sent
     * @param source the source of the command. See
     *            https://www.openhab.org/docs/developer/utils/events.html#the-core-events
     */
    public void send(HSBType command, @Nullable String source) {
        internalSend(command, source);
    }

    @Override
    public List<Class<? extends State>> getAcceptedDataTypes() {
        return ACCEPTED_DATA_TYPES;
    }

    @Override
    public List<Class<? extends Command>> getAcceptedCommandTypes() {
        return ACCEPTED_COMMAND_TYPES;
    }

    @Override
    public void setState(State state, @Nullable String source) {
        State convertedState = convertColorState(state, this.state instanceof HSBType color ? color : null);
        if (convertedState != null) {
            applyState(convertedState, source);
        } else {
            logSetTypeError(state);
        }
    }

    /**
     * Normalizes a historical color without borrowing hue or saturation from the live state.
     */
    @Override
    public @Nullable State normalizeState(State state) {
        return convertColorState(state, null);
    }

    /**
     * Normalizes a color update using the supplied color as context for brightness-only states.
     *
     * @since 5.3
     */
    public @Nullable State convertColorState(State state, @Nullable HSBType currentColor) {
        if (!isAcceptedState(ACCEPTED_DATA_TYPES, state)) {
            return null;
        }
        if (currentColor == null) {
            State convertedState = state.as(HSBType.class);
            return convertedState != null ? convertedState : state;
        }
        if (state instanceof HSBType) {
            return state;
        }
        PercentType brightness;
        if (state == OnOffType.OFF) {
            brightness = PercentType.ZERO;
        } else if (state == OnOffType.ON) {
            brightness = PercentType.HUNDRED;
        } else if (state instanceof PercentType percentType) {
            brightness = percentType;
        } else if (state instanceof DecimalType decimalType) {
            brightness = new PercentType(decimalType.toBigDecimal().multiply(BigDecimal.valueOf(100)));
        } else {
            return state;
        }
        return new HSBType(currentColor.getHue(), currentColor.getSaturation(), brightness);
    }

    @Override
    public void setTimeSeries(TimeSeries timeSeries) {
        // Keep brightness-only states intact so persistence can use the color at their timestamp.
        if (timeSeries.getStates().allMatch(s -> s.state() instanceof PercentType || s.state() instanceof OnOffType)) {
            applyTimeSeries(timeSeries);
        } else {
            logSetTypeError(timeSeries);
        }
    }
}
