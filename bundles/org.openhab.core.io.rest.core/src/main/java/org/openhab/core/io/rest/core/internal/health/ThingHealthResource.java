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
package org.openhab.core.io.rest.core.internal.health;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.core.internal.health.MaintenanceWindowDTO.OccurrenceDTO;
import org.openhab.core.io.rest.core.internal.health.ThingHealthDTO.OutageDTO;
import org.openhab.core.io.rest.core.internal.health.ThingHealthDTO.TransitionDTO;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.i18n.ThingStatusInfoI18nLocalizationService;
import org.openhab.core.thing.status.ThingStatusHistoryService;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow.Occurrence;
import org.openhab.core.thing.status.ThingStatusOutage;
import org.openhab.core.thing.status.ThingStatusStatistics;
import org.openhab.core.thing.status.ThingStatusTransition;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * Provides thing status health, based on the {@link ThingStatusHistoryService}, via REST.
 *
 * @author Arne Seime - Initial contribution
 */
@Component
@JakartarsResource
@JakartarsName(ThingHealthResource.PATH_HEALTH)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(ThingHealthResource.PATH_HEALTH)
@RolesAllowed({ Role.ADMIN })
@SecurityRequirement(name = "oauth2", scopes = { "admin" })
@Tag(name = ThingHealthResource.PATH_HEALTH)
@NonNullByDefault
public class ThingHealthResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_HEALTH = "health";

    private final ThingStatusHistoryService historyService;
    private final ThingRegistry thingRegistry;
    private final ThingStatusInfoI18nLocalizationService localizationService;
    private final LocaleService localeService;

    @Activate
    public ThingHealthResource( //
            final @Reference ThingStatusHistoryService historyService, final @Reference ThingRegistry thingRegistry,
            final @Reference ThingStatusInfoI18nLocalizationService localizationService,
            final @Reference LocaleService localeService) {
        this.historyService = historyService;
        this.thingRegistry = thingRegistry;
        this.localizationService = localizationService;
        this.localeService = localeService;
    }

    @GET
    @Path("/things")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getThingsHealth", summary = "Gets status statistics of all things.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ThingHealthSummaryDTO.class))) })
    public Response getThings(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language) {
        Locale locale = localeService.getLocale(language);
        List<ThingStatusStatistics> statistics = historyService.getStatistics();
        Set<ThingUID> silenced = silencedThings(statistics);

        ThingHealthSummaryDTO summary = new ThingHealthSummaryDTO();
        summary.trackingStart = historyService.getTrackingStart().toEpochMilli();
        Instant now = Instant.now();
        summary.activeMaintenance = historyService.getMaintenanceOccurrences(now, now.plusMillis(1)).stream()
                .map(ThingHealthResource::map).toList();
        summary.things = new ArrayList<>();
        for (ThingStatusStatistics entry : statistics) {
            Thing thing = thingRegistry.get(entry.thingUID());
            if (thing != null) {
                ThingHealthDTO dto = map(thing, entry, silenced, locale);
                summary.things.add(dto);
                summary.issueCount += dto.issue ? 1 : 0;
            }
        }
        return Response.ok().entity(summary).build();
    }

    @GET
    @Path("/things/{thingUID}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getThingHealth", summary = "Gets status statistics, outages and status changes of a thing.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ThingHealthDTO.class))),
            @ApiResponse(responseCode = "404", description = "Thing not found.") })
    public Response getThing(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @PathParam("thingUID") @Parameter(description = "thingUID") String thingUID) {
        ThingUID uid = new ThingUID(thingUID);
        Thing thing = thingRegistry.get(uid);
        ThingStatusStatistics statistics = historyService.getStatistics(uid);
        if (thing == null || statistics == null) {
            return thingNotFound(thingUID);
        }
        // only the bridge's silence is needed, the statistics of all things are not
        ThingUID bridgeUID = statistics.bridgeUID();
        ThingStatusStatistics bridgeStatistics = bridgeUID != null ? historyService.getStatistics(bridgeUID) : null;
        Set<ThingUID> silenced = bridgeUID != null && bridgeStatistics != null && bridgeStatistics.silenced()
                ? Set.of(bridgeUID)
                : Set.of();
        Locale locale = localeService.getLocale(language);
        ThingHealthDTO dto = map(thing, statistics, silenced, locale);
        dto.outages = historyService.getOutages(uid).stream().map(ThingHealthResource::map).toList();
        // recorded descriptions may be translation keys like the current one
        dto.transitions = historyService.getTransitions(uid).stream().map(transition -> map(transition, thing, locale))
                .toList();
        dto.maintenance = historyService.getMaintenanceOccurrences(statistics.windowStart(), Instant.now()).stream()
                .map(ThingHealthResource::map).toList();
        return Response.ok().entity(dto).build();
    }

    @POST
    @Path("/things/{thingUID}/dismiss")
    @Operation(operationId = "dismissThingHealth", summary = "Acknowledges all outages of a thing up to now.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "Thing not found.") })
    public Response dismiss(@PathParam("thingUID") @Parameter(description = "thingUID") String thingUID) {
        ThingUID uid = new ThingUID(thingUID);
        if (thingRegistry.get(uid) == null) {
            return thingNotFound(thingUID);
        }
        historyService.dismiss(uid);
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    @PUT
    @Path("/things/{thingUID}/silenced")
    @Consumes(MediaType.TEXT_PLAIN)
    @Operation(operationId = "setThingHealthSilenced", summary = "Silences or unsilences a thing that is known to misbehave.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "400", description = "Body is neither true nor false."),
            @ApiResponse(responseCode = "404", description = "Thing not found.") })
    public Response setSilenced(@PathParam("thingUID") @Parameter(description = "thingUID") String thingUID,
            @Parameter(description = "true to silence, false to unsilence", required = true) String silenced) {
        ThingUID uid = new ThingUID(thingUID);
        if (thingRegistry.get(uid) == null) {
            return thingNotFound(thingUID);
        }
        String value = silenced.trim();
        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Body must be 'true' or 'false'");
        }
        historyService.setSilenced(uid, Boolean.parseBoolean(value));
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    @GET
    @Path("/things/maintenance")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getMaintenanceWindows", summary = "Gets the periods in which thing status changes are not counted as outages.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = MaintenanceWindowDTO.class)))) })
    public Response getMaintenanceWindows() {
        return Response.ok(historyService.getMaintenanceWindows().stream().map(ThingHealthResource::map).toList())
                .build();
    }

    @POST
    @Path("/things/maintenance")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "addMaintenanceWindow", summary = "Adds a maintenance window. An id is generated if none is given.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = MaintenanceWindowDTO.class))),
            @ApiResponse(responseCode = "400", description = "The window is not valid.") })
    public Response addMaintenanceWindow(
            @Parameter(description = "maintenance window", required = true) @Nullable MaintenanceWindowDTO window) {
        if (window == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Body must be a maintenance window");
        }
        String id = window.id;
        return saveMaintenanceWindow(id == null || id.isBlank() ? UUID.randomUUID().toString() : id, window);
    }

    @PUT
    @Path("/things/maintenance/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "updateMaintenanceWindow", summary = "Adds or replaces a maintenance window.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = MaintenanceWindowDTO.class))),
            @ApiResponse(responseCode = "400", description = "The window is not valid.") })
    public Response updateMaintenanceWindow(@PathParam("id") @Parameter(description = "window id") String id,
            @Parameter(description = "maintenance window", required = true) @Nullable MaintenanceWindowDTO window) {
        if (window == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Body must be a maintenance window");
        }
        return saveMaintenanceWindow(id, window);
    }

    @DELETE
    @Path("/things/maintenance/{id}")
    @Operation(operationId = "removeMaintenanceWindow", summary = "Removes a maintenance window.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "Maintenance window not found.") })
    public Response removeMaintenanceWindow(@PathParam("id") @Parameter(description = "window id") String id) {
        if (!historyService.removeMaintenanceWindow(id)) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Maintenance window " + id + " does not exist!");
        }
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    private Response saveMaintenanceWindow(String id, MaintenanceWindowDTO dto) {
        ThingStatusMaintenanceWindow window;
        try {
            window = map(id, dto);
        } catch (IllegalArgumentException | DateTimeException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "Invalid maintenance window: " + e.getMessage());
        }
        historyService.saveMaintenanceWindow(window);
        return Response.ok(map(window)).build();
    }

    private static ThingStatusMaintenanceWindow map(String id, MaintenanceWindowDTO dto) {
        String type = dto.type;
        if (type == null) {
            throw new IllegalArgumentException("type is required");
        }
        Set<DayOfWeek> days = new HashSet<>();
        // the DTO is not null-annotated, so its list and the names in it may be null
        if (dto.days != null) {
            for (String day : dto.days) {
                if (day == null) {
                    throw new IllegalArgumentException("days must not contain null");
                }
                days.add(DayOfWeek.valueOf(day));
            }
        }
        String label = dto.label;
        Long start = dto.start;
        Long end = dto.end;
        String time = dto.time;
        Long duration = dto.duration;
        return new ThingStatusMaintenanceWindow(id, label == null || label.isBlank() ? id : label,
                ThingStatusMaintenanceWindow.Type.valueOf(type), start != null ? Instant.ofEpochMilli(start) : null,
                end != null ? Instant.ofEpochMilli(end) : null, days, time != null ? LocalTime.parse(time) : null,
                duration != null ? Duration.ofMillis(duration) : null);
    }

    private static MaintenanceWindowDTO map(ThingStatusMaintenanceWindow window) {
        MaintenanceWindowDTO dto = new MaintenanceWindowDTO();
        dto.id = window.id();
        dto.label = window.label();
        dto.type = window.type().name();
        Instant start = window.start();
        dto.start = start != null ? start.toEpochMilli() : null;
        Instant end = window.end();
        dto.end = end != null ? end.toEpochMilli() : null;
        dto.days = window.days().stream().sorted().map(DayOfWeek::name).toList();
        LocalTime time = window.time();
        dto.time = time != null ? time.toString() : null;
        Duration duration = window.duration();
        dto.duration = duration != null ? duration.toMillis() : null;
        return dto;
    }

    private static OccurrenceDTO map(Occurrence occurrence) {
        OccurrenceDTO dto = new OccurrenceDTO();
        dto.start = occurrence.start().toEpochMilli();
        dto.end = occurrence.end().toEpochMilli();
        dto.label = occurrence.label();
        return dto;
    }

    private static Response thingNotFound(String thingUID) {
        return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Thing " + thingUID + " does not exist!");
    }

    private static Set<ThingUID> silencedThings(List<ThingStatusStatistics> statistics) {
        Set<ThingUID> silenced = new HashSet<>();
        for (ThingStatusStatistics entry : statistics) {
            if (entry.silenced()) {
                silenced.add(entry.thingUID());
            }
        }
        return silenced;
    }

    private ThingHealthDTO map(Thing thing, ThingStatusStatistics statistics, Set<ThingUID> silenced, Locale locale) {
        ThingHealthDTO dto = new ThingHealthDTO();
        dto.UID = thing.getUID().getAsString();
        dto.label = thing.getLabel();
        dto.thingTypeUID = thing.getThingTypeUID().getAsString();
        ThingUID bridgeUID = statistics.bridgeUID();
        dto.bridgeUID = bridgeUID != null ? bridgeUID.getAsString() : null;
        dto.statusInfo = localizationService.getLocalizedThingStatusInfo(thing, locale);
        dto.statusSince = statistics.currentStatusSince().toEpochMilli();
        dto.windowStart = statistics.windowStart().toEpochMilli();
        dto.ownOutages = statistics.ownOutages();
        dto.bridgeOutages = statistics.bridgeOutages();
        dto.onlineDuration = statistics.onlineDuration().toMillis();
        dto.outageDuration = statistics.outageDuration().toMillis();
        Duration averageUptime = statistics.averageUptime();
        dto.averageUptime = averageUptime != null ? averageUptime.toMillis() : null;
        Duration averageOutageDuration = statistics.averageOutageDuration();
        dto.averageOutageDuration = averageOutageDuration != null ? averageOutageDuration.toMillis() : null;
        ThingStatusOutage lastOutage = statistics.lastOutage();
        dto.lastOutage = lastOutage != null ? map(lastOutage) : null;
        ThingStatusOutage longestOutage = statistics.longestOutage();
        dto.longestOutage = longestOutage != null ? map(longestOutage) : null;
        dto.ownOutagesTotal = statistics.ownOutagesTotal();
        dto.bridgeOutagesTotal = statistics.bridgeOutagesTotal();
        Instant dismissedAt = statistics.dismissedAt();
        dto.dismissedAt = dismissedAt != null ? dismissedAt.toEpochMilli() : null;
        dto.unacknowledgedOwnOutages = statistics.unacknowledgedOwnOutages();
        dto.unacknowledgedBridgeOutages = statistics.unacknowledgedBridgeOutages();
        dto.silenced = statistics.silenced();
        dto.bridgeSilenced = bridgeUID != null && silenced.contains(bridgeUID);
        dto.issue = isIssue(dto.statusInfo, dto);
        return dto;
    }

    /**
     * A thing needs attention when it is not silenced and either is not online, or has outages that were not
     * dismissed. Disabled things are intentionally offline, and problems caused by a silenced bridge are not reported.
     */
    private static boolean isIssue(ThingStatusInfo status, ThingHealthDTO dto) {
        if (dto.silenced) {
            return false;
        }
        ThingStatusDetail detail = status.getStatusDetail();
        boolean bridgeCaused = detail == ThingStatusDetail.BRIDGE_OFFLINE
                || detail == ThingStatusDetail.BRIDGE_UNINITIALIZED;
        boolean notOnline = status.getStatus() != ThingStatus.ONLINE && detail != ThingStatusDetail.DISABLED
                && !(bridgeCaused && dto.bridgeSilenced);
        boolean unstable = dto.unacknowledgedOwnOutages > 0
                || (dto.unacknowledgedBridgeOutages > 0 && !dto.bridgeSilenced);
        return notOnline || unstable;
    }

    private static OutageDTO map(ThingStatusOutage outage) {
        OutageDTO dto = new OutageDTO();
        dto.start = outage.start().toEpochMilli();
        Instant end = outage.end();
        dto.end = end != null ? end.toEpochMilli() : null;
        dto.cause = outage.cause().name();
        dto.duration = outage.duration().toMillis();
        return dto;
    }

    private TransitionDTO map(ThingStatusTransition transition, Thing thing, Locale locale) {
        TransitionDTO dto = new TransitionDTO();
        dto.timestamp = transition.timestamp().toEpochMilli();
        dto.from = localizationService.getLocalizedThingStatusInfo(thing, transition.from(), locale);
        dto.to = localizationService.getLocalizedThingStatusInfo(thing, transition.to(), locale);
        return dto;
    }
}
