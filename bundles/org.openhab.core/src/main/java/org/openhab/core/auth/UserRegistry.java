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

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.Registry;

/**
 * An interface for a generic {@link Registry} of {@link User} entities. User registries can also be used as
 * {@link AuthenticationProvider}.
 *
 * The methods that change a user's record make the change on the registry's current record of the user with the given
 * name, one change at a time per user, so a change that starts from an older copy of the user, for example one read
 * before the user was removed, does not undo a newer one. For the same reason, {@code update} only stores the
 * registry's current record of a user.
 *
 * @author Yannick Schaus - initial contribution
 * @author Dan Cunningham - Limits on sessions and API tokens, first user sign-up check
 * @author Dan Cunningham - Session refresh, password change and authorization codes that keep newer changes
 *
 */
@NonNullByDefault
public interface UserRegistry extends Registry<User, String>, AuthenticationProvider {

    /**
     * Checks whether the first administrator account may be created without signing in. This is only the case on a new
     * installation, before any user account has been added. Once an account has existed, this stays false, even if all
     * accounts are removed later. It is also false when the stored record of past accounts cannot be read. Accounts can
     * still be added on the console, for example with {@code openhab:users add <name> <password> administrator}.
     * Implementations that do not keep such a record return false, so sign-up stays closed.
     *
     * @return true if no user account exists and none has ever been added
     */
    default boolean isFirstUserSignupAllowed() {
        return false;
    }

    /**
     * Adds a new {@link User} in this registry. The implementation receives the clear text credentials and is
     * responsible for their secure storage (for instance by hashing the password), then return the newly created
     * {@link User} instance.
     *
     * @param username the username of the new user
     * @param password the user password
     * @param roles the roles attributed to the new user
     * @return the new registered {@link User} instance
     * @throws IllegalArgumentException if a user with this name is already stored
     */
    User register(String username, String password, Set<String> roles);

    /**
     * Change the password for a {@link User} in this registry. The implementation receives the new password and is
     * responsible for their secure storage (for instance by hashing the password). All sessions and the pending token
     * of the user end, as they were obtained with the old password. API tokens stay valid.
     *
     * @param user the username of the existing user
     * @param newPassword the new password
     */
    void changePassword(User user, String newPassword);

    /**
     * Changes the password of a {@link User} in this registry after checking its current password. The new password is
     * only stored if the checked password is still the user's password at that moment, so a password change made in
     * the meantime, for example by an administrator, is not undone. All sessions and the pending token of the user
     * end, as they were obtained with the old password. API tokens stay valid.
     *
     * @param user the existing user
     * @param currentPassword the current password of the user
     * @param newPassword the new password
     * @throws AuthenticationException if the current password is wrong, or if the password was changed or the user
     *             was removed in the meantime
     */
    void changePassword(User user, String currentPassword, String newPassword) throws AuthenticationException;

    /**
     * Adds a new session to the user profile. Expired sessions are removed from the profile at the same time, and the
     * number of sessions is limited: when the limit is reached, the session that was refreshed least recently is
     * removed to make room for the new one.
     *
     * @param user the user
     * @param session the session to add
     */
    void addUserSession(User user, UserSession session);

    /**
     * Sets the pending token of a user whose password was just checked, replacing an earlier one that was not
     * exchanged. It is only set if the user's stored password hash is still the one that was read before the check, so
     * neither a password change made in the meantime nor a user that was removed and added again gets a code on the
     * authority of the old password.
     *
     * @param user the user
     * @param pendingToken the pending token holding the authorization code given to the client
     * @param checkedPasswordHash the user's stored password hash, read before the password was checked, or null if
     *            the user had no stored password
     * @return true if the pending token was set, false if the password was changed or the user removed
     */
    boolean setPendingToken(User user, PendingToken pendingToken, @Nullable String checkedPasswordHash);

    /**
     * Exchanges the pending token of the user profile for a new session. This is done only if the given authorization
     * code is still the pending one and has not expired, and the pending token is removed with it, so a code can be
     * exchanged only once.
     *
     * @param user the user
     * @param authorizationCode the authorization code the client presented
     * @param session the session to add
     * @return true if the code was exchanged and the session added, false otherwise
     */
    boolean exchangePendingToken(User user, String authorizationCode, UserSession session);

    /**
     * Records that the refresh token of a session was used. This is done only while the session is still in the user
     * profile and has not expired, as it may have been removed since it was read, for example by signing out or by
     * removing the user.
     *
     * @param user the user
     * @param session the session whose refresh token was used
     * @return true if the session is still valid and its use was recorded, false otherwise
     */
    boolean refreshUserSession(User user, UserSession session);

    /**
     * Removes the specified session from the user profile
     *
     * @param user the user
     * @param session the session to remove
     */
    void removeUserSession(User user, UserSession session);

    /**
     * Clears all sessions and the pending token from the user profile
     *
     * @param user the user
     */
    void clearSessions(User user);

    /**
     * Adds a new API token to the user profile. The implementation is responsible for storing the token in a secure way
     * (for instance by hashing it).
     *
     * @param user the user
     * @param name the name of the API token to create
     * @param scope the scope this API token will be valid for
     * @return the string that can be used as a Bearer token to match the new API token
     * @throws IllegalArgumentException if the name or the scope is invalid or too long, or if the user profile already
     *             holds the maximum number of API tokens
     */
    String addUserApiToken(User user, String name, String scope);

    /**
     * Adds a new API token to the user profile, as {@link #addUserApiToken(User, String, String)} does, for a
     * user whose password was just checked. The token is only added if the user's stored password hash is still the
     * one that was read before the check, so neither a password change made in the meantime nor a user that was
     * removed and added again gets a token on the authority of the old password.
     *
     * @param user the user
     * @param name the name of the API token to create
     * @param scope the scope this API token will be valid for
     * @param checkedPasswordHash the user's stored password hash, read before the password was checked, or null if
     *            the user had no stored password
     * @return the string that can be used as a Bearer token to match the new API token
     * @throws AuthenticationException if the password was changed, or the user removed, since the hash was read
     * @throws IllegalArgumentException if the name or the scope is invalid or too long, or if the user profile already
     *             holds the maximum number of API tokens
     */
    String addUserApiToken(User user, String name, String scope, @Nullable String checkedPasswordHash)
            throws AuthenticationException;

    /**
     * Removes the specified API token from the user profile
     *
     * @param user the user
     * @param apiToken the API token
     */
    void removeUserApiToken(User user, UserApiToken apiToken);
}
