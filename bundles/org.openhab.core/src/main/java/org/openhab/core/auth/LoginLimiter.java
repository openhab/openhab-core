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
package org.openhab.core.auth;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Slows down the guessing of passwords. Every place that checks a user name and password sent by a client runs the
 * check through this service, so they all share one limit.
 *
 * Failed checks are counted per client and user name. After a failure, the next check for the same client and user
 * name is refused until one second per consecutive failure has passed, up to a fixed maximum. A wrong password that
 * already failed for the same client and user name is refused at once without a check, as long as the user's password
 * is unchanged. Refused attempts are not counted, and a successful check clears the count. Requests that never get to
 * a password check, for example because they carry no credentials, do not use this service and are never counted.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public interface LoginLimiter {

    /**
     * Runs a password check for a client, unless the client has to wait after failed checks with the same user name.
     * Only one check per client and user name runs at a time: a call made while another one is running waits for it,
     * and is refused without running its check if that one failed.
     *
     * @param clientAddress the address the request came from
     * @param username the user name the client wants to sign in with
     * @param password the password the client sent, so a wrong one sent again can be recognized; only a keyed
     *            fingerprint of a failed password is kept
     * @param check the password check, which fails by throwing an {@link AuthenticationException}
     * @return what the check returned
     * @throws AuthenticationException if the check failed, or if it was not run because of earlier failures
     */
    <T> T check(String clientAddress, String username, String password, PasswordCheck<T> check)
            throws AuthenticationException;

    /**
     * A password check run by {@link LoginLimiter#check(String, String, String, PasswordCheck)}.
     */
    @FunctionalInterface
    interface PasswordCheck<T> {
        T run() throws AuthenticationException;
    }
}
