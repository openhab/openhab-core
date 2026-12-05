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

import java.math.BigDecimal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.ParameterOption;
import org.openhab.core.config.core.validation.ConfigValidationMessage;

/**
 * The {@link ConfigDescriptionParameterValidator} for the options of a {@link ConfigDescriptionParameter}.
 *
 * @author Christoph Weitkamp - Initial contribution
 * @author Jan N. Klug - Extend for decimal types
 */
@NonNullByDefault
final class OptionsValidator implements ConfigDescriptionParameterValidator {

    @Override
    public @Nullable ConfigValidationMessage validate(ConfigDescriptionParameter param, @Nullable Object value) {
        if (value == null || !param.getLimitToOptions() || param.getOptions().isEmpty()) {
            return null;
        }

        boolean invalid;

        if (param.getType() == ConfigDescriptionParameter.Type.DECIMAL
                || param.getType() == ConfigDescriptionParameter.Type.INTEGER) {
            invalid = !matchesDecimalOption(param, value);
        } else {
            invalid = param.getOptions().stream().map(ParameterOption::getValue)
                    .noneMatch(v -> v.equals(value.toString()));
        }

        if (invalid) {
            MessageKey messageKey = MessageKey.OPTIONS_VIOLATED;
            return new ConfigValidationMessage(param.getName(), messageKey.defaultMessage, messageKey.key,
                    ValidationMessageValues.format(param, value), param.getOptions());
        }

        return null;
    }

    private static boolean matchesDecimalOption(ConfigDescriptionParameter param, Object value) {
        BigDecimal number = parseDecimal(value.toString());
        if (number == null) {
            return false;
        }
        // An option that is not a number, which is a mistake in the config description, matches no value
        return param.getOptions().stream().map(option -> parseDecimal(option.getValue()))
                .anyMatch(option -> option != null && option.compareTo(number) == 0);
    }

    private static @Nullable BigDecimal parseDecimal(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
