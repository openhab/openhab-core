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
package org.openhab.core.library.types;

import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.types.PrimitiveType;
import org.openhab.core.types.State;

/**
 * This type can be used for all binary data such as images, documents, sounds etc.
 * Note that it is NOT adequate for any kind of streams, but only for fixed-size data.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Laurent Garnier - add MIME type
 * @author Dan Cunningham - Validate the MIME type
 */
@NonNullByDefault
public class RawType implements PrimitiveType, State {

    public static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    // Type and subtype may only use the characters RFC 6838 allows. UIs put the MIME type into web pages, so quotes,
    // angle brackets and spaces must not get through.
    private static final Pattern MIME_TYPE_PATTERN = Pattern
            .compile("[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]*/[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]*");

    protected byte[] bytes;
    protected String mimeType;

    /**
     * Creates a new instance.
     * <p>
     * Parameters of the MIME type, such as a charset, are removed, as {@link #valueOf(String)} does not keep them
     * either. A MIME type that is not well-formed is replaced by {@link #DEFAULT_MIME_TYPE}, so the data is kept even
     * if its source sent a broken type.
     *
     * @param bytes the binary data
     * @param mimeType the MIME type of the data, such as {@code image/png}
     * @throws IllegalArgumentException if the MIME type is empty
     */
    public RawType(byte[] bytes, String mimeType) {
        if (mimeType.isEmpty()) {
            throw new IllegalArgumentException("mimeType argument must not be blank");
        }
        int parametersStart = mimeType.indexOf(';');
        String baseType = (parametersStart < 0 ? mimeType : mimeType.substring(0, parametersStart)).trim();
        this.bytes = bytes;
        this.mimeType = isValidMimeType(baseType) ? baseType : DEFAULT_MIME_TYPE;
    }

    public byte[] getBytes() {
        return bytes;
    }

    public String getMimeType() {
        return mimeType;
    }

    /**
     * Creates a new instance from a data URI, such as {@code data:image/png;base64,iVBORw0KGgo=}.
     *
     * @param value a data URI with a MIME type and base64 encoded data
     * @return the new instance
     * @throws IllegalArgumentException if the value is not such a data URI, or its MIME type is not well-formed
     */
    public static RawType valueOf(String value) {
        int idx, idx2;
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Argument must not be blank");
        } else if (!value.startsWith("data:") || ((idx = value.indexOf(",")) < 0)) {
            throw new IllegalArgumentException("Invalid data URI syntax for argument " + value);
        } else if ((idx2 = value.indexOf(";")) <= 5) {
            throw new IllegalArgumentException("Missing MIME type in argument " + value);
        }
        String mimeType = value.substring(5, idx2).trim();
        if (!isValidMimeType(mimeType)) {
            throw new IllegalArgumentException("Invalid MIME type in argument " + value);
        }
        return new RawType(Base64.getDecoder().decode(value.substring(idx + 1)), mimeType);
    }

    private static boolean isValidMimeType(String mimeType) {
        return MIME_TYPE_PATTERN.matcher(mimeType).matches();
    }

    @Override
    public String toString() {
        return String.format("raw type (%s): %d bytes", mimeType, bytes.length);
    }

    @Override
    public String toFullString() {
        return String.format("data:%s;base64,%s", mimeType, Base64.getEncoder().encodeToString(bytes));
    }

    @Override
    public String format(String pattern) {
        return toFullString();
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + Arrays.hashCode(bytes);
        return result;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (getClass() != obj.getClass()) {
            return false;
        }
        RawType other = (RawType) obj;
        if (!mimeType.equals(other.mimeType)) {
            return false;
        }
        return Arrays.equals(bytes, other.bytes);
    }
}
