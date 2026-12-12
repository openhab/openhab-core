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

import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.variable.VariableResolutionException.Reason;

/**
 * Tests for {@link VariableResolutionException}.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class VariableResolutionExceptionTest {

    private static final VariableContext CONTEXT = new VariableContext("binding:type:thing", "password");

    @Test
    public void namesReferenceParameterAndTarget() {
        VariableResolutionException e = new VariableResolutionException(Reason.NOT_FOUND, "SECRET", "pw", CONTEXT);

        assertEquals("Cannot resolve ${SECRET:pw} in parameter 'password' of 'binding:type:thing': NOT_FOUND",
                e.getMessage());
        assertEquals("SECRET", e.getNamespace());
        assertEquals("${SECRET:pw}", e.getReference());
    }

    @Test
    public void shortensCiphertext() {
        VariableResolutionException e = new VariableResolutionException(Reason.DECRYPTION_FAILED, "ENCRYPTED",
                "openbao/vault:v1:0123456789abcdef", CONTEXT);

        assertEquals("${ENCRYPTED:openbao/vault:v1...}", e.getReference());
        assertFalse(String.valueOf(e.getMessage()).contains("0123456789abcdef"));
    }

    @Test
    public void shortensCiphertextWithoutProvider() {
        VariableResolutionException e = new VariableResolutionException(Reason.MALFORMED, "ENCRYPTED",
                "0123456789abcdef", CONTEXT);

        assertEquals("${ENCRYPTED:01234567...}", e.getReference());
    }

    @Test
    public void keepsShortCiphertext() {
        VariableResolutionException e = new VariableResolutionException(Reason.MALFORMED, "ENCRYPTED", "p/short",
                CONTEXT);

        assertEquals("${ENCRYPTED:p/short}", e.getReference());
    }

    @Test
    public void omitsUnknownParameter() {
        VariableResolutionException e = new VariableResolutionException(Reason.UNAVAILABLE, "SECRET", "pw");

        assertEquals("Cannot resolve ${SECRET:pw}: UNAVAILABLE", e.getMessage());
        assertNull(e.getTargetUID());
        assertNull(e.getParameterName());
    }
}
