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
package org.openhab.core.io.rest.auth.internal;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A host name of this server that an administrator confirmed on the sign-in page, as it is stored: the administrator
 * who last used it, and the start of that day in UTC.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class LearnedHostNameDTO {
    public @Nullable String user;
    public @Nullable Instant lastUsed;

    public LearnedHostNameDTO() {
    }

    public LearnedHostNameDTO(String user, Instant lastUsed) {
        this.user = user;
        this.lastUsed = lastUsed;
    }
}
