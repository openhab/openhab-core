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
package org.openhab.core.io.http.auth.internal;

import static org.mockito.Mockito.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.LoginLimiter.PasswordCheck;

/**
 * Mocks of the {@link LoginLimiter} for the login page tests.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
final class LoginLimiterStub {

    private LoginLimiterStub() {
    }

    /**
     * Returns a mock that runs every check.
     */
    static LoginLimiter passingChecks() {
        LoginLimiter limiter = mock(LoginLimiter.class);
        try {
            when(limiter.check(any(), any(), any(), any()))
                    .thenAnswer(invocation -> invocation.<PasswordCheck<?>> getArgument(3).run());
        } catch (AuthenticationException e) {
            throw new IllegalStateException(e);
        }
        return limiter;
    }

    /**
     * Makes the mock refuse every check without running it.
     */
    static void refuseChecks(LoginLimiter limiter) throws AuthenticationException {
        doThrow(new AuthenticationException("Too many consecutive login attempts")).when(limiter).check(any(), any(),
                any(), any());
    }
}
