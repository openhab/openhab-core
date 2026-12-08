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

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.ConfigDescriptionParameter.Type;
import org.openhab.core.config.core.ConfigDescriptionParameterBuilder;
import org.openhab.core.config.core.ParameterOption;
import org.openhab.core.config.core.validation.ConfigValidationMessage;

/**
 * Tests that validation messages mask the values of password parameters.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class ValidationMessageValuesTest {

    private static final String VALUE = "rejected-value";

    private ConfigDescriptionParameterBuilder patternParameter() {
        return ConfigDescriptionParameterBuilder.create("p", Type.TEXT).withPattern("a+");
    }

    private ConfigDescriptionParameterBuilder optionsParameter() {
        return ConfigDescriptionParameterBuilder.create("p", Type.TEXT).withLimitToOptions(true)
                .withOptions(List.of(new ParameterOption("a", "A")));
    }

    private Object firstContent(ConfigValidationMessage message) {
        return message.content[0];
    }

    @Test
    public void patternValidatorMasksPasswordValue() {
        ConfigDescriptionParameter parameter = patternParameter().withContext("password").build();

        ConfigValidationMessage message = new PatternValidator().validate(parameter, VALUE);

        assertNotNull(message);
        assertEquals(ValidationMessageValues.MASK, firstContent(message));
    }

    @Test
    public void patternValidatorMasksPasswordCreateValue() {
        ConfigDescriptionParameter parameter = patternParameter().withContext("password-create").build();

        ConfigValidationMessage message = new PatternValidator().validate(parameter, VALUE);

        assertNotNull(message);
        assertEquals(ValidationMessageValues.MASK, firstContent(message));
    }

    @Test
    public void patternValidatorKeepsOtherValues() {
        ConfigValidationMessage message = new PatternValidator().validate(patternParameter().build(), VALUE);

        assertNotNull(message);
        assertEquals(VALUE, firstContent(message));
    }

    @Test
    public void optionsValidatorMasksPasswordValue() {
        ConfigDescriptionParameter parameter = optionsParameter().withContext("Password").build();

        ConfigValidationMessage message = new OptionsValidator().validate(parameter, VALUE);

        assertNotNull(message);
        assertEquals(ValidationMessageValues.MASK, firstContent(message));
    }

    @Test
    public void optionsValidatorMasksPasswordCreateValue() {
        ConfigDescriptionParameter parameter = optionsParameter().withContext("password-create").build();

        ConfigValidationMessage message = new OptionsValidator().validate(parameter, VALUE);

        assertNotNull(message);
        assertEquals(ValidationMessageValues.MASK, firstContent(message));
    }

    @Test
    public void optionsValidatorKeepsOtherValues() {
        ConfigValidationMessage message = new OptionsValidator().validate(optionsParameter().build(), VALUE);

        assertNotNull(message);
        assertEquals(VALUE, firstContent(message));
    }

    @Test
    public void optionsValidatorRejectsNonNumericDecimalValue() {
        ConfigDescriptionParameter parameter = ConfigDescriptionParameterBuilder.create("p", Type.INTEGER)
                .withLimitToOptions(true).withOptions(List.of(new ParameterOption("1", "One"))).withContext("password")
                .build();

        ConfigValidationMessage message = new OptionsValidator().validate(parameter, VALUE);

        assertNotNull(message);
        assertEquals(ValidationMessageValues.MASK, firstContent(message));
    }

    @Test
    public void optionsValidatorIgnoresNonNumericOptions() {
        ConfigDescriptionParameter parameter = ConfigDescriptionParameterBuilder.create("p", Type.DECIMAL)
                .withLimitToOptions(true)
                .withOptions(List.of(new ParameterOption("auto", "Auto"), new ParameterOption("1", "One"))).build();

        assertNull(new OptionsValidator().validate(parameter, "1"));
        ConfigValidationMessage message = new OptionsValidator().validate(parameter, "2");
        assertNotNull(message);
        assertEquals("2", firstContent(message));
    }
}
