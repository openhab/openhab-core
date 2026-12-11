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
package org.openhab.core.io.rest.core.internal.fileformat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.automation.RuleRegistry;
import org.openhab.core.automation.converter.RuleSerializer.RuleSerializationOption;
import org.openhab.core.automation.converter.RuleTemplateSerializer.RuleTemplateSerializationOption;
import org.openhab.core.automation.template.RuleTemplate;
import org.openhab.core.automation.template.TemplateRegistry;
import org.openhab.core.config.core.ConfigDescriptionRegistry;
import org.openhab.core.config.discovery.inbox.Inbox;
import org.openhab.core.io.rest.core.fileformat.FileFormatDTO;
import org.openhab.core.items.ItemBuilderFactory;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.semantics.SemanticTagRegistry;
import org.openhab.core.sitemap.registry.SitemapFactory;
import org.openhab.core.sitemap.registry.SitemapRegistry;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.link.ItemChannelLinkRegistry;
import org.openhab.core.thing.type.ChannelTypeRegistry;
import org.openhab.core.thing.type.ThingTypeRegistry;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;

/**
 * Tests for the HTTP header handling of {@link FileFormatResource}.
 *
 * @author Holger Friedrich - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class FileFormatResourceTest {

    private @Mock @NonNullByDefault({}) SemanticTagRegistry semanticTagRegistryMock;
    private @Mock @NonNullByDefault({}) ItemBuilderFactory itemBuilderFactoryMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;
    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;
    private @Mock @NonNullByDefault({}) ItemChannelLinkRegistry itemChannelLinkRegistryMock;
    private @Mock @NonNullByDefault({}) ThingRegistry thingRegistryMock;
    private @Mock @NonNullByDefault({}) Inbox inboxMock;
    private @Mock @NonNullByDefault({}) ThingTypeRegistry thingTypeRegistryMock;
    private @Mock @NonNullByDefault({}) ChannelTypeRegistry channelTypeRegistryMock;
    private @Mock @NonNullByDefault({}) ConfigDescriptionRegistry configDescriptionRegistryMock;
    private @Mock @NonNullByDefault({}) RuleRegistry ruleRegistryMock;
    private @Mock @NonNullByDefault({}) TemplateRegistry<@NonNull RuleTemplate> templateRegistryMock;
    private @Mock @NonNullByDefault({}) SitemapFactory sitemapFactoryMock;
    private @Mock @NonNullByDefault({}) SitemapRegistry sitemapRegistryMock;
    private @Mock @NonNullByDefault({}) HttpHeaders httpHeadersMock;

    private @NonNullByDefault({}) FileFormatResource fileFormatResource;

    @BeforeEach
    public void setup() {
        fileFormatResource = new FileFormatResource(semanticTagRegistryMock, itemBuilderFactoryMock, itemRegistryMock,
                metadataRegistryMock, itemChannelLinkRegistryMock, thingRegistryMock, inboxMock, thingTypeRegistryMock,
                channelTypeRegistryMock, configDescriptionRegistryMock, ruleRegistryMock, templateRegistryMock,
                sitemapFactoryMock, sitemapRegistryMock);
    }

    private static Stream<Arguments> endpointsUsingAcceptHeader() {
        return Stream.of( //
                endpoint("items", (resource, headers) -> resource.createFileFormatForItems(headers, true, List.of())),
                endpoint("things", (resource, headers) -> resource.createFileFormatForThings(headers, true, List.of())),
                endpoint("rules",
                        (resource, headers) -> resource.createFileFormatForRules(headers,
                                RuleSerializationOption.NORMAL, List.of())),
                endpoint("ruletemplates",
                        (resource, headers) -> resource.createFileFormatForRuleTemplates(headers,
                                RuleTemplateSerializationOption.NORMAL, List.of())),
                endpoint("sitemaps", (resource, headers) -> resource.createFileFormatForSitemaps(headers, List.of())),
                endpoint("tags",
                        (resource, headers) -> resource.createFileFormatForSemanticTags(headers, false, false,
                                List.of())),
                endpoint("create", (resource, headers) -> resource.create(headers, false, false, false,
                        RuleSerializationOption.NORMAL, new FileFormatDTO())));
    }

    private static Arguments endpoint(String name, BiFunction<FileFormatResource, HttpHeaders, Response> call) {
        return Arguments.of(name, call);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("endpointsUsingAcceptHeader")
    public void missingAcceptHeaderIsNotAcceptable(String name,
            BiFunction<FileFormatResource, HttpHeaders, Response> call) {
        assertEquals(406, statusForAcceptHeader(call, null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("endpointsUsingAcceptHeader")
    public void emptyAcceptHeaderIsNotAcceptable(String name,
            BiFunction<FileFormatResource, HttpHeaders, Response> call) {
        assertEquals(406, statusForAcceptHeader(call, ""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("endpointsUsingAcceptHeader")
    public void unsupportedAcceptHeaderIsUnsupportedMediaType(String name,
            BiFunction<FileFormatResource, HttpHeaders, Response> call) {
        assertEquals(415, statusForAcceptHeader(call, "*/*"));
    }

    @Test
    public void missingContentTypeHeaderIsUnsupportedMediaType() {
        try (Response response = fileFormatResource.parse(httpHeadersMock, "")) {
            assertEquals(415, response.getStatus());
        }
    }

    private int statusForAcceptHeader(BiFunction<FileFormatResource, HttpHeaders, Response> call,
            @Nullable String acceptHeader) {
        when(httpHeadersMock.getHeaderString(HttpHeaders.ACCEPT)).thenReturn(acceptHeader);
        try (Response response = call.apply(fileFormatResource, httpHeadersMock)) {
            return response.getStatus();
        }
    }
}
