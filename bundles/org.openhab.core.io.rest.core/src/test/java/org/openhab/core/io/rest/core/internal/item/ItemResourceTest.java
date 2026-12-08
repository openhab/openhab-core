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
package org.openhab.core.io.rest.core.internal.item;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.DTOMapper;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.items.ItemBuilderFactory;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.ManagedItemProvider;
import org.openhab.core.items.ManagedMetadataProvider;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.library.items.ImageItem;
import org.openhab.core.library.types.RawType;
import org.openhab.core.semantics.SemanticTagRegistry;
import org.openhab.core.semantics.SemanticsService;

import jakarta.ws.rs.core.Response;

/**
 * Tests for the binary item state of {@link ItemResource}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ItemResourceTest {

    private static final String ITEM_NAME = "Camera";
    private static final byte[] DATA = "<script>alert(document.domain)</script>".getBytes(StandardCharsets.UTF_8);

    private static final String CHROME_NAVIGATION = "text/html,application/xhtml+xml,application/xml;q=0.9,"
            + "image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7";
    private static final String FIREFOX_NAVIGATION = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final String NAVIGATION_WITH_SVG = "text/html,application/xhtml+xml,application/xml;q=0.9,"
            + "image/svg+xml,*/*;q=0.8";
    private static final String CHROME_IMAGE = "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8";
    private static final String OCTET_STREAM = "application/octet-stream";

    private @Mock @NonNullByDefault({}) DTOMapper dtoMapperMock;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisherMock;
    private @Mock @NonNullByDefault({}) ItemBuilderFactory itemBuilderFactoryMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;
    private @Mock @NonNullByDefault({}) LocaleService localeServiceMock;
    private @Mock @NonNullByDefault({}) ManagedItemProvider managedItemProviderMock;
    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;
    private @Mock @NonNullByDefault({}) ManagedMetadataProvider managedMetadataProviderMock;
    private @Mock @NonNullByDefault({}) MetadataSelectorMatcher metadataSelectorMatcherMock;
    private @Mock @NonNullByDefault({}) SemanticTagRegistry semanticTagRegistryMock;
    private @Mock @NonNullByDefault({}) SemanticsService semanticsServiceMock;
    private @Mock @NonNullByDefault({}) TimeZoneProvider timeZoneProviderMock;

    private @NonNullByDefault({}) ItemResource itemResource;

    @BeforeEach
    public void setup() {
        itemResource = new ItemResource(dtoMapperMock, eventPublisherMock, itemBuilderFactoryMock, itemRegistryMock,
                localeServiceMock, managedItemProviderMock, metadataRegistryMock, managedMetadataProviderMock,
                metadataSelectorMatcherMock, semanticTagRegistryMock, semanticsServiceMock, timeZoneProviderMock);
    }

    private static Stream<Arguments> binaryStates() {
        return Stream.of( //
                Arguments.of("image/png", CHROME_IMAGE, "image/png"), //
                Arguments.of("image/jpeg", "image/jpeg", "image/jpeg"), //
                Arguments.of("image/png", OCTET_STREAM, OCTET_STREAM), //
                Arguments.of("image/png", CHROME_NAVIGATION, null), //
                Arguments.of("image/svg+xml", CHROME_IMAGE, "image/svg+xml"), //
                Arguments.of("image/svg+xml", NAVIGATION_WITH_SVG, "image/svg+xml"), //
                Arguments.of("text/html", CHROME_NAVIGATION, null), //
                Arguments.of("text/html", FIREFOX_NAVIGATION, null), //
                Arguments.of("application/xhtml+xml", FIREFOX_NAVIGATION, null), //
                Arguments.of("text/html", "text/html", null), //
                Arguments.of("text/html", CHROME_IMAGE, null), //
                Arguments.of("text/html", OCTET_STREAM, OCTET_STREAM), //
                Arguments.of("audio/mpeg", "audio/mpeg", null));
    }

    @ParameterizedTest
    @MethodSource("binaryStates")
    public void binaryStateIsOnlyServedWithItsOwnTypeIfItIsAnImage(String mimeType, String accept,
            @Nullable String expectedType) {
        ImageItem item = new ImageItem(ITEM_NAME);
        item.setState(new RawType(DATA, mimeType));
        when(itemRegistryMock.get(ITEM_NAME)).thenReturn(item);

        Response response = itemResource.getBinaryItemState(accept, ITEM_NAME);

        if (expectedType == null) {
            assertEquals(415, response.getStatus());
            assertFalse(response.hasEntity());
        } else {
            assertEquals(200, response.getStatus());
            assertEquals(expectedType, response.getMediaType().toString());
            assertArrayEquals(DATA, (byte[]) response.getEntity());
            assertEquals("nosniff", response.getHeaderString("X-Content-Type-Options"));
            assertEquals("default-src 'none'; style-src 'unsafe-inline'; sandbox",
                    response.getHeaderString("Content-Security-Policy"));
        }
    }
}
