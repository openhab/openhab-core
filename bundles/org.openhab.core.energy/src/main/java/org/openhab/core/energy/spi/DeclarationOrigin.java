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
package org.openhab.core.energy.spi;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * How a {@link ParticipantDeclaration} came to exist.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum DeclarationOrigin {

    /** The user stated this participant themselves, for instance through item metadata. */
    EXPLICIT(100),

    /** An add-on, binding or script offered this participant programmatically. */
    CONTRIBUTED(50);

    private final int rank;

    DeclarationOrigin(int rank) {
        this.rank = rank;
    }

    /** Returns the authority rank of this origin, where a numerically higher value is more authoritative. */
    public int rank() {
        return rank;
    }
}
