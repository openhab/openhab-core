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
package org.openhab.core.energy.internal;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Where a declaration source reports what it made of an Item's declaration.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface DeclarationStatusReporter {

    /** Records that a declaration was refused whole, replacing anything previously reported about that item. */
    void declarationRejected(String itemName, String reason);

    /** Records that a declaration was accepted, with whatever was redundant in it. */
    void declarationAccepted(String itemName, List<String> warnings);

    /** Forgets what was reported about an Item whose declaration is gone. */
    void declarationWithdrawn(String itemName);

    /** Returns the reason of every declaration that is refused right now, by Item name. */
    Map<String, String> getRejections();
}
