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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.security.Principal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link ConversationOwner}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ConversationOwnerTest {

    @Test
    public void userIsNeverTheClientsWithoutCredentials() {
        assertTrue(ConversationOwner.ANONYMOUS.anonymous());
        assertFalse(ConversationOwner.user("anonymous").anonymous());
        assertNotEquals(ConversationOwner.ANONYMOUS, ConversationOwner.user("anonymous"));
        assertNotEquals(ConversationOwner.ANONYMOUS, ConversationOwner.user(""));
        assertNotEquals(ConversationOwner.user("alice"), ConversationOwner.user("bob"));
    }

    @Test
    public void ownersOfTheSameKindAreEqual() {
        assertEquals(ConversationOwner.ANONYMOUS, new ConversationOwner(null, true));
        assertEquals(ConversationOwner.user("alice"), ConversationOwner.user("alice"));
        assertEquals(ConversationOwner.user("alice"), new ConversationOwner("alice", false));
    }

    @Test
    public void ownerIsEitherUserOrAnonymous() {
        assertThrows(IllegalArgumentException.class, () -> new ConversationOwner(null, false));
        assertThrows(IllegalArgumentException.class, () -> new ConversationOwner("alice", true));
    }

    @Test
    public void userNeedsUserName() {
        Principal withoutName = mock(Principal.class);

        assertThrows(IllegalArgumentException.class, () -> ConversationOwner.user(withoutName.getName()));
    }

    @Test
    public void textFormNamesEachKindOfOwner() {
        assertEquals("anonymous", ConversationOwner.format(ConversationOwner.ANONYMOUS));
        assertEquals("none", ConversationOwner.format(null));
        assertEquals("user:alice", ConversationOwner.format(ConversationOwner.user("alice")));
        assertEquals("user:anonymous", ConversationOwner.format(ConversationOwner.user("anonymous")));
        assertEquals("user:none", ConversationOwner.format(ConversationOwner.user("none")));
    }

    @Test
    public void textFormReadsBackAsTheSameOwner() {
        for (ConversationOwner owner : new @Nullable ConversationOwner[] { ConversationOwner.ANONYMOUS, null,
                ConversationOwner.user("alice"), ConversationOwner.user("anonymous"), ConversationOwner.user("none"),
                ConversationOwner.user("a:b"), ConversationOwner.user("") }) {
            assertEquals(owner, ConversationOwner.parse(ConversationOwner.format(owner)));
        }
    }

    @Test
    public void textFormRefusesOtherTexts() {
        for (String text : new String[] { "", "alice", "Anonymous", "NONE", "user", "User:alice", " anonymous" }) {
            assertThrows(IllegalArgumentException.class, () -> ConversationOwner.parse(text), text);
        }
    }
}
