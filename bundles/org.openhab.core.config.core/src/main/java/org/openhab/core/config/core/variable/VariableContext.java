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
package org.openhab.core.config.core.variable;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Identifies the configuration parameter that contains a variable reference.
 *
 * @param targetUID the UID of the configured entity, for example a Thing UID or a channel UID
 * @param parameterName the name of the configuration parameter
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public record VariableContext(String targetUID, String parameterName) {

    /**
     * Returns the context that binds encrypted values to this parameter. Ciphertext that was encrypted for one
     * parameter cannot be decrypted for another one.
     *
     * @return <code>targetUID/parameterName</code>
     */
    public String encryptionContext() {
        return targetUID + "/" + parameterName;
    }
}
