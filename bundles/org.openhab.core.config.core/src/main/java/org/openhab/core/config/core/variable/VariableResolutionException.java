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
import org.eclipse.jdt.annotation.Nullable;

/**
 * Thrown when a variable reference in a configuration value cannot be resolved.
 *
 * <p>
 * The message and the getters never contain a resolved value. Ciphertext of <code>ENCRYPTED</code> references is
 * shortened. The exception has no cause, because the message of a cause from a backing store can contain a value.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class VariableResolutionException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private static final String ENCRYPTED = "ENCRYPTED";
    private static final int CIPHERTEXT_PREFIX_LENGTH = 8;

    /**
     * The reason why a reference cannot be resolved.
     */
    public enum Reason {
        /** No resolver is registered for the namespace. */
        NO_RESOLVER,
        /** The referenced variable does not exist. */
        NOT_FOUND,
        /** The backing store is not available at the moment. A later attempt can succeed. */
        UNAVAILABLE,
        /** The reference names no provider, and no default provider is set. */
        NO_DEFAULT_PROVIDER,
        /** The reference names a provider that is not registered. */
        UNKNOWN_PROVIDER,
        /** The reference has a syntax error. A later attempt cannot succeed. */
        MALFORMED,
        /** The ciphertext cannot be decrypted for this parameter. */
        DECRYPTION_FAILED
    }

    private final Reason reason;
    private final String namespace;
    private final String reference;
    private final @Nullable String targetUID;
    private final @Nullable String parameterName;

    /**
     * Creates an exception for a reference in a known parameter.
     *
     * @param reason the reason
     * @param namespace the namespace of the reference
     * @param expression the text of the reference after the namespace
     * @param context the parameter that contains the reference
     */
    public VariableResolutionException(Reason reason, String namespace, String expression, VariableContext context) {
        this(reason, namespace, expression, context.targetUID(), context.parameterName());
    }

    /**
     * Creates an exception for a reference outside a configuration parameter.
     *
     * @param reason the reason
     * @param namespace the namespace of the reference
     * @param expression the text of the reference after the namespace
     */
    public VariableResolutionException(Reason reason, String namespace, String expression) {
        this(reason, namespace, expression, null, null);
    }

    private VariableResolutionException(Reason reason, String namespace, String expression, @Nullable String targetUID,
            @Nullable String parameterName) {
        super(buildMessage(reason, abbreviate(namespace, expression), targetUID, parameterName));
        this.reason = reason;
        this.namespace = namespace;
        this.reference = abbreviate(namespace, expression);
        this.targetUID = targetUID;
        this.parameterName = parameterName;
    }

    /**
     * @return the reason why the reference cannot be resolved
     */
    public Reason getReason() {
        return reason;
    }

    /**
     * @return the namespace of the reference, for example <code>SECRET</code>
     */
    public String getNamespace() {
        return namespace;
    }

    /**
     * Returns the reference as it appears in the configuration. The ciphertext of <code>ENCRYPTED</code> references
     * is shortened.
     *
     * @return the reference, for example <code>${SECRET:name}</code>
     */
    public String getReference() {
        return reference;
    }

    /**
     * @return the UID of the configured entity, or <code>null</code> if unknown
     */
    public @Nullable String getTargetUID() {
        return targetUID;
    }

    /**
     * @return the name of the parameter that contains the reference, or <code>null</code> if unknown
     */
    public @Nullable String getParameterName() {
        return parameterName;
    }

    private static String abbreviate(String namespace, String expression) {
        String shown = expression;
        if (ENCRYPTED.equals(namespace)) {
            int slash = expression.indexOf('/');
            String ciphertext = slash < 0 ? expression : expression.substring(slash + 1);
            if (ciphertext.length() > CIPHERTEXT_PREFIX_LENGTH) {
                shown = expression.substring(0, expression.length() - ciphertext.length())
                        + ciphertext.substring(0, CIPHERTEXT_PREFIX_LENGTH) + "...";
            }
        }
        return "${" + namespace + ":" + shown + "}";
    }

    private static String buildMessage(Reason reason, String reference, @Nullable String targetUID,
            @Nullable String parameterName) {
        StringBuilder message = new StringBuilder("Cannot resolve ").append(reference);
        if (parameterName != null) {
            message.append(" in parameter '").append(parameterName).append("'");
        }
        if (targetUID != null) {
            message.append(" of '").append(targetUID).append("'");
        }
        return message.append(": ").append(reason).toString();
    }
}
