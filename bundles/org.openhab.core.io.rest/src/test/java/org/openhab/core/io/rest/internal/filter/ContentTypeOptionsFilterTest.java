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
package org.openhab.core.io.rest.internal.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;
import static org.openhab.core.io.rest.internal.filter.ContentTypeOptionsFilter.*;

import java.io.IOException;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;

/**
 * Tests for the {@link ContentTypeOptionsFilter}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ContentTypeOptionsFilterTest {

    private final ContentTypeOptionsFilter filter = new ContentTypeOptionsFilter();
    private final MultivaluedMap<String, Object> responseHeaders = new MultivaluedHashMap<>();

    private @Mock @NonNullByDefault({}) ContainerRequestContext requestContextMock;
    private @Mock @NonNullByDefault({}) ContainerResponseContext responseContextMock;

    @BeforeEach
    public void setup() {
        when(responseContextMock.getHeaders()).thenReturn(responseHeaders);
    }

    @Test
    public void plainTextResponseGetsNosniff() throws IOException {
        responseHeaders.putSingle(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN);

        filter.filter(requestContextMock, responseContextMock);

        assertEquals(List.of(CONTENT_TYPE_OPTIONS_NOSNIFF), responseHeaders.get(CONTENT_TYPE_OPTIONS_HEADER));
        assertEquals(MediaType.TEXT_PLAIN, responseHeaders.getFirst(HttpHeaders.CONTENT_TYPE));
    }

    @Test
    public void nosniffIsNotAddedTwice() throws IOException {
        responseHeaders.add(CONTENT_TYPE_OPTIONS_HEADER, CONTENT_TYPE_OPTIONS_NOSNIFF);

        filter.filter(requestContextMock, responseContextMock);

        assertEquals(List.of(CONTENT_TYPE_OPTIONS_NOSNIFF), responseHeaders.get(CONTENT_TYPE_OPTIONS_HEADER));
    }
}
