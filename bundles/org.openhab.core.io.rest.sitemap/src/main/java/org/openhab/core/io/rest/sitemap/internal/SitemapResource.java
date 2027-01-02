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

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.SseBroadcaster;
import org.openhab.core.io.rest.core.item.EnrichedItemDTOMapper;
import org.openhab.core.io.rest.sitemap.SitemapSubscriptionService;
import org.openhab.core.io.rest.sitemap.SitemapSubscriptionService.SitemapSubscriptionCallback;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.events.GroupItemStateChangedEvent;
import org.openhab.core.items.events.ItemEvent;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.HSBType;
import org.openhab.core.sitemap.Button;
import org.openhab.core.sitemap.Buttongrid;
import org.openhab.core.sitemap.Chart;
import org.openhab.core.sitemap.Colortemperaturepicker;
import org.openhab.core.sitemap.Condition;
import org.openhab.core.sitemap.Frame;
import org.openhab.core.sitemap.Image;
import org.openhab.core.sitemap.Input;
import org.openhab.core.sitemap.LinkableWidget;
import org.openhab.core.sitemap.Mapview;
import org.openhab.core.sitemap.Parent;
import org.openhab.core.sitemap.Rule;
import org.openhab.core.sitemap.Selection;
import org.openhab.core.sitemap.Setpoint;
import org.openhab.core.sitemap.Sitemap;
import org.openhab.core.sitemap.Slider;
import org.openhab.core.sitemap.Switch;
import org.openhab.core.sitemap.Video;
import org.openhab.core.sitemap.Webview;
import org.openhab.core.sitemap.Widget;
import org.openhab.core.sitemap.dto.MappingDTO;
import org.openhab.core.sitemap.dto.SitemapDTOMapper;
import org.openhab.core.sitemap.dto.SitemapDefinitionDTO;
import org.openhab.core.sitemap.registry.ManagedSitemapProvider;
import org.openhab.core.sitemap.registry.SitemapFactory;
import org.openhab.core.sitemap.registry.SitemapRegistry;
import org.openhab.core.transform.util.ItemDisplayStateUtil;
import org.openhab.core.types.State;
import org.openhab.core.ui.items.ItemUIRegistry;
import org.openhab.core.ui.items.ItemUIRegistry.WidgetLabelSource;
import org.openhab.core.util.ColorUtil;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * <p>
 * This class acts as a REST resource for sitemaps and provides different methods to interact with them, like retrieving
 * a list of all available sitemaps or just getting the widgets of a single page.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Chris Jackson - Initial contribution
 * @author Yordan Zhelev - Added Swagger annotations
 * @author Markus Rathgeb - Migrated to JAX-RS Whiteboard Specification
 * @author Wouter Born - Migrated to OpenAPI annotations
 * @author Laurent Garnier - Added support for icon color
 * @author Mark Herwege - Added pattern and unit fields
 * @author Laurent Garnier - Added support for new sitemap element Buttongrid
 * @author Laurent Garnier - Added icon field for mappings used for switch element
 * @author Laurent Garnier - Support added for multiple AND conditions in labelcolor/valuecolor/visibility
 * @author Laurent Garnier - New widget icon parameter based on conditional rules
 * @author Laurent Garnier - Added releaseCmd field for mappings used for switch element
 * @author Laurent Garnier - Added support for Buttongrid as container for Button elements
 * @author Laurent Garnier - Added support for new sitemap element Colortemperaturepicker
 * @author Mark Herwege - Implement sitemap registry, remove Guava dependency
 * @author Mark Herwege - Implement sitemap definition endpoints
 * @author Mark Herwege - Add support for confirmation dialog for commands
 */
@Component(service = { RESTResource.class, EventSubscriber.class })
@JakartarsResource
@JakartarsName(SitemapResource.PATH_SITEMAPS)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(SitemapResource.PATH_SITEMAPS)
@RolesAllowed({ Role.USER, Role.ADMIN })
@Tag(name = SitemapResource.PATH_SITEMAPS)
@NonNullByDefault
public class SitemapResource
        implements RESTResource, SitemapSubscriptionCallback, SseBroadcaster.Listener<SseSinkInfo>, EventSubscriber {

    private final Logger logger = LoggerFactory.getLogger(SitemapResource.class);

    public static final String PATH_SITEMAPS = "sitemaps";
    private static final String SEGMENT_EVENTS = "events";
    private static final String X_ACCEL_BUFFERING_HEADER = "X-Accel-Buffering";
    private static final String X_ATMOSPHERE_TRANSPORT_HEADER = "X-Atmosphere-Transport";

    private static final long TIMEOUT_IN_MS = 30000;

    private final ScheduledExecutorService scheduler = ThreadPoolManager
            .getScheduledPool(ThreadPoolManager.THREAD_POOL_NAME_COMMON);

    private SseBroadcaster<SseSinkInfo> broadcaster;

    @Context
    @NonNullByDefault({})
    UriInfo uriInfo;

    @Context
    @NonNullByDefault({})
    HttpServletRequest request;

    @Context
    @NonNullByDefault({})
    HttpServletResponse response;

    @Context
    @NonNullByDefault({})
    Sse sse;

    private final ItemUIRegistry itemUIRegistry;
    private final SitemapFactory sitemapFactory;
    private final SitemapRegistry sitemapRegistry;
    private final ManagedSitemapProvider managedSitemapProvider;
    private final SitemapSubscriptionService subscriptions;
    private final LocaleService localeService;
    private final TimeZoneProvider timeZoneProvider;

    private final WeakValueConcurrentHashMap<String, SseSinkInfo> knownSubscriptions = new WeakValueConcurrentHashMap<>();

    private @Nullable ScheduledFuture<?> cleanSubscriptionsJob;
    private Set<BlockingStateChangeListener> stateChangeListeners = new CopyOnWriteArraySet<>();

    @Activate
    public SitemapResource( //
            final @Reference ItemUIRegistry itemUIRegistry, //
            final @Reference SitemapFactory sitemapFactory, //
            final @Reference SitemapRegistry sitemapRegistry, //
            final @Reference ManagedSitemapProvider managedSitemapProvider, //
            final @Reference LocaleService localeService, //
            final @Reference TimeZoneProvider timeZoneProvider, //
            final @Reference SitemapSubscriptionService subscriptions) {
        this.itemUIRegistry = itemUIRegistry;
        this.sitemapFactory = sitemapFactory;
        this.sitemapRegistry = sitemapRegistry;
        this.managedSitemapProvider = managedSitemapProvider;
        this.localeService = localeService;
        this.timeZoneProvider = timeZoneProvider;
        this.subscriptions = subscriptions;

        broadcaster = new SseBroadcaster<>();
        broadcaster.addListener(this);

        // The clean SSE subscriptions job sends an ALIVE event to all subscribers. This will trigger
        // an exception when the subscriber is dead, leading to the release of the SSE subscription
        // on server side.
        // In practice, the exception occurs only after the sending of a second ALIVE event. So this
        // will require two runs of the job to release an SSE subscription.
        // The clean SSE subscriptions job is run every 5 minutes.
        cleanSubscriptionsJob = scheduler.scheduleAtFixedRate(() -> {
            logger.debug("Run clean SSE subscriptions job");
            subscriptions.checkAliveClients();
        }, 1, 2, TimeUnit.MINUTES);
    }

    @Deactivate
    protected void deactivate() {
        ScheduledFuture<?> job = cleanSubscriptionsJob;
        if (job != null && !job.isCancelled()) {
            logger.debug("Cancel clean SSE subscriptions job");
            job.cancel(true);
            cleanSubscriptionsJob = null;
        }
        broadcaster.removeListener(this);
        broadcaster.close();
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Path("/*/definition")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getSitemapDefinitions", summary = "Get all available sitemap definitions.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = EnrichedSitemapDefinitionDTO.class)))) })
    public Response getSitemapsDefinition() {
        logger.debug("Received HTTP GET request from IP {} at '{}'", request.getRemoteAddr(), uriInfo.getPath());
        Collection<EnrichedSitemapDefinitionDTO> responseObject = sitemapRegistry.getAll().stream()
                .map(SitemapDTOMapper::map).map(this::setIsEditable).toList();
        return Response.ok(responseObject).build();
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Path("/{sitemapname: [a-zA-Z_0-9]+}/definition")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getSitemapDefinitionByName", summary = "Get sitemap definition by name.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnrichedSitemapDefinitionDTO.class))),
                    @ApiResponse(responseCode = "404", description = "Sitemap not found") })
    public Response getSitemapDefinition(@Context HttpHeaders headers,
            @PathParam("sitemapname") @Parameter(description = "sitemap name") String sitemapname) {
        logger.debug("Received HTTP GET request from IP {} at '{}'.", request.getRemoteAddr(), uriInfo.getPath());
        Sitemap sitemap = getSitemap(sitemapname);
        if (sitemap == null) {
            return Response.status(Status.NOT_FOUND).build();
        }
        EnrichedSitemapDefinitionDTO responseObject = setIsEditable(SitemapDTOMapper.map(sitemap));
        return Response.ok(responseObject).build();
    }

    private EnrichedSitemapDefinitionDTO setIsEditable(SitemapDefinitionDTO dto) {
        EnrichedSitemapDefinitionDTO enrichedDto = new EnrichedSitemapDefinitionDTO(dto);
        enrichedDto.editable = managedSitemapProvider.get(dto.name) != null;
        return enrichedDto;
    }

    /**
     * Create or Update a sitemap.
     *
     * @param sitemapname the sitemap name
     * @param sitemap data.
     * @return Response configured to represent the sitemap depending on the status
     */
    @PUT
    @RolesAllowed({ Role.ADMIN })
    @Path("/{sitemapname: [a-zA-Z_0-9]+}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(operationId = "addOrUpdateSitemapInRegistry", summary = "Adds a new sitemap to the registry or updates the existing sitemap.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "Sitemap updated.", content = @Content(schema = @Schema(implementation = SitemapDefinitionDTO.class))),
                    @ApiResponse(responseCode = "201", description = "Sitemap created.", content = @Content(schema = @Schema(implementation = SitemapDefinitionDTO.class))),
                    @ApiResponse(responseCode = "400", description = "Payload invalid."),
                    @ApiResponse(responseCode = "405", description = "Sitemap not editable.") })
    public Response createOrUpdateSitemap(final @Context HttpHeaders httpHeaders,
            @PathParam("sitemapname") @Parameter(description = "sitemap name") String sitemapName,
            @Parameter(description = "sitemap data", required = true) @Nullable SitemapDefinitionDTO sitemapDTO) {
        // If we didn't get a sitemap, then return!
        if (sitemapDTO == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Sitemap payload is required.");
        } else if (sitemapDTO.name == null) {
            logger.warn("Received HTTP PUT request at '{}' with a missing sitemap name in the payload.",
                    uriInfo.getPath());
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Sitemap name in payload must not be null.");
        } else if (!sitemapName.equals(sitemapDTO.name)) {
            logger.warn(
                    "Received HTTP PUT request at '{}' with a sitemap name '{}' that does not match the one in the url.",
                    uriInfo.getPath(), sitemapDTO.name);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "Sitemap name in payload must match sitemap name in URL.");
        }

        try {
            Sitemap sitemap = SitemapDTOMapper.map(sitemapDTO, sitemapFactory);

            // Save the sitemap
            if (getSitemap(sitemapName) == null) {
                // sitemap does not yet exist, create it
                managedSitemapProvider.add(sitemap);
                return JSONResponse.createResponse(Status.CREATED, sitemapDTO, null);
            } else if (managedSitemapProvider.get(sitemapName) != null) {
                // sitemap already exists as a managed sitemap, update it
                managedSitemapProvider.update(sitemap);
                return JSONResponse.createResponse(Status.OK, SitemapDTOMapper.map(sitemap), null);
            } else {
                // Sitemap exists but cannot be updated
                logger.warn("Cannot update existing sitemap '{}', because is not managed.", sitemapName);
                return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                        "Cannot update unmanaged sitemap " + sitemapName);
            }
        } catch (IllegalArgumentException e) {
            logger.warn("Received HTTP PUT request at '{}' with an invalid sitemap: {}", uriInfo.getPath(),
                    e.getMessage());
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Sitemap invalid: " + e.getMessage());
        }
    }

    @DELETE
    @RolesAllowed({ Role.ADMIN })
    @Path("/{sitemapname: [a-zA-Z_0-9]+}")
    @Operation(operationId = "removeSitemapFromRegistry", summary = "Removes a sitemap from the registry.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK"),
                    @ApiResponse(responseCode = "404", description = "Sitemap not found."),
                    @ApiResponse(responseCode = "405", description = "Sitemap not editable.") })
    public Response removeSitemap(
            @PathParam("sitemapname") @Parameter(description = "sitemap name") String sitemapName) {
        if (getSitemap(sitemapName) == null) {
            return Response.status(Status.NOT_FOUND).build();
        }
        if (managedSitemapProvider.remove(sitemapName) == null) {
            return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                    "Cannot delete unmanaged sitemap " + sitemapName);
        }
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getSitemaps", summary = "Get all available sitemaps.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = SitemapDTO.class)))) })
    public Response getSitemaps() {
        logger.debug("Received HTTP GET request from IP {} at '{}'", request.getRemoteAddr(), uriInfo.getPath());
        Collection<SitemapDTO> responseObject = getSitemapBeans(uriInfo.getAbsolutePathBuilder().build());
        return Response.ok(responseObject).build();
    }

    @GET
    @Path("/{sitemapname: [a-zA-Z_0-9]+}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getSitemapByName", summary = "Get sitemap by name.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SitemapDTO.class))) })
    public Response getSitemapData(@Context HttpHeaders headers,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @PathParam("sitemapname") @Parameter(description = "sitemap name") String sitemapname,
            @QueryParam("includeHidden") @Parameter(description = "include hidden widgets") boolean includeHiddenWidgets) {
        final Locale locale = localeService.getLocale(language);
        logger.debug("Received HTTP GET request from IP {} at '{}'.", request.getRemoteAddr(), uriInfo.getPath());
        URI uri = uriInfo.getBaseUriBuilder().build();
        SitemapDTO responseObject = getSitemapBean(sitemapname, uri, locale, includeHiddenWidgets, false);
        return Response.ok(responseObject).build();
    }

    /**
     *
     * Subscribe to a whole sitemap (all pages at once).
     * This is not a recommended option as it incurs high traffic
     * and might pose a high load on the server, depending on the sitemap size.
     * No built-in openhab UI should use this functionality.
     *
     */
    @GET
    @Path("/{sitemapname: [a-zA-Z_0-9]+}/*")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "pollDataForSitemap", summary = "Polls the data for a whole sitemap. Not recommended due to potentially high traffic.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SitemapDTO.class))),
            @ApiResponse(responseCode = "404", description = "Sitemap with requested name does not exist"),
            @ApiResponse(responseCode = "400", description = "Invalid subscription id has been provided.") })
    public Response getSitemapData(@Context HttpHeaders headers,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @HeaderParam(X_ATMOSPHERE_TRANSPORT_HEADER) @Parameter(description = "X-Atmosphere-Transport for long polling") @Nullable String xAtmosphereTransport,
            @PathParam("sitemapname") @Parameter(description = "sitemap name") String sitemapname,
            @QueryParam("subscriptionid") @Parameter(description = "subscriptionid") @Nullable String subscriptionId,
            @QueryParam("includeHidden") @Parameter(description = "include hidden widgets") boolean includeHiddenWidgets) {
        final Locale locale = localeService.getLocale(language);
        logger.debug("Received HTTP GET request from IP {} at '{}'", request.getRemoteAddr(), uriInfo.getPath());

        if (subscriptionId != null) {
            try {
                subscriptions.updateSubscriptionLocation(subscriptionId, sitemapname, null);
            } catch (IllegalArgumentException e) {
                return JSONResponse.createErrorResponse(Response.Status.BAD_REQUEST, e.getMessage());
            }
        }

        boolean timeout = false;
        if (xAtmosphereTransport != null) {
            timeout = blockUntilChangeOccurs(sitemapname, null);
        }
        SitemapDTO responseObject = getSitemapBean(sitemapname, uriInfo.getBaseUriBuilder().build(), locale,
                includeHiddenWidgets, timeout);
        return Response.ok(responseObject).build();
    }

    @GET
    @Path("/{sitemapname: [a-zA-Z_0-9]+}/{pageid: [a-zA-Z_0-9]+}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "pollDataForPage", summary = "Polls the data for one page of a sitemap.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = PageDTO.class))),
            @ApiResponse(responseCode = "404", description = "Sitemap with requested name does not exist or page does not exist, or page refers to a non-linkable widget"),
            @ApiResponse(responseCode = "400", description = "Invalid subscription id has been provided.") })
    public Response getPageData(@Context HttpHeaders headers,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @HeaderParam(X_ATMOSPHERE_TRANSPORT_HEADER) @Parameter(description = "X-Atmosphere-Transport for long polling") @Nullable String xAtmosphereTransport,
            @PathParam("sitemapname") @Parameter(description = "sitemap name") String sitemapname,
            @PathParam("pageid") @Parameter(description = "page id") String pageId,
            @QueryParam("subscriptionid") @Parameter(description = "subscriptionid") @Nullable String subscriptionId,
            @QueryParam("includeHidden") @Parameter(description = "include hidden widgets") boolean includeHiddenWidgets) {
        final Locale locale = localeService.getLocale(language);
        logger.debug("Received HTTP GET request from IP {} at '{}'", request.getRemoteAddr(), uriInfo.getPath());

        if (subscriptionId != null) {
            try {
                subscriptions.updateSubscriptionLocation(subscriptionId, sitemapname, pageId);
            } catch (IllegalArgumentException e) {
                return JSONResponse.createErrorResponse(Response.Status.BAD_REQUEST, e.getMessage());
            }
        }

        boolean timeout = false;
        if (xAtmosphereTransport != null) {
            // Make the REST-API pseudo-compatible with openHAB 1.x
            // The client asks Atmosphere for server push functionality,
            // so we do a simply listening for changes on the appropriate items
            // The blocking has a timeout of 30 seconds. If this timeout is reached,
            // we notice this information in the response object.
            timeout = blockUntilChangeOccurs(sitemapname, pageId);
        }
        PageDTO responseObject = getPageBean(sitemapname, pageId, uriInfo.getBaseUriBuilder().build(), locale, timeout,
                includeHiddenWidgets);
        return Response.ok(responseObject).build();
    }

    /**
     * Creates a subscription for the stream of sitemap events.
     *
     * @return a subscription id
     */
    @POST
    @Path(SEGMENT_EVENTS + "/subscribe")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "createSitemapEventSubscription", summary = "Creates a sitemap event subscription.", responses = {
            @ApiResponse(responseCode = "201", description = "Subscription created."),
            @ApiResponse(responseCode = "503", description = "Subscriptions limit reached.") })
    public Object createEventSubscription() {
        logger.debug("Received HTTP POST request from IP {} at '{}'", request.getRemoteAddr(), uriInfo.getPath());

        String subscriptionId = subscriptions.createSubscription(this);
        if (subscriptionId == null) {
            return JSONResponse.createResponse(Status.SERVICE_UNAVAILABLE, null,
                    "Max number of subscriptions is reached.");
        }
        final SseSinkInfo sinkInfo = new SseSinkInfo(subscriptionId, subscriptions);
        knownSubscriptions.put(subscriptionId, sinkInfo);
        URI uri = uriInfo.getBaseUriBuilder().path(PATH_SITEMAPS).path(SEGMENT_EVENTS).path(subscriptionId).build();
        logger.debug("Client from IP {} requested new subscription => got id {}.", request.getRemoteAddr(),
                subscriptionId);

        // See https://github.com/openhab/openhab-core/issues/1216
        // return Response.created(uri).build();
        return JerseyResponseBuilderUtils.created(uri.toASCIIString());
    }

    /**
     *
     * Subscribe to a whole sitemap (all pages at once).
     * This is not a recommended option as it incurs high SSE traffic
     * and might pose a high load on the server, depending on the sitemap size.
     * No built-in openhab UI should use this functionality.
     *
     */
    @GET
    @Path(SEGMENT_EVENTS + "/{subscriptionid: [a-zA-Z_0-9-]+}/*")
    @Produces(MediaType.SERVER_SENT_EVENTS)
    @Operation(operationId = "getSitemapEvents", summary = "Get sitemap events for a whole sitemap. Not recommended due to potentially high traffic.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = MediaType.SERVER_SENT_EVENTS, schema = @Schema(implementation = SitemapEvent.class))),
            @ApiResponse(responseCode = "400", description = "Missing sitemap parameter, or sitemap not linked successfully to the subscription."),
            @ApiResponse(responseCode = "404", description = "Subscription not found.") })
    public void getSitemapEvents(@Context final SseEventSink sseEventSink, @Context final HttpServletResponse response,
            @PathParam("subscriptionid") @Parameter(description = "subscription id") String subscriptionId,
            @QueryParam("sitemap") @Parameter(description = "sitemap name") @Nullable String sitemapname) {
        getSitemapEvents(sseEventSink, response, subscriptionId, sitemapname, null, true);
    }

    /**
     * Subscribes the connecting client to the stream of sitemap events.
     */
    @GET
    @Path(SEGMENT_EVENTS + "/{subscriptionid: [a-zA-Z_0-9-]+}")
    @Produces(MediaType.SERVER_SENT_EVENTS)
    @Operation(operationId = "getSitemapEvents", summary = "Get sitemap events.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = MediaType.SERVER_SENT_EVENTS, schema = @Schema(implementation = SitemapEvent.class))),
            @ApiResponse(responseCode = "400", description = "Missing sitemap or page parameter, or page not linked successfully to the subscription."),
            @ApiResponse(responseCode = "404", description = "Subscription not found.") })
    public void getSitemapEvents(@Context final SseEventSink sseEventSink, @Context final HttpServletResponse response,
            @PathParam("subscriptionid") @Parameter(description = "subscription id") String subscriptionId,
            @QueryParam("sitemap") @Parameter(description = "sitemap name") @Nullable String sitemapname,
            @QueryParam("pageid") @Parameter(description = "page id") @Nullable String pageId) {
        getSitemapEvents(sseEventSink, response, subscriptionId, sitemapname, pageId, false);
        logger.debug("Received HTTP GET request from IP {} at '{}' for sitemap {} and page {}", request.getRemoteAddr(),
                uriInfo.getPath(), sitemapname, pageId);
    }

    private void getSitemapEvents(SseEventSink sseEventSink, HttpServletResponse response, String subscriptionId,
            @Nullable String sitemapname, @Nullable String pageId, boolean subscribeToWholeSitemap) {
        // Clean up stale subscriptions
        final SseSinkInfo sinkInfo = knownSubscriptions.get(subscriptionId);
        if (sinkInfo == null) {
            logger.debug("Subscription id {} does not exist.", subscriptionId);
            response.setStatus(Status.NOT_FOUND.getStatusCode());
            return;
        }
        if (sitemapname != null && (subscribeToWholeSitemap || pageId != null)) {
            subscriptions.updateSubscriptionLocation(subscriptionId, sitemapname, pageId);
        }
        if (subscriptions.getSitemapName(subscriptionId) == null
                || (subscriptions.getPageId(subscriptionId) == null && !subscribeToWholeSitemap)) {
            logger.debug("Subscription id {} is not yet linked to a sitemap (or sitemap and page).", subscriptionId);
            response.setStatus(Status.BAD_REQUEST.getStatusCode());
            return;
        }

        logger.debug("Client from IP {} requested sitemap event stream for subscription {}.", request.getRemoteAddr(),
                subscriptionId);

        // Disables proxy buffering when using an nginx http server proxy for this response.
        // This allows you to not disable proxy buffering in nginx and still have working sse
        response.addHeader(X_ACCEL_BUFFERING_HEADER, "no");

        broadcaster.add(sseEventSink, sinkInfo, request);

        // Jersey sends the status and headers, including those added by response filters such as CORS, only
        // together with the first event. Send a comment, so clients see the connection open without waiting for one.
        broadcaster.send(sseEventSink, sse.newEventBuilder().comment("connected").build());
    }

    private PageDTO getPageBean(String sitemapName, String pageId, URI uri, Locale locale, boolean timeout,
            boolean includeHidden) {
        Sitemap sitemap = getSitemap(sitemapName);
        if (sitemap != null) {
            if (pageId.equals(sitemap.getName())) {
                List<Widget> children = itemUIRegistry.getChildren(sitemap);
                return createPageBean(sitemapName, sitemap.getLabel(), sitemap.getIcon(), sitemap.getName(), children,
                        false, isLeaf(children), uri, locale, timeout, includeHidden);
            } else {
                Widget pageWidget = itemUIRegistry.getWidget(sitemap, pageId);
                if (pageWidget instanceof LinkableWidget widget) {
                    List<Widget> children = itemUIRegistry.getChildren(widget);
                    PageDTO pageBean = createPageBean(sitemapName, itemUIRegistry.getLabel(pageWidget),
                            itemUIRegistry.getCategory(pageWidget), pageId, children, false, isLeaf(children), uri,
                            locale, timeout, includeHidden);
                    Parent parentPage = widget.getParent();
                    while (parentPage instanceof Frame frameParent) {
                        parentPage = frameParent.getParent();
                    }
                    if (parentPage instanceof Widget parentPageWidget) {
                        String parentId = itemUIRegistry.getWidgetId(parentPageWidget);
                        pageBean.parent = getPageBean(sitemapName, parentId, uri, locale, timeout, includeHidden);
                        pageBean.parent.widgets = null;
                        pageBean.parent.parent = null;
                    } else if (parentPage instanceof Sitemap) {
                        pageBean.parent = getPageBean(sitemapName, sitemap.getName(), uri, locale, timeout,
                                includeHidden);
                        pageBean.parent.widgets = null;
                    }
                    return pageBean;
                } else {
                    if (logger.isDebugEnabled()) {
                        if (pageWidget == null) {
                            logger.debug("Received HTTP GET request at '{}' for the unknown page id '{}'.", uri,
                                    pageId);
                        } else {
                            logger.debug("Received HTTP GET request at '{}' for the page id '{}'. "
                                    + "This id refers to a non-linkable widget and is therefore no valid page id.", uri,
                                    pageId);
                        }
                    }
                    throw new WebApplicationException(404);
                }
            }
        } else {
            logger.info("Received HTTP GET request at '{}' for the unknown sitemap '{}'.", uri, sitemapName);
            throw new WebApplicationException(404);
        }
    }

    public Collection<SitemapDTO> getSitemapBeans(URI uri) {
        Collection<SitemapDTO> beans = new LinkedList<>();
        logger.debug("Received HTTP GET request at '{}'.", UriBuilder.fromUri(uri).build().toASCIIString());
        for (Sitemap sitemap : sitemapRegistry.getAll()) {
            SitemapDTO bean = new SitemapDTO();
            bean.name = sitemap.getName();
            bean.icon = sitemap.getIcon();
            bean.label = sitemap.getLabel();
            bean.link = UriBuilder.fromUri(uri).path(bean.name).build().toASCIIString();
            bean.homepage = new PageDTO();
            bean.homepage.link = bean.link + "/" + sitemap.getName();
            beans.add(bean);
        }
        return beans;
    }

    private SitemapDTO getSitemapBean(String sitemapname, URI uri, Locale locale, boolean includeHiddenWidgets,
            boolean timeout) {
        Sitemap sitemap = getSitemap(sitemapname);
        if (sitemap != null) {
            return createSitemapBean(sitemapname, sitemap, uri, locale, includeHiddenWidgets, timeout);
        } else {
            logger.info("Received HTTP GET request at '{}' for the unknown sitemap '{}'.", uriInfo.getPath(),
                    sitemapname);
            throw new WebApplicationException(404);
        }
    }

    private SitemapDTO createSitemapBean(String sitemapName, Sitemap sitemap, URI uri, Locale locale,
            boolean includeHiddenWidgets, boolean timeout) {
        SitemapDTO bean = new SitemapDTO();

        bean.name = sitemapName;
        bean.icon = sitemap.getIcon();
        bean.label = sitemap.getLabel();

        bean.link = UriBuilder.fromUri(uri).path(SitemapResource.PATH_SITEMAPS).path(bean.name).build().toASCIIString();
        bean.homepage = createPageBean(sitemap.getName(), sitemap.getLabel(), sitemap.getIcon(), sitemap.getName(),
                itemUIRegistry.getChildren(sitemap), true, false, uri, locale, timeout, includeHiddenWidgets);
        return bean;
    }

    private PageDTO createPageBean(String sitemapName, @Nullable String title, @Nullable String icon, String pageId,
            @Nullable List<Widget> children, boolean drillDown, boolean isLeaf, URI uri, Locale locale, boolean timeout,
            boolean includeHiddenWidgets) {
        PageDTO bean = new PageDTO();
        bean.timeout = timeout;
        bean.id = pageId;
        bean.title = title;
        bean.icon = icon;
        bean.leaf = isLeaf;
        bean.link = UriBuilder.fromUri(uri).path(PATH_SITEMAPS).path(sitemapName).path(pageId).build().toASCIIString();
        if (children != null) {
            for (Widget widget : children) {
                String widgetId = itemUIRegistry.getWidgetId(widget);
                WidgetDTO subWidget = createWidgetBean(sitemapName, widget, drillDown, uri, widgetId, locale,
                        includeHiddenWidgets);
                if (subWidget != null) {
                    bean.widgets.add(subWidget);
                }
            }
        } else {
            bean.widgets = null;
        }
        return bean;
    }

    private @Nullable WidgetDTO createWidgetBean(String sitemapName, Widget widget, boolean drillDown, URI uri,
            String widgetId, Locale locale, boolean evenIfHidden) {
        // Test visibility
        if (!evenIfHidden && !itemUIRegistry.getVisiblity(widget)) {
            return null;
        }

        WidgetDTO bean = new WidgetDTO();
        State itemState = null;
        String itemName = widget.getItem();
        if (itemName != null) {
            try {
                Item item = itemUIRegistry.getItem(itemName);
                itemState = item.getState();
                String widgetTypeName = widget.getWidgetType();
                boolean isMapview = "mapview".equalsIgnoreCase(widgetTypeName);
                Predicate<Item> itemFilter = (i -> CoreItemFactory.LOCATION.equals(i.getType()));
                bean.item = EnrichedItemDTOMapper.map(item, isMapview, itemFilter,
                        UriBuilder.fromUri(uri).path("items/{itemName}"), locale, timeZoneProvider.getTimeZone());
                State widgetState = itemUIRegistry.getState(widget);
                bean.state = widgetState != null ? widgetState.toFullString() : null;
                // In case the widget state is identical to the item state, its value is set to null.
                if (bean.state != null && bean.state.equals(bean.item.state)) {
                    bean.state = null;
                }
            } catch (ItemNotFoundException e) {
                logger.debug("{}", e.getMessage());
            }
        }
        bean.widgetId = widgetId;
        bean.icon = itemUIRegistry.getCategory(widget);
        bean.staticIcon = widget.isStaticIcon() || !widget.getIconRules().isEmpty();
        bean.labelcolor = convertItemValueColor(itemUIRegistry.getLabelColor(widget), itemState);
        bean.valuecolor = convertItemValueColor(itemUIRegistry.getValueColor(widget), itemState);
        bean.iconcolor = convertItemValueColor(itemUIRegistry.getIconColor(widget), itemState);
        bean.label = itemUIRegistry.getLabel(widget);
        bean.labelSource = itemUIRegistry.getLabelSource(widget).toString();
        String pattern = itemUIRegistry.getFormatPattern(widget);
        // Sends only the format part of a transformation, since the rest can contain an inline script and the label
        // already shows the result.
        bean.pattern = pattern != null ? ItemDisplayStateUtil.withoutTransformation(pattern) : null;
        bean.unit = itemUIRegistry.getUnitForWidget(widget);
        bean.type = widget.getWidgetType();
        bean.visibility = itemUIRegistry.getVisiblity(widget);
        bean.commandConfirmMessage = itemUIRegistry.getCommandConfirmMessage(widget);
        if (widget instanceof LinkableWidget linkableWidget) {
            List<Widget> children = itemUIRegistry.getChildren(linkableWidget);
            if (widget instanceof Frame || widget instanceof Buttongrid) {
                for (Widget child : children) {
                    String wID = itemUIRegistry.getWidgetId(child);
                    WidgetDTO subWidget = createWidgetBean(sitemapName, child, drillDown, uri, wID, locale,
                            evenIfHidden);
                    if (subWidget != null) {
                        bean.widgets.add(subWidget);
                    }
                }
            } else if (!children.isEmpty()) {
                String pageName = itemUIRegistry.getWidgetId(linkableWidget);
                bean.linkedPage = createPageBean(sitemapName, itemUIRegistry.getLabel(widget),
                        itemUIRegistry.getCategory(widget), pageName, drillDown ? children : null, drillDown,
                        isLeaf(children), uri, locale, false, evenIfHidden);
            }
        }
        if (widget instanceof Switch switchWidget) {
            bean.mappings.addAll(switchWidget.getMappings().stream().map(mapping -> {
                MappingDTO mappingBean = new MappingDTO();
                mappingBean.command = mapping.getCmd();
                mappingBean.releaseCommand = mapping.getReleaseCmd();
                mappingBean.label = mapping.getLabel();
                mappingBean.icon = mapping.getIcon();
                return mappingBean;
            }).toList());
        }
        if (widget instanceof Selection selectionWidget) {
            bean.mappings.addAll(selectionWidget.getMappings().stream().map(mapping -> {
                MappingDTO mappingBean = new MappingDTO();
                mappingBean.command = mapping.getCmd();
                mappingBean.label = mapping.getLabel();
                return mappingBean;
            }).toList());
        }
        if (widget instanceof Input inputWidget) {
            bean.inputHint = inputWidget.getInputHint();
        }
        if (widget instanceof Slider sliderWidget) {
            bean.switchSupport = sliderWidget.isSwitchEnabled();
            bean.releaseOnly = sliderWidget.isReleaseOnly();
            bean.minValue = sliderWidget.getMinValue();
            bean.maxValue = sliderWidget.getMaxValue();
            bean.step = sliderWidget.getStep();
        }
        if (widget instanceof Image imageWidget) {
            bean.url = buildProxyUrl(sitemapName, widget, uri);
            if (imageWidget.getRefresh() > 0) {
                bean.refresh = imageWidget.getRefresh();
            }
        }
        if (widget instanceof Video videoWidget) {
            if (videoWidget.getEncoding() != null) {
                bean.encoding = videoWidget.getEncoding();
            }
            String encoding = videoWidget.getEncoding();
            if (encoding != null && encoding.toLowerCase().contains("hls")) {
                bean.url = videoWidget.getUrl();
            } else {
                bean.url = buildProxyUrl(sitemapName, videoWidget, uri);
            }
        }
        if (widget instanceof Webview webViewWidget) {
            bean.url = webViewWidget.getUrl();
            bean.height = webViewWidget.getHeight();
        }
        if (widget instanceof Mapview mapViewWidget) {
            bean.height = mapViewWidget.getHeight();
        }
        if (widget instanceof Chart chartWidget) {
            bean.service = chartWidget.getService();
            bean.period = chartWidget.getPeriod();
            bean.legend = chartWidget.hasLegend();
            bean.forceAsItem = chartWidget.forceAsItem();
            bean.yAxisDecimalPattern = chartWidget.getYAxisDecimalPattern();
            bean.interpolation = chartWidget.getInterpolation();
            if (chartWidget.getRefresh() > 0) {
                bean.refresh = chartWidget.getRefresh();
            }
        }
        if (widget instanceof Setpoint setpointWidget) {
            bean.minValue = setpointWidget.getMinValue();
            bean.maxValue = setpointWidget.getMaxValue();
            bean.step = setpointWidget.getStep();
        }
        if (widget instanceof Colortemperaturepicker colortemperaturepickerWidget) {
            bean.minValue = colortemperaturepickerWidget.getMinValue();
            bean.maxValue = colortemperaturepickerWidget.getMaxValue();
        }
        if (widget instanceof Button buttonWidget) {
            // Get the icon from the widget only
            if (widget.getIcon() == null && widget.getIconRules().isEmpty()) {
                bean.icon = null;
                bean.staticIcon = null;
            }
            // Get the label from the widget only and fail back to the command if not set
            bean.label = widget.getLabel() != null ? widget.getLabel() : buttonWidget.getCmd();
            bean.labelSource = WidgetLabelSource.SITEMAP_WIDGET.toString();
            bean.pattern = null;
            bean.unit = null;
            bean.row = buttonWidget.getRow();
            bean.column = buttonWidget.getColumn();
            bean.command = buttonWidget.getCmd();
            bean.releaseCommand = buttonWidget.getReleaseCmd();
            bean.stateless = buttonWidget.isStateless();
        }
        return bean;
    }

    public static @Nullable String convertItemValueColor(@Nullable String color, @Nullable State itemState) {
        if ("itemValue".equals(color)) {
            if (itemState instanceof HSBType hsbState) {
                return "#" + Integer.toHexString(ColorUtil.hsbTosRgb(hsbState)).substring(2);
            }
            return null;
        }
        return color;
    }

    private String buildProxyUrl(String sitemapName, Widget widget, URI uri) {
        String wId = itemUIRegistry.getWidgetId(widget);
        StringBuilder sb = new StringBuilder();
        sb.append(uri.getScheme()).append("://").append(uri.getHost());
        if (uri.getPort() >= 0) {
            sb.append(":").append(uri.getPort());
        }
        sb.append("/proxy?sitemap=").append(sitemapName).append("&widgetId=").append(wId);
        return sb.toString();
    }

    private boolean isLeaf(List<Widget> children) {
        for (Widget w : children) {
            if (w instanceof Frame frame) {
                if (isLeaf(frame.getWidgets())) {
                    return false;
                }
            } else if (w instanceof Buttongrid grid) {
                if (isLeaf(grid.getWidgets())) {
                    return false;
                }
            } else if (w instanceof LinkableWidget linkableWidget) {
                if (!itemUIRegistry.getChildren(linkableWidget).isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }

    private @Nullable Sitemap getSitemap(String sitemapname) {
        return sitemapRegistry.get(sitemapname);
    }

    private boolean blockUntilChangeOccurs(String sitemapname, @Nullable String pageId) {
        List<Widget> widgets = subscriptions.collectWidgets(sitemapname, pageId);
        if (widgets.isEmpty()) {
            return false;
        }
        return waitForChanges(widgets);
    }

    /**
     * This method only returns when a change has occurred to any item on the
     * page to display or if the timeout is reached
     *
     * @param widgets the widgets of the page to observe
     * @return true if the timeout is reached
     */
    private boolean waitForChanges(List<Widget> widgets) {
        long startTime = (new Date()).getTime();
        boolean timeout = false;
        Set<String> items = getAllItems(widgets).stream().map(Item::getName).collect(Collectors.toSet());
        BlockingStateChangeListener listener = new BlockingStateChangeListener(items);
        stateChangeListeners.add(listener);

        logger.debug("Waiting for changes on {} items from {} widgets", items.size(), widgets.size());

        while (!listener.hasChanged() && !timeout) {
            timeout = (new Date()).getTime() - startTime > TIMEOUT_IN_MS;
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                timeout = true;
                break;
            }
        }

        stateChangeListeners.remove(listener);
        return timeout;
    }

    /**
     * Collects all items that are represented by a given list of widgets
     *
     * @param widgets the widget list to get the items for added to all bundles containing REST resources
     * @return all items that are represented by the list of widgets
     */
    private Set<GenericItem> getAllItems(List<Widget> widgets) {
        Set<GenericItem> items = new HashSet<>();
        for (Widget widget : widgets) {
            // We skip the chart widgets having a refresh argument
            boolean skipWidget = false;
            if (widget instanceof Chart chartWidget) {
                skipWidget = chartWidget.getRefresh() > 0;
            }
            String itemName = widget.getItem();
            if (!skipWidget && itemName != null) {
                try {
                    Item item = itemUIRegistry.getItem(itemName);
                    if (item instanceof GenericItem genericItem) {
                        items.add(genericItem);
                    }
                } catch (ItemNotFoundException e) {
                    // ignore
                }
            }
            // Consider all items inside the frame
            if (widget instanceof Frame frame) {
                items.addAll(getAllItems(frame.getWidgets()));
            } else if (widget instanceof Buttongrid grid) {
                items.addAll(getAllItems(grid.getWidgets()));
            }
            // Consider items involved in any icon condition
            items.addAll(getItemsInRuleConditions(widget.getIconRules()));
            // Consider items involved in any visibility, labelcolor, valuecolor, iconcolor and confirm cmd rule
            // condition
            items.addAll(getItemsInRuleConditions(widget.getVisibility()));
            items.addAll(getItemsInRuleConditions(widget.getLabelColor()));
            items.addAll(getItemsInRuleConditions(widget.getValueColor()));
            items.addAll(getItemsInRuleConditions(widget.getIconColor()));
            items.addAll(getItemsInRuleConditions(widget.getConfirmCmdRules()));
        }
        return items;
    }

    private Set<GenericItem> getItemsInRuleConditions(List<Rule> ruleList) {
        Set<GenericItem> items = new HashSet<>();
        for (Rule rule : ruleList) {
            getItemsInConditions(rule.getConditions(), items);
        }
        return items;
    }

    private void getItemsInConditions(@Nullable List<Condition> conditions, Set<GenericItem> items) {
        if (conditions != null) {
            for (Condition condition : conditions) {
                String itemName = condition.getItem();
                if (itemName != null) {
                    try {
                        Item item = itemUIRegistry.getItem(itemName);
                        if (item instanceof GenericItem genericItem) {
                            items.add(genericItem);
                        }
                    } catch (ItemNotFoundException e) {
                        // ignore
                    }
                }
            }
        }
    }

    @Override
    public Set<String> getSubscribedEventTypes() {
        return Set.of(ItemStateChangedEvent.TYPE, GroupItemStateChangedEvent.TYPE);
    }

    @Override
    public void receive(Event event) {
        if (event instanceof ItemEvent itemEvent) {
            String itemName = itemEvent.getItemName();
            stateChangeListeners.forEach(l -> l.itemChanged(itemName));
        }
    }

    @Override
    public void onEvent(SitemapEvent event) {
        final Sse sse = this.sse;
        if (sse == null) {
            logger.trace("broadcast skipped (no one listened since activation)");
            return;
        }

        final OutboundSseEvent outboundSseEvent = sse.newEventBuilder().name("event")
                .mediaType(MediaType.APPLICATION_JSON_TYPE).data(event).build();
        broadcaster.sendIf(outboundSseEvent, info -> {
            String sitemapName = event.sitemapName;
            String pageId = event.pageId;
            if (sitemapName != null && sitemapName.equals(subscriptions.getSitemapName(info.subscriptionId))
                    && Objects.equals(pageId, subscriptions.getPageId(info.subscriptionId))) {
                if (logger.isDebugEnabled()) {
                    if (event instanceof SitemapWidgetEvent widgetEvent) {
                        logger.debug("Sent sitemap event for widget {} to subscription {}.", widgetEvent.widgetId,
                                info.subscriptionId);
                    } else if (event instanceof ServerAliveEvent) {
                        logger.debug("Sent alive event to subscription {}.", info.subscriptionId);
                    }
                }
                return true;
            }
            return false;
        });
    }

    @Override
    public void onRelease(String subscriptionId) {
        logger.debug("SSE connection for subscription {} has been released.", subscriptionId);
        broadcaster.closeAndRemoveIf(info -> info.subscriptionId.equals(subscriptionId));
        knownSubscriptions.remove(subscriptionId);
    }

    @Override
    public void sseEventSinkRemoved(SseEventSink sink, SseSinkInfo info) {
        logger.debug("SSE connection for subscription {} has been closed.", info.subscriptionId);
        // Several connections can share a subscription, so keep it until the last of them is gone.
        if (broadcaster.getInfoIf(other -> other.subscriptionId.equals(info.subscriptionId)).findAny().isEmpty()) {
            subscriptions.removeSubscription(info.subscriptionId);
            knownSubscriptions.remove(info.subscriptionId);
        }
    }

    /**
     * This is a replacement implementation for Google Guava <code>new MapMaker().weakValues().makeMap()</code>, to
     * avoid pulling in a Guava dependency in this class.
     *
     * @param <K> key
     * @param <V> value
     */
    private class WeakValueConcurrentHashMap<K, V> {
        // Map from key → WeakReference to value
        private final Map<K, WeakValueRef<K, V>> backingMap = new ConcurrentHashMap<>();
        private final ReferenceQueue<V> refQueue = new ReferenceQueue<>();

        // Custom WeakReference that remembers its key
        private static class WeakValueRef<K, V> extends WeakReference<V> {
            final K key;

            WeakValueRef(K key, V value, ReferenceQueue<V> queue) {
                super(value, queue);
                this.key = key;
            }
        }

        public void put(K key, V value) {
            processQueue();
            backingMap.put(key, new WeakValueRef<>(key, value, refQueue));
        }

        public @Nullable V get(K key) {
            processQueue();
            WeakValueRef<K, V> ref = backingMap.get(key);
            return ref != null ? ref.get() : null;
        }

        public void remove(K key) {
            processQueue();
            backingMap.remove(key);
        }

        private void processQueue() {
            WeakValueRef<K, V> ref;
            while ((ref = (WeakValueRef<K, V>) refQueue.poll()) != null) {
                backingMap.remove(ref.key, ref); // remove only if still mapped
            }
        }
    }

    private static class BlockingStateChangeListener {
        private final Set<String> items;
        private boolean changed = false;

        public BlockingStateChangeListener(Set<String> items) {
            this.items = items;
        }

        public void itemChanged(String item) {
            if (items.contains(item)) {
                changed = true;
            }
        }

        public boolean hasChanged() {
            return changed;
        }
    }
}
