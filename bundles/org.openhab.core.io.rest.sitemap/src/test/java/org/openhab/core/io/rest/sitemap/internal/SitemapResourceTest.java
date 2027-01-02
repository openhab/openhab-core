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
package org.openhab.core.io.rest.sitemap.internal;

import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.collection.IsCollectionWithSize.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.Role;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.sitemap.SitemapSubscriptionService;
import org.openhab.core.io.rest.sitemap.internal.JerseyResponseBuilderUtils.JerseyResponseBuilderDTO;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.events.ItemEvent;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.service.StateDescriptionService;
import org.openhab.core.sitemap.Condition;
import org.openhab.core.sitemap.Group;
import org.openhab.core.sitemap.Rule;
import org.openhab.core.sitemap.Sitemap;
import org.openhab.core.sitemap.Widget;
import org.openhab.core.sitemap.dto.SitemapDefinitionDTO;
import org.openhab.core.sitemap.internal.SitemapImpl;
import org.openhab.core.sitemap.registry.ManagedSitemapProvider;
import org.openhab.core.sitemap.registry.SitemapFactory;
import org.openhab.core.sitemap.registry.SitemapRegistry;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescriptionFragmentBuilder;
import org.openhab.core.ui.items.ItemUIRegistry;
import org.openhab.core.ui.items.ItemUIRegistry.WidgetLabelSource;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Test aspects of the {@link SitemapResource}.
 *
 * @author Henning Treu - Initial contribution
 * @author Laurent Garnier - Extended tests for static icon and icon based on conditional rules
 * @author Mark Herwege - Implement sitemap registry
 * @author Dan Cunningham - Tests for admin-only definitions and transformation patterns
 * @author Holger Friedrich - Test for the initial event of the sitemap event stream
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class SitemapResourceTest extends JavaTest {

    private static final int STATE_UPDATE_WAIT_TIME = 100;

    private static final String ITEM_NAME = "itemName";

    private static final String ITEM_LABEL = "item label";
    private static final String SITEMAP_PATH = "/sitemaps";
    private static final String SITEMAP_NAME = "defaultSitemap";
    private static final String SITEMAP_TITLE = "Default Sitemap";
    private static final String VISIBILITY_RULE_ITEM_NAME = "visibilityRuleItem";
    private static final String LABEL_COLOR_ITEM_NAME = "labelColorItemName";
    private static final String VALUE_COLOR_ITEM_NAME = "valueColorItemName";
    private static final String ICON_COLOR_ITEM_NAME = "iconColorItemName";
    private static final String ICON_ITEM_NAME = "iconItemName";
    private static final String COMMAND_CONFIRM_ITEM_NAME = "commandConfirmItemName";
    private static final String WIDGET1_LABEL = "widget 1";
    private static final String WIDGET3_LABEL = "widget 3";
    private static final String GROUP_LABEL = "frame";
    private static final String WIDGET4_LABEL = "widget 4";
    private static final String WIDGET1_ID = "00";
    private static final String WIDGET2_ID = "01";
    private static final String WIDGET3_ID = "02";
    private static final String FRAME_ID = "03";
    private static final String WIDGET4_ID = "04";
    private static final String WIDGET1_ICON = "icon1";
    private static final String WIDGET2_ICON = "icon2";
    private static final String WIDGET3_ICON = "icon3";
    private static final String GROUP_ICON = "frame";
    private static final String WIDGET4_ICON = "icon4";
    private static final String CLIENT_IP = "127.0.0.1";

    private SitemapResource sitemapResource;
    private SitemapSubscriptionService subscriptions;
    private GenericItem item;
    private GenericItem visibilityRuleItem;
    private GenericItem labelColorItem;
    private GenericItem valueColorItem;
    private GenericItem iconColorItem;
    private GenericItem iconItem;
    private GenericItem commandConfirmItem;

    private @Mock HttpHeaders headersMock;
    private @Mock Sitemap defaultSitemapMock;
    private @Mock ItemUIRegistry itemUIRegistryMock;
    private @Mock TimeZoneProvider timeZoneProviderMock;
    private @Mock LocaleService localeServiceMock;
    private @Mock HttpServletRequest requestMock;
    private @Mock SitemapFactory sitemapFactory;
    private @Mock SitemapRegistry sitemapRegistryMock;
    private @Mock ManagedSitemapProvider managedSitemapProviderMock;
    private @Mock UriInfo uriInfoMock;
    private @Mock BundleContext bundleContextMock;

    private List<Widget> widgets = new ArrayList<>();

    @BeforeEach
    public void setup() throws Exception {
        subscriptions = new SitemapSubscriptionService(Collections.emptyMap(), itemUIRegistryMock, sitemapRegistryMock,
                timeZoneProviderMock, bundleContextMock);

        sitemapResource = new SitemapResource(itemUIRegistryMock, sitemapFactory, sitemapRegistryMock,
                managedSitemapProviderMock, localeServiceMock, timeZoneProviderMock, subscriptions);

        when(uriInfoMock.getAbsolutePathBuilder()).thenReturn(UriBuilder.fromPath(SITEMAP_PATH));
        when(uriInfoMock.getBaseUriBuilder()).thenReturn(UriBuilder.fromPath(SITEMAP_PATH));
        sitemapResource.uriInfo = uriInfoMock;

        when(requestMock.getRemoteAddr()).thenReturn(CLIENT_IP);
        sitemapResource.request = requestMock;

        item = new TestItem(ITEM_NAME);
        visibilityRuleItem = new TestItem(VISIBILITY_RULE_ITEM_NAME);
        labelColorItem = new TestItem(LABEL_COLOR_ITEM_NAME);
        valueColorItem = new TestItem(VALUE_COLOR_ITEM_NAME);
        iconColorItem = new TestItem(ICON_COLOR_ITEM_NAME);
        iconItem = new TestItem(ICON_ITEM_NAME);
        commandConfirmItem = new TestItem(COMMAND_CONFIRM_ITEM_NAME);

        when(localeServiceMock.getLocale(null)).thenReturn(Locale.US);

        configureSitemapRegistryMock();
        configureSitemapMock();

        widgets = initSitemapWidgetsWithSubpages();
        configureItemUIRegistry(PercentType.HUNDRED, OnOffType.ON);
    }

    @Test
    public void sitemapEventStreamStartsWithComment() {
        OutboundSseEvent comment = mock(OutboundSseEvent.class);
        OutboundSseEvent.Builder builder = configureSse(comment);
        SseEventSink sink = mock(SseEventSink.class);
        when(sink.send(any())).thenReturn(CompletableFuture.completedFuture(null));

        String subscriptionId = createSubscription();
        sitemapResource.getSitemapEvents(sink, mock(HttpServletResponse.class), subscriptionId, SITEMAP_NAME);

        // Jersey commits the response, with the headers of the response filters (CORS), only with the first event.
        verify(builder).comment(any());
        verify(sink).send(argThat(event -> event == comment));
    }

    @Test
    public void subscriptionIsKeptUntilItsLastSinkIsRemoved() {
        doReturn(mock(ServiceRegistration.class)).when(bundleContextMock)
                .registerService(eq(EventSubscriber.class.getName()), any(), any());
        configureSse(mock(OutboundSseEvent.class));
        SseEventSink activeSink = mock(SseEventSink.class);
        when(activeSink.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        SseEventSink failingSink = mock(SseEventSink.class);
        when(failingSink.send(any())).thenReturn(CompletableFuture.failedFuture(new IOException("closed")));
        ServerAliveEvent aliveEvent = new ServerAliveEvent();
        aliveEvent.sitemapName = SITEMAP_NAME;

        String subscriptionId = createSubscription();
        sitemapResource.getSitemapEvents(activeSink, mock(HttpServletResponse.class), subscriptionId, SITEMAP_NAME);
        sitemapResource.getSitemapEvents(failingSink, mock(HttpServletResponse.class), subscriptionId, SITEMAP_NAME);

        verify(failingSink).close();
        assertThat(subscriptions.exists(subscriptionId), is(true));
        clearInvocations(activeSink);
        sitemapResource.onEvent(aliveEvent);
        verify(activeSink).send(any());

        when(activeSink.isClosed()).thenReturn(true);
        sitemapResource.onEvent(aliveEvent);
        assertThat(subscriptions.exists(subscriptionId), is(false));
    }

    private OutboundSseEvent.Builder configureSse(OutboundSseEvent event) {
        OutboundSseEvent.Builder builder = mock(OutboundSseEvent.Builder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(event);
        Sse sse = mock(Sse.class);
        when(sse.newEventBuilder()).thenReturn(builder);
        sitemapResource.sse = sse;
        return builder;
    }

    private String createSubscription() {
        JerseyResponseBuilderDTO created = (JerseyResponseBuilderDTO) sitemapResource.createEventSubscription();
        String location = (String) created.context.headers.get("Location").getFirst();
        return location.substring(location.lastIndexOf('/') + 1);
    }

    @Test
    public void whenGetSitemapsDefinitionShouldSetEditableFlag() {
        // sitemapRegistryMock.getAll() already returns Set.of(defaultSitemapMock) via configureSitemapRegistryMock
        // This test will have that sitemap be a managed sitemap
        when(managedSitemapProviderMock.get(SITEMAP_NAME)).thenReturn(new SitemapImpl(SITEMAP_NAME));

        Response resp = sitemapResource.getSitemapsDefinition();
        assertThat(resp.getStatus(), is(200));

        @SuppressWarnings("unchecked")
        List<EnrichedSitemapDefinitionDTO> body = (List<EnrichedSitemapDefinitionDTO>) resp.getEntity();
        assertThat(body, hasSize(1));
        assertThat(body.get(0).name, is(SITEMAP_NAME));
        assertThat(body.get(0).editable, is(true));
    }

    @Test
    public void sitemapDefinitionsAreOnlyForAdministrators() throws NoSuchMethodException {
        assertThat(rolesAllowed(SitemapResource.class.getMethod("getSitemapsDefinition")), is(List.of(Role.ADMIN)));
        assertThat(
                rolesAllowed(SitemapResource.class.getMethod("getSitemapDefinition", HttpHeaders.class, String.class)),
                is(List.of(Role.ADMIN)));
        assertThat(rolesAllowed(SitemapResource.class.getMethod("getSitemaps")), hasItem(Role.USER));
    }

    @Test
    public void whenGetSitemapDefinitionNotFoundShouldReturn404() {
        when(sitemapRegistryMock.get("noexist")).thenReturn(null);
        Response resp = sitemapResource.getSitemapDefinition(headersMock, "noexist");
        assertThat(resp.getStatus(), is(Response.Status.NOT_FOUND.getStatusCode()));
    }

    @Test
    public void whenCreateOrUpdateSitemapNullBodyShouldReturnBadRequest() {
        Object resp = sitemapResource.createOrUpdateSitemap(headersMock, "any", null);
        assertThat(((Response) resp).getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
    }

    @Test
    public void whenCreateOrUpdateSitemapNameMismatchShouldReturnBadRequest() {
        SitemapDefinitionDTO dto = new SitemapDefinitionDTO();
        dto.name = "other";
        Object resp = sitemapResource.createOrUpdateSitemap(headersMock, "pathName", dto);
        assertThat(((Response) resp).getStatus(), is(Response.Status.BAD_REQUEST.getStatusCode()));
    }

    @Test
    public void whenCreateOrUpdateSitemapCreateNewShouldAddManagedSitemap() {
        SitemapDefinitionDTO dto = new SitemapDefinitionDTO();
        dto.name = "s1";

        when(sitemapRegistryMock.get("s1")).thenReturn(null);
        when(sitemapFactory.createSitemap("s1")).thenReturn(new SitemapImpl("s1"));

        Object respObj = sitemapResource.createOrUpdateSitemap(headersMock, "s1", dto);
        Response resp = (Response) respObj;
        assertThat(resp.getStatus(), is(Response.Status.CREATED.getStatusCode()));

        verify(managedSitemapProviderMock, times(1)).add(any());
    }

    @Test
    public void whenCreateOrUpdateSitemapUpdateManagedShouldUpdateManagedSitemap() {
        SitemapDefinitionDTO dto = new SitemapDefinitionDTO();
        dto.name = "s2";

        when(sitemapRegistryMock.get("s2")).thenReturn(mock(Sitemap.class));
        when(managedSitemapProviderMock.get("s2")).thenReturn(mock(Sitemap.class));
        when(sitemapFactory.createSitemap("s2")).thenReturn(new SitemapImpl("s2"));

        Object respObj = sitemapResource.createOrUpdateSitemap(headersMock, "s2", dto);
        Response resp = (Response) respObj;
        assertThat(resp.getStatus(), is(Response.Status.OK.getStatusCode()));

        verify(managedSitemapProviderMock, times(1)).update(any());
    }

    @Test
    public void whenRemoveSitemapNotFoundShouldReturn404() {
        when(sitemapRegistryMock.get("xyz")).thenReturn(null);
        Response resp = sitemapResource.removeSitemap("xyz");
        assertThat(resp.getStatus(), is(Response.Status.NOT_FOUND.getStatusCode()));
    }

    @Test
    public void whenRemoveSitemapNotManagedShouldReturnMethodNotAllowed() {
        Sitemap sitemap = mock(Sitemap.class);
        when(sitemapRegistryMock.get("sdel")).thenReturn(sitemap);
        when(managedSitemapProviderMock.remove("sdel")).thenReturn(null);

        Response resp = sitemapResource.removeSitemap("sdel");
        assertThat(resp.getStatus(), is(Response.Status.METHOD_NOT_ALLOWED.getStatusCode()));
        verify(managedSitemapProviderMock, times(1)).remove("sdel");
    }

    @Test
    public void whenRemoveSitemapManagedShouldReturnOk() {
        Sitemap sitemap = mock(Sitemap.class);
        when(sitemapRegistryMock.get("sdel2")).thenReturn(sitemap);
        when(managedSitemapProviderMock.remove("sdel2")).thenReturn(sitemap);

        Response resp = sitemapResource.removeSitemap("sdel2");
        assertThat(resp.getStatus(), is(Response.Status.OK.getStatusCode()));
        verify(managedSitemapProviderMock, times(1)).remove("sdel2");
    }

    @Test
    public void whenSitemapsAreProvidedShouldReturnSitemapBeans() {
        Response sitemaps = sitemapResource.getSitemaps();

        assertThat((Collection<?>) sitemaps.getEntity(), hasSize(1));

        @SuppressWarnings("unchecked")
        SitemapDTO dto = ((Collection<SitemapDTO>) sitemaps.getEntity()).iterator().next();
        assertThat(dto.name, is(SITEMAP_NAME));
        assertThat(dto.link, is(SITEMAP_PATH + "/" + SITEMAP_NAME));
    }

    @Test
    public void whenLongPollingWholeSitemapShouldObserveAllItems() throws ItemNotFoundException {
        configureItemUIRegistryWithSubpages(PercentType.HUNDRED, OnOffType.ON, OpenClosedType.OPEN);

        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(item.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getSitemapData(headersMock, null, "long-polling", SITEMAP_NAME, null,
                false);

        SitemapDTO sitemapDTO = (SitemapDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(sitemapDTO.homepage.timeout, is(false));
    }

    @Test
    public void whenLongPollingSpecificPageMustNotObserveAllItems() throws ItemNotFoundException {
        configureItemUIRegistryWithSubpages(PercentType.HUNDRED, OnOffType.ON, OpenClosedType.OPEN);

        // TODO it would be cooler to not wait 30s in this test because SitemapResource has that hardcoded timeout

        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(item.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(pageDTO.timeout, is(true));
    }

    @Test
    public void whenLongPollingShouldObserveItems() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(item.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(pageDTO.timeout, is(false));
    }

    @Test
    public void whenLongPollingShouldObserveItemsFromRules() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(visibilityRuleItem.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(pageDTO.timeout, is(false));
    }

    @Test
    public void whenLongPollingShouldObserveItemsFromLabelColorConditions() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(labelColorItem.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(pageDTO.timeout, is(false));
    }

    @Test
    public void whenLongPollingShouldObserveItemsFromValueColorConditions() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(valueColorItem.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        assertThat(pageDTO.timeout, is(false)); // assert that the item state change did trigger the blocking method to
                                                // return
    }

    @Test
    public void whenLongPollingShouldObserveItemsFromIconColorConditions() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(iconColorItem.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        assertThat(pageDTO.timeout, is(false)); // assert that the item state change did trigger the blocking method to
                                                // return
    }

    @Test
    public void whenLongPollingShouldObserveItemsFromIconConditions() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(iconItem.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(pageDTO.timeout, is(false));
    }

    @Test
    public void whenLongPollingShouldObserveItemsFromConfirmCmdConditions() {
        ItemEvent itemEvent = mock(ItemEvent.class);
        when(itemEvent.getItemName()).thenReturn(commandConfirmItem.getName());
        executeWithDelay(() -> sitemapResource.receive(itemEvent));

        Response response = sitemapResource.getPageData(headersMock, null, "long-polling", SITEMAP_NAME, SITEMAP_NAME,
                null, false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        // assert that the item state change did trigger the blocking method to return
        assertThat(pageDTO.timeout, is(false));
    }

    private static void executeWithDelay(Runnable executionWithDelay) {
        new Thread(() -> {
            try {
                // wait for the #getPageData call and listeners to attach to the item
                Thread.sleep(STATE_UPDATE_WAIT_TIME);
                executionWithDelay.run();
            } catch (InterruptedException e) {
            }
        }).start();
    }

    @Test
    public void whenGetPageDataShouldReturnPageBean() throws ItemNotFoundException {
        item.setState(new PercentType(50));
        configureItemUIRegistry(item.getState(), OnOffType.ON);

        Response response = sitemapResource.getPageData(headersMock, null, null, SITEMAP_NAME, SITEMAP_NAME, null,
                false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        assertThat(pageDTO.id, is(SITEMAP_NAME));
        assertThat(pageDTO.title, is(SITEMAP_TITLE));
        assertThat(pageDTO.leaf, is(true));
        assertThat(pageDTO.timeout, is(false));

        assertThat(pageDTO.widgets, notNullValue());
        assertThat((Collection<?>) pageDTO.widgets, hasSize(3));

        assertThat(pageDTO.widgets.getFirst().widgetId, is(WIDGET1_ID));
        assertThat(pageDTO.widgets.getFirst().label, is(WIDGET1_LABEL));
        assertThat(pageDTO.widgets.getFirst().labelSource, is("SITEMAP_WIDGET"));
        assertThat(pageDTO.widgets.getFirst().labelcolor, is("GREEN"));
        assertThat(pageDTO.widgets.getFirst().valuecolor, is("BLUE"));
        assertThat(pageDTO.widgets.getFirst().iconcolor, is("ORANGE"));
        assertThat(pageDTO.widgets.getFirst().icon, is(WIDGET1_ICON));
        assertThat(pageDTO.widgets.getFirst().staticIcon, is(true));
        assertThat(pageDTO.widgets.getFirst().state, nullValue());
        assertThat(pageDTO.widgets.getFirst().item, notNullValue());
        assertThat(pageDTO.widgets.getFirst().item.name, is(ITEM_NAME));
        assertThat(pageDTO.widgets.getFirst().item.state, is("50"));

        assertThat(pageDTO.widgets.get(1).widgetId, is(WIDGET2_ID));
        assertThat(pageDTO.widgets.get(1).label, is(ITEM_LABEL));
        assertThat(pageDTO.widgets.get(1).labelSource, is("ITEM_LABEL"));
        assertThat(pageDTO.widgets.get(1).labelcolor, nullValue());
        assertThat(pageDTO.widgets.get(1).valuecolor, nullValue());
        assertThat(pageDTO.widgets.get(1).iconcolor, nullValue());
        assertThat(pageDTO.widgets.get(1).icon, is(WIDGET2_ICON));
        assertThat(pageDTO.widgets.get(1).staticIcon, is(false));
        assertThat(pageDTO.widgets.get(1).state, is("ON"));
        assertThat(pageDTO.widgets.get(1).item, notNullValue());
        assertThat(pageDTO.widgets.get(1).item.name, is(ITEM_NAME));
        assertThat(pageDTO.widgets.get(1).item.state, is("50"));

        assertThat(pageDTO.widgets.get(2).widgetId, is(WIDGET3_ID));
        assertThat(pageDTO.widgets.get(2).label, is(WIDGET3_LABEL));
        assertThat(pageDTO.widgets.get(2).labelcolor, nullValue());
        assertThat(pageDTO.widgets.get(2).valuecolor, nullValue());
        assertThat(pageDTO.widgets.get(2).iconcolor, nullValue());
        assertThat(pageDTO.widgets.get(2).icon, is(WIDGET3_ICON));
        assertThat(pageDTO.widgets.get(2).staticIcon, is(true));
        assertThat(pageDTO.widgets.get(2).state, is("ON"));
        assertThat(pageDTO.widgets.get(2).item, notNullValue());
        assertThat(pageDTO.widgets.get(2).item.name, is(ITEM_NAME));
        assertThat(pageDTO.widgets.get(2).item.state, is("50"));
    }

    @Test
    public void whenGetPageDataShouldNotReturnTransformationPattern() throws ItemNotFoundException {
        String inlineScriptPattern = "JS(|'pk-secret' + input):%s";
        StateDescriptionService stateDescriptionServiceMock = mock(StateDescriptionService.class);
        when(stateDescriptionServiceMock.getStateDescription(eq(ITEM_NAME), any())).thenReturn(
                StateDescriptionFragmentBuilder.create().withPattern(inlineScriptPattern).build().toStateDescription());
        item.setStateDescriptionService(stateDescriptionServiceMock);
        item.setState(new PercentType(50));
        configureItemUIRegistry(item.getState(), OnOffType.ON);
        List<Widget> mainpageWidgets = widgets.subList(1, 4);
        when(itemUIRegistryMock.getFormatPattern(mainpageWidgets.getFirst())).thenReturn("%d %%");
        when(itemUIRegistryMock.getFormatPattern(mainpageWidgets.get(1))).thenReturn(inlineScriptPattern);
        // A pattern that ends with a line break still runs as a transformation, so it is cut too.
        when(itemUIRegistryMock.getFormatPattern(mainpageWidgets.get(2))).thenReturn(inlineScriptPattern + "\n");

        Response response = sitemapResource.getPageData(headersMock, null, null, SITEMAP_NAME, SITEMAP_NAME, null,
                false);

        PageDTO pageDTO = (PageDTO) response.getEntity();
        assertThat((Collection<?>) pageDTO.widgets, hasSize(3));
        assertThat(pageDTO.widgets.getFirst().pattern, is("%d %%"));
        assertThat(pageDTO.widgets.get(1).pattern, is("%s"));
        assertThat(pageDTO.widgets.get(2).pattern, is("%s"));
        assertThat(pageDTO.widgets.getFirst().item.stateDescription.getPattern(), is("%s"));
    }

    /**
     * Returns the roles that may call a resource method. As in the REST API's role check, a role annotation on the
     * method replaces the one on its class.
     */
    private static List<String> rolesAllowed(Method method) {
        RolesAllowed rolesAllowed = method.getAnnotation(RolesAllowed.class);
        if (rolesAllowed == null) {
            rolesAllowed = method.getDeclaringClass().getAnnotation(RolesAllowed.class);
        }
        return rolesAllowed == null ? List.of() : List.of(rolesAllowed.value());
    }

    private void configureItemUIRegistryWithSubpages(State state1, State state2, State state3)
            throws ItemNotFoundException {
        Group group1 = (Group) widgets.getFirst();
        Group group2 = (Group) widgets.get(4);

        when(itemUIRegistryMock.getChildren(defaultSitemapMock)).thenReturn(List.of(group1, group2));
        configureCommonUIRegistryMockMethods();
        List<Widget> subpage1Widgets = group1.getWidgets();

        configureItemUIRegistryForWidget(group1, FRAME_ID, GROUP_ICON, GROUP_LABEL, WidgetLabelSource.SITEMAP_WIDGET,
                true, null, null, null, null);
        when(itemUIRegistryMock.getChildren(group1)).thenReturn(subpage1Widgets);

        configureWidgetStatesPage1(state1, state2);

        List<Widget> subpage2Widgets = group2.getWidgets();

        configureItemUIRegistryForWidget(group2, FRAME_ID, GROUP_ICON, GROUP_LABEL, WidgetLabelSource.SITEMAP_WIDGET,
                true, null, null, null, null);
        when(itemUIRegistryMock.getChildren(group2)).thenReturn(subpage2Widgets);

        configureWidgetStatesPage2(state3);
    }

    private void configureItemUIRegistry(State state1, State state2) throws ItemNotFoundException {
        List<Widget> mainpageWidgets = widgets.subList(1, 4);

        when(itemUIRegistryMock.getChildren(defaultSitemapMock)).thenReturn(mainpageWidgets);
        configureCommonUIRegistryMockMethods();

        configureWidgetStatesPage1(state1, state2);
    }

    private void configureCommonUIRegistryMockMethods() throws ItemNotFoundException {
        when(itemUIRegistryMock.getItem(ITEM_NAME)).thenReturn(item);
        when(itemUIRegistryMock.getItem(VISIBILITY_RULE_ITEM_NAME)).thenReturn(visibilityRuleItem);
        when(itemUIRegistryMock.getItem(LABEL_COLOR_ITEM_NAME)).thenReturn(labelColorItem);
        when(itemUIRegistryMock.getItem(VALUE_COLOR_ITEM_NAME)).thenReturn(valueColorItem);
        when(itemUIRegistryMock.getItem(ICON_COLOR_ITEM_NAME)).thenReturn(iconColorItem);
        when(itemUIRegistryMock.getItem(ICON_ITEM_NAME)).thenReturn(iconItem);
        when(itemUIRegistryMock.getItem(COMMAND_CONFIRM_ITEM_NAME)).thenReturn(commandConfirmItem);
    }

    private void configureWidgetStatesPage1(State state1, State state2) {
        List<Widget> mainpageWidgets = widgets.subList(1, 4);
        Widget w1 = mainpageWidgets.getFirst();
        configureItemUIRegistryForWidget(w1, WIDGET1_ID, WIDGET1_ICON, WIDGET1_LABEL, WidgetLabelSource.SITEMAP_WIDGET,
                true, "GREEN", "BLUE", "ORANGE", state1);

        Widget w2 = mainpageWidgets.get(1);
        configureItemUIRegistryForWidget(w2, WIDGET2_ID, WIDGET2_ICON, ITEM_LABEL, WidgetLabelSource.ITEM_LABEL, true,
                null, null, null, state2);

        Widget w3 = mainpageWidgets.get(2);
        configureItemUIRegistryForWidget(w3, WIDGET3_ID, WIDGET3_ICON, WIDGET3_LABEL, WidgetLabelSource.SITEMAP_WIDGET,
                true, null, null, null, state2);
    }

    private void configureWidgetStatesPage2(State state3) {
        Widget w4 = widgets.get(5);
        configureItemUIRegistryForWidget(w4, WIDGET4_ID, WIDGET4_ICON, WIDGET4_LABEL, WidgetLabelSource.SITEMAP_WIDGET,
                true, null, null, null, state3);
    }

    private void configureItemUIRegistryForWidget(Widget w, String widgetId, String widgetIcon, String widgetLabel,
            WidgetLabelSource widgetLabelSource, boolean visibility, String labelColor, String valueColor,
            String iconColor, State state) {
        when(itemUIRegistryMock.getWidgetId(w)).thenReturn(widgetId);
        when(itemUIRegistryMock.getCategory(w)).thenReturn(widgetIcon);
        when(itemUIRegistryMock.getLabel(w)).thenReturn(widgetLabel);
        when(itemUIRegistryMock.getLabelSource(w)).thenReturn(widgetLabelSource);
        when(itemUIRegistryMock.getVisiblity(w)).thenReturn(visibility);
        when(itemUIRegistryMock.getLabelColor(w)).thenReturn(labelColor);
        when(itemUIRegistryMock.getValueColor(w)).thenReturn(valueColor);
        when(itemUIRegistryMock.getIconColor(w)).thenReturn(iconColor);
        when(itemUIRegistryMock.getState(w)).thenReturn(state);
    }

    private List<Widget> initSitemapWidgets() {
        // Initialize a sitemap containing 2 widgets linked to the same number item,
        // one slider and one switch,
        // which has one subpage

        // add icon rules to the mock widget:
        Class<Rule> classToMock = Rule.class;
        Rule iconRule = mock(classToMock);
        Condition condition0 = mock(Condition.class);
        when(condition0.getItem()).thenReturn(ICON_ITEM_NAME);
        List<Condition> conditions0 = new ArrayList<>();
        conditions0.add(condition0);
        when(iconRule.getConditions()).thenReturn(conditions0);
        List<Rule> iconRulesW1 = new ArrayList<>();
        iconRulesW1.add(iconRule);

        // add visibility rules to the mock widget:
        Rule visibilityRule = mock(Rule.class);
        Condition condition = mock(Condition.class);
        when(condition.getItem()).thenReturn(VISIBILITY_RULE_ITEM_NAME);
        List<Condition> conditions = new ArrayList<>();
        conditions.add(condition);
        when(visibilityRule.getConditions()).thenReturn(conditions);
        List<Rule> visibilityRulesW1 = new ArrayList<>(1);
        visibilityRulesW1.add(visibilityRule);

        // add label color conditions to the item:
        Rule labelColor = mock(Rule.class);
        Condition condition1 = mock(Condition.class);
        when(condition1.getItem()).thenReturn(LABEL_COLOR_ITEM_NAME);
        List<Condition> conditions1 = new ArrayList<>();
        conditions1.add(condition1);
        when(labelColor.getConditions()).thenReturn(conditions1);
        List<Rule> labelColorsW1 = new ArrayList<>();
        labelColorsW1.add(labelColor);

        // add value color conditions to the item:
        Rule valueColor = mock(Rule.class);
        Condition condition2 = mock(Condition.class);
        when(condition2.getItem()).thenReturn(VALUE_COLOR_ITEM_NAME);
        List<Condition> conditions2 = new ArrayList<>();
        conditions2.add(condition2);
        when(valueColor.getConditions()).thenReturn(conditions2);
        List<Rule> valueColorsW1 = new ArrayList<>();
        valueColorsW1.add(valueColor);

        // add icon color conditions to the item:
        Rule iconColor = mock(Rule.class);
        Condition condition3 = mock(Condition.class);
        when(condition3.getItem()).thenReturn(ICON_COLOR_ITEM_NAME);
        List<Condition> conditions3 = new ArrayList<>();
        conditions3.add(condition3);
        when(iconColor.getConditions()).thenReturn(conditions3);
        List<Rule> iconColorsW1 = new ArrayList<>();
        iconColorsW1.add(iconColor);

        // add confirm command conditions to the item:
        Rule confirmCmd = mock(Rule.class);
        Condition conditon4 = mock(Condition.class);
        when(conditon4.getItem()).thenReturn(COMMAND_CONFIRM_ITEM_NAME);
        List<Condition> conditions4 = new ArrayList<>();
        conditions4.add(conditon4);
        when(confirmCmd.getConditions()).thenReturn(conditions4);
        List<Rule> confirmCmdRulesW1 = new ArrayList<>();
        confirmCmdRulesW1.add(confirmCmd);

        String sliderType = "Slider";

        Widget w1 = mockWidget(iconRulesW1, visibilityRulesW1, labelColorsW1, valueColorsW1, iconColorsW1,
                confirmCmdRulesW1, sliderType, WIDGET1_LABEL, null, false);

        List<Rule> iconRules = new ArrayList<>();
        List<Rule> visibilityRules = new ArrayList<>();
        List<Rule> labelColors = new ArrayList<>();
        List<Rule> valueColors = new ArrayList<>();
        List<Rule> iconColors = new ArrayList<>();
        List<Rule> confirmCmdRules = new ArrayList<>();

        String switchType = "Switch";

        Widget w2 = mockWidget(iconRules, visibilityRules, labelColors, valueColors, iconColors, confirmCmdRules,
                switchType, null, WIDGET2_ICON, false);
        mock(Widget.class);

        Widget w3 = mockWidget(iconRules, visibilityRules, labelColors, valueColors, iconColors, confirmCmdRules,
                switchType, WIDGET3_LABEL, WIDGET3_ICON, true);

        List<Widget> widgets = new ArrayList<>(3);
        widgets.add(w1);
        widgets.add(w2);
        widgets.add(w3);
        return widgets;
    }

    private List<Widget> initSitemapWidgetsWithSubpages() {
        List<Widget> baseWidgets = initSitemapWidgets();

        String groupType = "Group";

        List<Rule> iconRules = new ArrayList<>();
        List<Rule> visibilityRules = new ArrayList<>();
        List<Rule> labelColors = new ArrayList<>();
        List<Rule> valueColors = new ArrayList<>();
        List<Rule> iconColors = new ArrayList<>();
        List<Rule> confirmCmdRules = new ArrayList<>();

        Widget group1 = mockGroup(iconRules, visibilityRules, labelColors, valueColors, iconColors, confirmCmdRules,
                groupType, GROUP_LABEL, GROUP_ICON, true, baseWidgets);

        String switchType = "Switch";

        Widget w4 = mockWidget(iconRules, visibilityRules, labelColors, valueColors, iconColors, confirmCmdRules,
                switchType, WIDGET4_LABEL, WIDGET4_ICON, true);

        Widget group2 = mockGroup(iconRules, visibilityRules, labelColors, valueColors, iconColors, confirmCmdRules,
                groupType, GROUP_LABEL, GROUP_ICON, true, new ArrayList<>(List.of(w4)));

        List<Widget> allWidgets = new ArrayList<>();
        allWidgets.add(group1);
        allWidgets.addAll(baseWidgets);
        allWidgets.add(group2);
        allWidgets.add(w4);
        return allWidgets;
    }

    private static Widget mockWidget(List<Rule> iconRules1, List<Rule> visibilityRules1, List<Rule> labelColors1,
            List<Rule> valueColors1, List<Rule> iconColors1, List<Rule> confirmCmdRules1, String widgetType,
            String widgetLabel, String widgetIcon, boolean widgetStaticIcon) {
        Widget w = mock(Widget.class);
        mockWidgetMethods(iconRules1, visibilityRules1, labelColors1, valueColors1, iconColors1, confirmCmdRules1,
                widgetType, widgetLabel, widgetIcon, widgetStaticIcon, w);
        when(w.getItem()).thenReturn(ITEM_NAME);
        return w;
    }

    private static Group mockGroup(List<Rule> iconRules1, List<Rule> visibilityRules1, List<Rule> labelColors1,
            List<Rule> valueColors1, List<Rule> iconColors1, List<Rule> confirmCmdRules1, String widgetType,
            String widgetLabel, String widgetIcon, boolean widgetStaticIcon, List<Widget> children) {
        Group w = mock(Group.class);
        mockWidgetMethods(iconRules1, visibilityRules1, labelColors1, valueColors1, iconColors1, confirmCmdRules1,
                widgetType, widgetLabel, widgetIcon, widgetStaticIcon, w);
        when(w.getWidgets()).thenReturn(children);
        return w;
    }

    private static void mockWidgetMethods(List<Rule> iconRules1, List<Rule> visibilityRules1, List<Rule> labelColors1,
            List<Rule> valueColors1, List<Rule> iconColors1, List<Rule> confirmCmdRules1, String widgetType,
            String widgetLabel, String widgetIcon, boolean widgetStaticIcon, Widget w) {
        when(w.getWidgetType()).thenReturn(widgetType);
        when(w.getLabel()).thenReturn(widgetLabel);
        when(w.getIcon()).thenReturn(widgetIcon);
        when(w.isStaticIcon()).thenReturn(widgetStaticIcon);
        when(w.getIconRules()).thenReturn(iconRules1);
        when(w.getVisibility()).thenReturn(visibilityRules1);
        when(w.getLabelColor()).thenReturn(labelColors1);
        when(w.getValueColor()).thenReturn(valueColors1);
        when(w.getIconColor()).thenReturn(iconColors1);
        when(w.getConfirmCmdRules()).thenReturn(confirmCmdRules1);
    }

    private void configureSitemapMock() {
        when(defaultSitemapMock.getName()).thenReturn(SITEMAP_NAME);
        when(defaultSitemapMock.getLabel()).thenReturn(SITEMAP_TITLE);
        when(defaultSitemapMock.getIcon()).thenReturn("");
    }

    private void configureSitemapRegistryMock() {
        when(sitemapRegistryMock.getAll()).thenReturn(Set.of(defaultSitemapMock));
        when(sitemapRegistryMock.get(SITEMAP_NAME)).thenReturn(defaultSitemapMock);
    }

    private static class TestItem extends GenericItem {

        public TestItem(String name) {
            super("Number", name);
            label = ITEM_LABEL;
        }

        @Override
        public List<Class<? extends State>> getAcceptedDataTypes() {
            return List.of();
        }

        @Override
        public List<Class<? extends Command>> getAcceptedCommandTypes() {
            return List.of();
        }
    }
}
