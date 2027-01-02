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
package org.openhab.core.voice.text.conversation;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The owner of a conversation: a user, or the clients without credentials, which share their conversations. Callers
 * that act for no user, such as rules, the console and dialog registrations, use no owner (null) instead.
 *
 * <p>
 * A conversation is identified by its owner and its ID, so conversations of different owners can have the same ID.
 *
 * <p>
 * The clients without credentials are an explicit mark rather than a reserved or missing user name, because any user
 * name can belong to a real user, and a missing name must never make a conversation readable by every client.
 *
 * @author Dan Cunningham - Initial contribution
 * @since 5.3.1
 */
@NonNullByDefault
public record ConversationOwner(@Nullable String userName, boolean anonymous) {

    /**
     * The clients without credentials, such as those that get the user role from the implicit user role or a trusted
     * network. They share one identity, so they share their conversations.
     */
    public static final ConversationOwner ANONYMOUS = new ConversationOwner(null, true);

    private static final String ANONYMOUS_TEXT = "anonymous";
    private static final String NONE_TEXT = "none";
    private static final String USER_PREFIX = "user:";

    /**
     * Creates an owner.
     *
     * @throws IllegalArgumentException unless it is either a user with a user name, or anonymous without one
     */
    public ConversationOwner {
        if (anonymous != (userName == null)) {
            throw new IllegalArgumentException("An owner is either a user with a user name or anonymous without one");
        }
    }

    /**
     * Gets the owner for a signed-in user.
     *
     * @param userName the user name of the user
     * @return the owner
     * @throws IllegalArgumentException if the user name is null
     */
    public static ConversationOwner user(String userName) {
        return new ConversationOwner(userName, false);
    }

    /**
     * Gets the text form of an owner, as used by the REST API and the console: <code>anonymous</code> for the clients
     * without credentials, <code>user:</code> followed by the user name for a user, and <code>none</code> for no
     * owner.
     *
     * @param owner the owner, or null for no owner
     * @return the text form
     */
    public static String format(@Nullable ConversationOwner owner) {
        if (owner == null) {
            return NONE_TEXT;
        }
        String userName = owner.userName();
        return userName != null ? USER_PREFIX + userName : ANONYMOUS_TEXT;
    }

    /**
     * Reads an owner from its text form, see {@link #format(ConversationOwner)}.
     *
     * @param text the text form
     * @return the owner, or null for <code>none</code>
     * @throws IllegalArgumentException if the text is none of the forms
     */
    public static @Nullable ConversationOwner parse(String text) {
        if (ANONYMOUS_TEXT.equals(text)) {
            return ANONYMOUS;
        } else if (NONE_TEXT.equals(text)) {
            return null;
        } else if (text.startsWith(USER_PREFIX)) {
            return user(text.substring(USER_PREFIX.length()));
        }
        throw new IllegalArgumentException(
                "Invalid conversation owner: must be 'anonymous', 'none' or 'user:' followed by a user name");
    }
}
