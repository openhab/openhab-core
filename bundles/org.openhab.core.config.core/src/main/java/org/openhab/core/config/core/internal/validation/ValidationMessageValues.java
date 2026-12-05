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
package org.openhab.core.config.core.internal.validation;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.config.core.ConfigDescriptionParameter;

/**
 * Formats rejected values for validation messages. Validation messages reach logs, the Thing status and REST
 * responses, so the values of password parameters are masked.
 * <p>
 * Only parameters with the context <code>password</code> are masked. Add-ons must set this context on each parameter
 * that holds a secret, such as an API key or a token.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
final class ValidationMessageValues {

    static final String MASK = "******";

    private static final String PASSWORD_CONTEXT = "password";

    private ValidationMessageValues() {
    }

    static String format(ConfigDescriptionParameter parameter, Object value) {
        return PASSWORD_CONTEXT.equalsIgnoreCase(parameter.getContext()) ? MASK : String.valueOf(value);
    }
}
