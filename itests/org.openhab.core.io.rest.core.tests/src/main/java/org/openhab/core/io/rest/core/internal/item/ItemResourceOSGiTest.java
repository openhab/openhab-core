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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.collection.IsCollectionWithSize.hasSize;
import static org.hamcrest.core.IsIterableContaining.hasItems;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.hamcrest.Matcher;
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
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.ItemProvider;
import org.openhab.core.items.ManagedItemProvider;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataProvider;
import org.openhab.core.items.dto.GroupItemDTO;
import org.openhab.core.items.dto.MetadataDTO;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.items.DimmerItem;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.test.java.JavaOSGiTest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;

/**
 * @author Henning Treu - Initial contribution
 * @author Kai Kreuzer - Verify state and command routing through the event bus
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ItemResourceOSGiTest extends JavaOSGiTest {

    private static final String ITEM_NAME1 = "Item1";
    private static final String ITEM_NAME2 = "Item2";
    private static final String ITEM_NAME3 = "Item3";
    private static final String ITEM_NAME4 = "Item4";
    private static final String ITEM_LABEL4 = "Test äöüß";

    private @NonNullByDefault({}) GenericItem item1;
    private @NonNullByDefault({}) GenericItem item2;
    private @NonNullByDefault({}) GenericItem item3;
    private @NonNullByDefault({}) GenericItem item4;

    private @NonNullByDefault({}) ItemResource itemResource;
    private @NonNullByDefault({}) ManagedItemProvider managedItemProvider;

    private @Mock @NonNullByDefault({}) HttpHeaders httpHeadersMock;
    private @Mock @NonNullByDefault({}) ItemProvider itemProviderMock;
    private @Mock @NonNullByDefault({}) UriBuilder uriBuilderMock;
    private @Mock @NonNullByDefault({}) UriInfo uriInfoMock;
    private @Mock @NonNullByDefault({}) Request request;
    private @Mock @NonNullByDefault({}) SecurityContext securityContextMock;

    @BeforeEach
    public void beforeEach() {
        registerVolatileStorageService();

        itemResource = getService(RESTResource.class, ItemResource.class);
        assertNotNull(itemResource);

        managedItemProvider = getService(ManagedItemProvider.class);
        assertNotNull(managedItemProvider);

        item1 = new SwitchItem(ITEM_NAME1);
        item2 = new SwitchItem(ITEM_NAME2);
        item3 = new DimmerItem(ITEM_NAME3);
        item4 = new StringItem(ITEM_NAME4);

        when(itemProviderMock.getAll()).thenReturn(List.of(item1, item2, item3, item4));
        registerService(itemProviderMock);

        when(uriBuilderMock.build(any())).thenReturn(URI.create(""));
        when(uriBuilderMock.path(anyString())).thenReturn(uriBuilderMock);

        when(uriInfoMock.getAbsolutePathBuilder()).thenReturn(uriBuilderMock);
        when(uriInfoMock.getBaseUriBuilder()).thenReturn(uriBuilderMock);
        when(uriInfoMock.getPath()).thenReturn("");

        when(httpHeadersMock.getHeaderString(anyString())).thenReturn(null);
    }

    @Test
    public void shouldReturnUnicodeItems() throws IOException {
        item4.setLabel(ITEM_LABEL4);

        Response response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, null, null, false,
                false, null, false, securityContextMock);
        assertThat(readItemLabelsFromResponse(response), hasItems(ITEM_LABEL4));
    }

    @Test
    public void shouldReturnUnicodeItem() throws IOException {
        item4.setLabel(ITEM_LABEL4);

        Response response = itemResource.getItemByName(uriInfoMock, httpHeadersMock, null, null, true, false,
                ITEM_NAME4, securityContextMock);
        assertThat(readItemLabelsFromResponse(response), hasItems(ITEM_LABEL4));
    }

    @Test
    public void shouldRejectInvalidStateAndExposeAcceptedState() {
        SecurityContext securityContext = mock(SecurityContext.class);
        assertEquals(Status.NOT_FOUND.getStatusCode(),
                itemResource.putItemStatePlain(null, null, "MissingItem", "ON", null, securityContext).getStatus());
        assertEquals(Status.BAD_REQUEST.getStatusCode(),
                itemResource.putItemStatePlain(null, null, ITEM_NAME1, "invalid", null, securityContext).getStatus());

        assertEquals(Status.ACCEPTED.getStatusCode(),
                itemResource.putItemStatePlain(null, null, ITEM_NAME1, "ON", null, securityContext).getStatus());
        waitForAssert(() -> {
            try (Response response = itemResource.getPlainItemState(ITEM_NAME1)) {
                assertEquals(Status.OK.getStatusCode(), response.getStatus());
                assertEquals("ON", response.getEntity());
            }
        }, 15_000, 50);
    }

    @Test
    public void shouldRejectNumberWithHugeExponent() {
        managedItemProvider.add(new NumberItem("Number"));
        SecurityContext securityContext = mock(SecurityContext.class);

        for (String value : List.of("1E20000", "1E-20000", "1E20000000", "1E-300000000")) {
            assertEquals(Status.BAD_REQUEST.getStatusCode(),
                    itemResource.putItemStatePlain(null, null, "Number", value, null, securityContext).getStatus());
            assertEquals(Status.BAD_REQUEST.getStatusCode(),
                    itemResource.postItemCommandPlain(null, "Number", value, null, securityContext).getStatus());
        }

        assertEquals(Status.ACCEPTED.getStatusCode(),
                itemResource.putItemStatePlain(null, null, "Number", "1.5E3", null, securityContext).getStatus());
        waitForAssert(() -> {
            try (Response response = itemResource.getPlainItemState("Number")) {
                assertEquals(Status.OK.getStatusCode(), response.getStatus());
                assertEquals("1500", response.getEntity());
            }
        }, 15_000, 50);
    }

    @Test
    public void shouldPublishToggleCommandWithHeaderSource() throws Exception {
        item1.setState(OnOffType.ON);
        SecurityContext securityContext = mock(SecurityContext.class);
        when(securityContext.getUserPrincipal()).thenReturn(() -> "tester");
        CompletableFuture<ItemCommandEvent> commandReceived = new CompletableFuture<>();
        registerService(new EventSubscriber() {
            @Override
            public Set<String> getSubscribedEventTypes() {
                return Set.of(ItemCommandEvent.TYPE);
            }

            @Override
            public void receive(Event event) {
                if (event instanceof ItemCommandEvent command && ITEM_NAME1.equals(command.getItemName())) {
                    commandReceived.complete(command);
                }
            }
        });

        assertEquals(Status.BAD_REQUEST.getStatusCode(),
                itemResource.postItemCommandPlain("test-client", ITEM_NAME1, "invalid", "query-source", securityContext)
                        .getStatus());
        assertEquals(Status.OK.getStatusCode(),
                itemResource.postItemCommandPlain("test-client", ITEM_NAME1, "toggle", "query-source", securityContext)
                        .getStatus());
        ItemCommandEvent command = commandReceived.get(15, TimeUnit.SECONDS);
        assertEquals(OnOffType.OFF, command.getItemCommand());
        assertEquals(AbstractEvent.buildDelegatedSource("test-client", "org.openhab.core.io.rest", "tester"),
                command.getSource());
    }

    @Test
    public void shouldFilterItemsByTag() throws Exception {
        item1.addTag("Tag1");
        item2.addTag("Tag1");
        item2.addTag("Tag2");
        item3.addTag("Tag2");
        item4.addTag("Tag4");

        Response response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "Tag1", null,
                false, false, null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasItems(ITEM_NAME1, ITEM_NAME2));

        response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "Tag2", null, false, false,
                null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasItems(ITEM_NAME2, ITEM_NAME3));

        response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "NotExistingTag", null,
                false, false, null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasSize(0));
    }

    @Test
    public void shouldFilterItemsByType() throws Exception {
        Response response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, CoreItemFactory.SWITCH,
                null, null, false, false, null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasItems(ITEM_NAME1, ITEM_NAME2));

        response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, CoreItemFactory.DIMMER, null,
                null, false, false, null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasItems(ITEM_NAME3));

        response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, CoreItemFactory.COLOR, null, null,
                false, false, null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasSize(0));
    }

    @Test
    public void shouldAddAndRemoveTags() throws Exception {
        managedItemProvider.add(new SwitchItem("Switch"));

        Response response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "MyTag", null,
                false, false, null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasSize(0));

        itemResource.addTag("Switch", "MyTag");
        response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "MyTag", null, false, false,
                null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasSize(1));

        itemResource.removeTag("Switch", "MyTag");
        response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "MyTag", null, false, false,
                null, false, securityContextMock);
        assertThat(readItemNamesFromResponse(response), hasSize(0));
    }

    @Test
    public void shouldIncludeRequestedFieldsOnly() throws Exception {
        managedItemProvider.add(new SwitchItem("Switch"));
        itemResource.addTag("Switch", "MyTag");
        Response response = itemResource.getItems(uriInfoMock, httpHeadersMock, request, null, null, "MyTag", null,
                false, false, "type,name", false, securityContextMock);

        JsonElement result = JsonParser.parseString(toString(response.getEntity()));
        JsonElement expected = JsonParser.parseString("[{type: \"Switch\", name: \"Switch\"}]");
        assertEquals(expected, result);
    }

    @Test
    public void shouldProvideReturnCodesForTagHandling() {
        Response response = itemResource.addTag("Switch", "MyTag");
        assertThat(response.getStatus(), is(Status.NOT_FOUND.getStatusCode()));

        response = itemResource.removeTag("Switch", "MyTag");
        assertThat(response.getStatus(), is(Status.NOT_FOUND.getStatusCode()));

        unregisterService(itemProviderMock);
        when(itemProviderMock.getAll()).thenReturn(List.of(new SwitchItem("UnmanagedItem")));
        registerService(itemProviderMock);

        response = itemResource.addTag("UnmanagedItem", "MyTag");
        assertThat(response.getStatus(), is(Status.METHOD_NOT_ALLOWED.getStatusCode()));
    }

    private List<String> readItemNamesFromResponse(Response response) throws IOException {
        return findValues(toString(response.getEntity()), "name");
    }

    private List<String> readItemLabelsFromResponse(Response response) throws IOException {
        return findValues(toString(response.getEntity()), "label");
    }

    /**
     * Collects the values of all primitive members with the given key at any depth (like JsonPath {@code $..key}).
     */
    private static List<String> findValues(String json, String key) {
        List<String> values = new ArrayList<>();
        collectValues(JsonParser.parseString(json), key, values);
        return values;
    }

    private static void collectValues(JsonElement element, String key, List<String> values) {
        if (element instanceof JsonObject object) {
            if (object.get(key) instanceof JsonPrimitive value) {
                values.add(value.getAsString());
            }
            object.entrySet().forEach(entry -> collectValues(entry.getValue(), key, values));
        } else if (element instanceof JsonArray array) {
            array.forEach(child -> collectValues(child, key, values));
        }
    }

    @Test
    public void addMultipleItems() throws IOException {
        List<GroupItemDTO> itemList = new ArrayList<>();
        GroupItemDTO[] items = {};

        GroupItemDTO item1DTO = new GroupItemDTO();
        item1DTO.name = "item1";
        item1DTO.type = CoreItemFactory.SWITCH;
        item1DTO.label = "item1Label";
        itemList.add(item1DTO);

        GroupItemDTO item2DTO = new GroupItemDTO();
        item2DTO.name = "item2";
        item2DTO.type = CoreItemFactory.ROLLERSHUTTER;
        item2DTO.label = "item2Label";
        itemList.add(item2DTO);

        items = itemList.toArray(items);
        Response response = itemResource.createOrUpdateItems(items);

        List<String> statusCodes = findValues(toString(response.getEntity()), "status");

        // expect 2x created
        assertThat(statusCodes.size(), is(2));
        assertThat(statusCodes.getFirst(), is("created"));
        assertThat(statusCodes.get(1), is("created"));

        itemList.clear();

        item1DTO.label = "item1LabelNew";
        itemList.add(item1DTO);
        item2DTO.type = "WrongType";
        itemList.add(item2DTO);

        items = itemList.toArray(items);
        response = itemResource.createOrUpdateItems(items);

        statusCodes = findValues(toString(response.getEntity()), "status");

        // expect error and updated
        assertThat(statusCodes.size(), is(2));
        assertThat(statusCodes.getFirst(), is("error"));
        assertThat(statusCodes.get(1), is("updated"));
    }

    @Test
    public void testMetadata() {
        MetadataDTO dto = new MetadataDTO();
        dto.value = "some value";

        assertEquals(201, itemResource.addMetadata(ITEM_NAME1, "namespace", dto).getStatus());
        assertEquals(200, itemResource.removeMetadata(ITEM_NAME1, "namespace").getStatus());
        assertEquals(404, itemResource.removeMetadata(ITEM_NAME1, "namespace").getStatus());

        assertEquals(201, itemResource.addMetadata(ITEM_NAME1, "namespace", dto).getStatus());
        assertEquals(200, itemResource.removeAllMetadata(ITEM_NAME1).getStatus());
        assertEquals(404, itemResource.removeMetadata(ITEM_NAME1, "namespace").getStatus());
    }

    @Test
    public void testAddMetadataNonExistingItem() {
        MetadataDTO dto = new MetadataDTO();
        dto.value = "some value";
        Response response = itemResource.addMetadata("nonExisting", "foo", dto);
        assertEquals(404, response.getStatus());
    }

    @Test
    public void testAddMetadataValueEmpty() {
        MetadataDTO dto = new MetadataDTO();
        dto.value = "";
        Response response = itemResource.addMetadata(ITEM_NAME1, "foo", dto);
        assertEquals(201, response.getStatus());
    }

    @Test
    public void testAddMetadataValueNull() {
        MetadataDTO dto = new MetadataDTO();
        dto.value = null;
        Response response = itemResource.addMetadata(ITEM_NAME1, "foo", dto);
        assertEquals(201, response.getStatus());
    }

    @Test
    public void testAddMetadataUpdate() {
        MetadataDTO dto = new MetadataDTO();
        dto.value = "some value";
        assertEquals(201, itemResource.addMetadata(ITEM_NAME1, "namespace", dto).getStatus());
        MetadataDTO dto2 = new MetadataDTO();
        dto2.value = "new value";
        assertEquals(200, itemResource.addMetadata(ITEM_NAME1, "namespace", dto2).getStatus());
    }

    @Test
    public void testAddMetadataUnmanagedReservedNamespace() {
        MetadataDTO dto = new MetadataDTO();
        dto.value = "some value";

        MetadataProvider provider = mock(MetadataProvider.class);
        when(provider.getReservedNamespaces()).thenReturn(Set.of("semantics"));
        when(provider.getAll())
                .thenReturn(Set.of(new Metadata(new MetadataKey("semantics", ITEM_NAME1), "some value", null)));
        registerService(provider);

        assertEquals(405, itemResource.addMetadata(ITEM_NAME1, "semantics", dto).getStatus());
    }

    @Test
    public void testRemoveAllMetadataNonExistingItem() {
        Response response = itemResource.removeAllMetadata("nonExisting");
        assertEquals(404, response.getStatus());
    }

    @Test
    public void testRemoveMetadataNonExistingItem() {
        Response response = itemResource.removeMetadata("nonExisting", "anything");
        assertEquals(404, response.getStatus());
    }

    @Test
    public void testRemoveMetadataNonExistingNamespace() {
        Response response = itemResource.removeMetadata(ITEM_NAME1, "anything");
        assertEquals(404, response.getStatus());
    }

    @Test
    public void testRemoveMetadataUnmanagedMetadata() {
        MetadataProvider provider = mock(MetadataProvider.class);
        when(provider.getAll())
                .thenReturn(Set.of(new Metadata(new MetadataKey("namespace", ITEM_NAME1), "some value", null)));
        registerService(provider);

        Response response = itemResource.removeMetadata(ITEM_NAME1, "namespace");
        assertEquals(405, response.getStatus());
    }

    @Test
    public void testRemoveMetadataUnmanagedReservedNamespace() {
        MetadataProvider provider = mock(MetadataProvider.class);
        when(provider.getReservedNamespaces()).thenReturn(Set.of("semantics"));
        when(provider.getAll())
                .thenReturn(Set.of(new Metadata(new MetadataKey("semantics", ITEM_NAME1), "some value", null)));
        registerService(provider);

        assertEquals(405, itemResource.removeMetadata(ITEM_NAME1, "semantics").getStatus());
    }

    @SuppressWarnings("unused")
    private static Stream<Arguments> findTagTestSource() {
        return Stream.of( //
                Arguments.of(ITEM_NAME3, "Location", hasItems(ITEM_NAME1)), // super-class of set tag
                Arguments.of(ITEM_NAME3, "HVAC", hasItems(ITEM_NAME2)), // tag
                Arguments.of(ITEM_NAME3, "Point", hasItems(ITEM_NAME3)), // self
                Arguments.of(ITEM_NAME3, "NotATag", null), // invalid tag
                Arguments.of(ITEM_NAME3, "Outdoor", null) // valid tag, not present
        );
    }

    @ParameterizedTest
    @MethodSource("findTagTestSource")
    public void findTagTest(String itemName, String semanticClassName, @Nullable Matcher<Iterable<String>> matcher)
            throws IOException {
        // setup test: item1 has the location, item2 the equipment, item3 is the point
        item1.addTag("Office");
        item2.addTag("HVAC");
        item2.addGroupName(ITEM_NAME1);
        item3.addTag("Point");
        item3.addGroupName(ITEM_NAME2);

        // do test
        Response response = itemResource.getSemanticItem(uriInfoMock, httpHeadersMock, null, itemName,
                semanticClassName, securityContextMock);
        if (matcher != null) {
            assertThat(readItemNamesFromResponse(response), matcher);
        } else {
            assertThat(response.getStatus(), is(404));
        }
    }

    public String toString(Object entity) throws IOException {
        byte[] bytes;
        if (entity instanceof StreamingOutput streaming) {
            try (ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                streaming.write(buffer);
                bytes = buffer.toByteArray();
            }
        } else {
            bytes = ((InputStream) entity).readAllBytes();
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
