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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.CoreItemFactory;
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
 * @author Michael Weger - Moved the state conversion to toAcceptedState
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
    public @Nullable State toAcceptedState(State state) {
        if (!isAcceptedState(ACCEPTED_DATA_TYPES, state)) {
            return null;
        }
        State convertedState = state.as(HSBType.class);
        return convertedState != null ? convertedState : state;
    }

    @Override
    public void setState(State state, @Nullable String source) {
        State convertedState = toAcceptedState(state);
        if (convertedState == null) {
            logSetTypeError(state);
            return;
        }
        if (this.state instanceof HSBType currentState && convertedState instanceof HSBType hsbType
                && !(state instanceof HSBType)) {
            // we map ON/OFF and brightness values to dark/bright, so that the hue and saturation values are not changed
            convertedState = new HSBType(currentState.getHue(), currentState.getSaturation(), hsbType.getBrightness());
        }
        applyState(convertedState, source);
    }

    @Override
    public void setTimeSeries(TimeSeries timeSeries) {
        if (timeSeries.getStates().allMatch(s -> s.state() instanceof HSBType)) {
            applyTimeSeries(timeSeries);
        } else {
            logSetTypeError(timeSeries);
        }
    }
}
