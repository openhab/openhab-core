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
 * Identifiers of the declaration plane that other bundles need to refer to.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class EnergyDeclarations {

    /** The {@link EnergyParticipantSource#getSourceId() source id} of declarations read from item metadata. */
    public static final String METADATA_SOURCE_ID = "metadata";

    /** The entity whose configuration status lists the declarations that could not be used. */
    public static final String STATUS_ENTITY_ID = "org.openhab.energy.participants";

    private EnergyDeclarations() {
    }
}
