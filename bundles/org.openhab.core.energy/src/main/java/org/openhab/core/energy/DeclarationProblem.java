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
package org.openhab.core.energy;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * One thing that is wrong with the energy declaration of an Item. An Item can have several.
 *
 * @param itemName the name of the Item that carries the declaration
 * @param refused whether this is why the declaration is not used; otherwise it is a warning
 * @param message what is wrong, in English
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record DeclarationProblem(String itemName, boolean refused, String message) {
}
