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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StopMoveType;
import org.openhab.core.library.types.UpDownType;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.thing.profiles.ProfileCallback;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;

/**
 * Tests for {@link TimestampChangeProfile} and {@link TimestampUpdateProfile}.
 *
 * @author Gaël L'hopital - Initial contribution
 */
@NonNullByDefault
public class TimestampProfileTest extends JavaTest {

    @Test
    public void testTimestampOnUpdateStateUpdateFromHandler() {
        ProfileCallback callback = mock(ProfileCallback.class);
        TimestampUpdateProfile timestampProfile = new TimestampUpdateProfile(callback);

        Instant now = Instant.now();
        timestampProfile.onStateUpdateFromHandler(new DecimalType(23));

        ArgumentCaptor<State> capture = ArgumentCaptor.forClass(State.class);
        verify(callback, times(1)).sendUpdate(capture.capture());

        State result = capture.getValue();
        DateTimeType updateResult = (DateTimeType) result;
        Instant timestamp = updateResult.getInstant();
        long difference = ChronoUnit.MINUTES.between(now, timestamp);
        assertTrue(difference < 1);
    }

    @Test
    public void testTimestampOnChangeStateUpdateFromHandler() {
        ArgumentCaptor<State> capture = ArgumentCaptor.forClass(State.class);

        ProfileCallback callback = mock(ProfileCallback.class);
        TimestampChangeProfile timestampProfile = new TimestampChangeProfile(callback);

        // No existing previous state saved, the callback is first called
        timestampProfile.onStateUpdateFromHandler(new DecimalType(23));
        verify(callback, times(1)).sendUpdate(capture.capture());
        State result = capture.getValue();
        DateTimeType changeResult = (DateTimeType) result;

        waitForAssert(() -> assertTrue(Instant.now().isAfter(changeResult.getInstant())));

        // The state is unchanged, no additional call to the callback
        timestampProfile.onStateUpdateFromHandler(new DecimalType(23));
        verify(callback, times(1)).sendUpdate(capture.capture());

        // The state is changed, one additional call to the callback
        timestampProfile.onStateUpdateFromHandler(new DecimalType(24));
        verify(callback, times(2)).sendUpdate(capture.capture());
        result = capture.getValue();
        DateTimeType updatedResult = (DateTimeType) result;
        assertTrue(updatedResult.getInstant().isAfter(changeResult.getInstant()));
    }

    @Test
    public void testTimestampOnUpdateCommandFromHandler() {
        ProfileCallback callback = mock(ProfileCallback.class);
        TimestampUpdateProfile timestampProfile = new TimestampUpdateProfile(callback);

        timestampProfile.onCommandFromHandler(RefreshType.REFRESH);
        verify(callback, never()).sendUpdate(any());

        Instant before = Instant.now();
        timestampProfile.onCommandFromHandler(OnOffType.ON);
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.INCREASE);

        ArgumentCaptor<State> capture = ArgumentCaptor.forClass(State.class);
        verify(callback, times(2)).sendUpdate(capture.capture());
        assertFalse(((DateTimeType) capture.getValue()).getInstant().isBefore(before));
    }

    @Test
    public void testTimestampOnChangeCommandFromHandler() {
        ProfileCallback callback = mock(ProfileCallback.class);
        TimestampChangeProfile timestampProfile = new TimestampChangeProfile(callback);

        timestampProfile.onCommandFromHandler(RefreshType.REFRESH);
        verify(callback, never()).sendUpdate(any());

        timestampProfile.onCommandFromHandler(new DecimalType(23));
        verify(callback, times(1)).sendUpdate(any());

        // the same value again, as a command or as a state update, is no change
        timestampProfile.onCommandFromHandler(new DecimalType(23));
        timestampProfile.onStateUpdateFromHandler(new DecimalType(23));
        verify(callback, times(1)).sendUpdate(any());

        timestampProfile.onCommandFromHandler(new DecimalType(24));
        verify(callback, times(2)).sendUpdate(any());

        // nothing to compare a relative command with
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.INCREASE);
        verify(callback, times(3)).sendUpdate(any());
    }

    @Test
    public void testTimestampOnChangeRepeatedRelativeCommandFromHandler() {
        ProfileCallback callback = mock(ProfileCallback.class);
        AtomicLong nanos = new AtomicLong();
        TimestampChangeProfile timestampProfile = new TimestampChangeProfile(callback, nanos::get);
        long step = TimeUnit.MILLISECONDS.toNanos(400);

        // steps of one dimming action
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.INCREASE);
        for (int i = 0; i < 5; i++) {
            nanos.addAndGet(step);
            timestampProfile.onCommandFromHandler(IncreaseDecreaseType.INCREASE);
        }
        verify(callback, times(1)).sendUpdate(any());

        // the other direction is a change
        nanos.addAndGet(step);
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.DECREASE);
        verify(callback, times(2)).sendUpdate(any());

        // the same command after a pause is a new action
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(2));
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.DECREASE);
        verify(callback, times(3)).sendUpdate(any());

        // a value in between starts a new action as well
        nanos.addAndGet(step);
        timestampProfile.onCommandFromHandler(new DecimalType(40));
        nanos.addAndGet(step);
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.DECREASE);
        verify(callback, times(5)).sendUpdate(any());

        // and so does a state update in between, which counts as a change after a relative command
        nanos.addAndGet(step);
        timestampProfile.onStateUpdateFromHandler(new DecimalType(40));
        verify(callback, times(6)).sendUpdate(any());
        nanos.addAndGet(step);
        timestampProfile.onCommandFromHandler(IncreaseDecreaseType.DECREASE);
        verify(callback, times(7)).sendUpdate(any());
    }

    @Test
    public void testTimestampOnChangeSameValueAfterRelativeCommandFromHandler() {
        ProfileCallback callback = mock(ProfileCallback.class);
        AtomicLong nanos = new AtomicLong();
        TimestampChangeProfile timestampProfile = new TimestampChangeProfile(callback, nanos::get);

        timestampProfile.onCommandFromHandler(UpDownType.UP);
        verify(callback, times(1)).sendUpdate(any());

        nanos.addAndGet(TimeUnit.SECONDS.toNanos(5));
        timestampProfile.onCommandFromHandler(StopMoveType.STOP);
        verify(callback, times(2)).sendUpdate(any());

        nanos.addAndGet(TimeUnit.MINUTES.toNanos(3));
        timestampProfile.onCommandFromHandler(UpDownType.UP);
        verify(callback, times(3)).sendUpdate(any());
    }
}
