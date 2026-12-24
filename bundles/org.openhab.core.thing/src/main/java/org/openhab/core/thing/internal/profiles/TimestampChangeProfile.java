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
package org.openhab.core.thing.internal.profiles;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.thing.profiles.ProfileCallback;
import org.openhab.core.thing.profiles.ProfileTypeUID;
import org.openhab.core.thing.profiles.StateProfile;
import org.openhab.core.thing.profiles.SystemProfiles;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is the default implementation for a change timestamp profile.
 * The timestamp updates to now each time the Channel state changes.
 *
 * @author Gaël L'hopital - Initial contribution
 */
@NonNullByDefault
public class TimestampChangeProfile implements StateProfile {

    private final Logger logger = LoggerFactory.getLogger(TimestampChangeProfile.class);

    private static final long RELATIVE_COMMAND_REPEAT_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final ProfileCallback callback;
    private final LongSupplier nanoTime;

    private @Nullable State previousState;
    private @Nullable Command previousRelativeCommand;
    private long previousRelativeCommandTime;

    public TimestampChangeProfile(ProfileCallback callback) {
        this(callback, System::nanoTime);
    }

    TimestampChangeProfile(ProfileCallback callback, LongSupplier nanoTime) {
        this.callback = callback;
        this.nanoTime = nanoTime;
    }

    @Override
    public ProfileTypeUID getProfileTypeUID() {
        return SystemProfiles.TIMESTAMP_CHANGE;
    }

    @Override
    public void onStateUpdateFromItem(State state) {
        // no-op
    }

    @SuppressWarnings("null")
    @Override
    public void onStateUpdateFromHandler(State state) {
        logger.debug("Received state update from Handler");
        previousRelativeCommand = null;
        if (previousState == null || !state.equals(previousState.as(state.getClass()))) {
            logger.debug("Item state changed, sending timestamp to callback");
            previousState = state;
            callback.sendUpdate(new DateTimeType());
        }
    }

    @Override
    public void onCommandFromItem(Command command) {
        // no-op
    }

    @Override
    public void onCommandFromHandler(Command command) {
        // channels that hand their values over as commands never send a state update
        if (command instanceof State state) {
            onStateUpdateFromHandler(state);
        } else if (!(command instanceof RefreshType)) {
            // a command without a value to compare, like INCREASE or STOP: steps of one dimming
            // action come in short repetition and only the first one is a change
            long now = nanoTime.getAsLong();
            boolean repeated = command.equals(previousRelativeCommand)
                    && now - previousRelativeCommandTime < RELATIVE_COMMAND_REPEAT_NANOS;
            previousRelativeCommand = command;
            previousRelativeCommandTime = now;
            if (!repeated) {
                // the value is no longer known after a relative command
                previousState = null;
                logger.debug("Received command from Handler, sending timestamp to callback");
                callback.sendUpdate(new DateTimeType());
            }
        }
    }
}
