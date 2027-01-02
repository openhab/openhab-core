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
package org.openhab.core.assistant.interpreter;

import java.io.Serial;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * An exception used by {@link HumanLanguageInterpreter}s, if an error occurs.
 *
 * @author Tilman Kamp - Initial contribution
 */
@NonNullByDefault
public class InterpretationException extends Exception {

    @Serial
    private static final long serialVersionUID = 76120119745036525L;

    /**
     * Constructs a new interpretation exception.
     *
     * @param msg the textual response. Should be short, localized and understandable by non-technical users.
     */
    public InterpretationException(String msg) {
        super(msg);
    }

    /**
     * Constructs a new interpretation exception with a cause.
     *
     * @param msg the textual response.
     * @param cause the cause of this exception.
     */
    public InterpretationException(String msg, @Nullable Throwable cause) {
        super(msg, cause);
    }

    /**
     * Constructs a new interpretation exception with a cause.
     *
     * @param cause the cause of this exception.
     */
    public InterpretationException(Throwable cause) {
        super(cause);
    }
}
