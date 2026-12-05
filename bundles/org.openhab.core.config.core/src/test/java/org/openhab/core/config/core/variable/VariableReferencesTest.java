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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.config.core.Configuration;

/**
 * Tests for {@link VariableReferences}.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class VariableReferencesTest {

    @ParameterizedTest
    @ValueSource(strings = { "${ENV:HOST}", "${SECRET:name}", "${SECRET:provider/name}",
            "${ENCRYPTED:p/vault:v1:abc}" })
    public void detectsWholeValueReferences(String value) {
        assertTrue(VariableReferences.isReference(value));
        assertTrue(VariableReferences.containsReference(value));
    }

    @ParameterizedTest
    @ValueSource(strings = { "https://${ENV:HOST}/api", "${SECRET:a}${SECRET:b}", " ${SECRET:name}" })
    public void detectsPartialReferences(String value) {
        assertFalse(VariableReferences.isReference(value));
        assertTrue(VariableReferences.containsReference(value));
    }

    @ParameterizedTest
    @ValueSource(strings = { "plain", "${OTHER:name}", "${secret:name}", "${SECRET:}", "${SECRET:name", "$SECRET:name",
            "" })
    public void ignoresTextWithoutReferences(String value) {
        assertFalse(VariableReferences.isReference(value));
        assertFalse(VariableReferences.containsReference(value));
    }

    @Test
    public void matchesEverySupportedNamespace() {
        for (String namespace : VariableReferences.NAMESPACES) {
            assertTrue(VariableReferences.isReference("${" + namespace + ":name}"), namespace);
        }
    }

    @Test
    public void ignoresValuesThatAreNotText() {
        assertFalse(VariableReferences.isReference(null));
        assertFalse(VariableReferences.isReference(BigDecimal.ONE));
        assertFalse(VariableReferences.isReference(List.of("${SECRET:name}")));
        assertFalse(VariableReferences.containsReference((Object) null));
        assertFalse(VariableReferences.containsReference(Boolean.TRUE));
    }

    @Test
    public void detectsReferencesInCollections() {
        assertTrue(VariableReferences.containsReference(List.of("plain", "${SECRET:name}")));
        assertFalse(VariableReferences.containsReference(List.of("plain", BigDecimal.ONE)));
    }

    @Test
    public void detectsReferencesInConfigurations() {
        assertTrue(VariableReferences
                .containsReference(new Configuration(Map.of("host", "h", "password", "${SECRET:pw}"))));
        assertFalse(VariableReferences.containsReference(new Configuration(Map.of("host", "h"))));
    }
}
