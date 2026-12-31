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
package org.openhab.core.io.rest.core.internal.persistence;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.core.config.ConfigurationService;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistenceItemConfiguration;
import org.openhab.core.persistence.PersistenceItemInfo;
import org.openhab.core.persistence.PersistenceManager;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceProblem;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.persistence.config.PersistenceAllConfig;
import org.openhab.core.persistence.config.PersistenceConfig;
import org.openhab.core.persistence.config.PersistenceGroupConfig;
import org.openhab.core.persistence.config.PersistenceGroupExcludeConfig;
import org.openhab.core.persistence.config.PersistenceItemConfig;
import org.openhab.core.persistence.config.PersistenceItemExcludeConfig;
import org.openhab.core.persistence.dto.ItemHistoryDTO;
import org.openhab.core.persistence.dto.PersistenceCronStrategyDTO;
import org.openhab.core.persistence.dto.PersistenceServiceConfigurationDTO;
import org.openhab.core.persistence.dto.PersistenceServiceDTO;
import org.openhab.core.persistence.dto.PersistenceStrategyDTO;
import org.openhab.core.persistence.registry.ManagedPersistenceServiceConfigurationProvider;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationDTOMapper;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.persistence.strategy.PersistenceCronStrategy;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.transform.util.ItemDisplayStateUtil;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateOption;
import org.openhab.core.types.TypeParser;
import org.openhab.core.types.UnDefType;
import org.openhab.core.types.util.UnitUtils;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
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
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.UriInfo;

/**
 * This class acts as a REST resource for history data and provides different methods to interact with the persistence
 * store
 *
 * @author Chris Jackson - Initial contribution
 * @author Kai Kreuzer - Refactored to use PersistenceServiceRegistryImpl
 * @author Franck Dechavanne - Added DTOs to ApiResponses
 * @author Erdoan Hadzhiyusein - Adapted the convertTime() method to work with the new DateTimeType
 * @author Lyubomir Papazov - Change java.util.Date references to be of type java.time.ZonedDateTime
 * @author Markus Rathgeb - Migrated to JAX-RS Whiteboard Specification
 * @author Wouter Born - Migrated to OpenAPI annotations
 * @author Mark Herwege - Implement aliases
 * @author Mark Herwege - Make default strategy to be only a configuration suggestion
 * @author Martin Littkovsky - Do not report a missing store strategy when another configuration stores the items
 * @author Michael Weger - Convert the stored state to the item state type
 */
@Component
@JakartarsResource
@JakartarsName(PersistenceResource.PATH_PERSISTENCE)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(PersistenceResource.PATH_PERSISTENCE)
@Tag(name = PersistenceResource.PATH_PERSISTENCE)
@NonNullByDefault
public class PersistenceResource implements RESTResource {

    // The URI path to this resource
    public static final String PATH_PERSISTENCE = "persistence";

    private final Logger logger = LoggerFactory.getLogger(PersistenceResource.class);

    private static final String MODIFYABLE = "Modifiable";
    private static final String QUERYABLE = "Queryable";
    private static final String STANDARD = "Standard";

    private final ItemRegistry itemRegistry;
    private final LocaleService localeService;
    private final PersistenceServiceRegistry persistenceServiceRegistry;
    private final PersistenceManager persistenceManager;
    private final PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry;
    private final ManagedPersistenceServiceConfigurationProvider managedPersistenceServiceConfigurationProvider;
    private final TimeZoneProvider timeZoneProvider;
    private final ConfigurationService configurationService;

    @Activate
    public PersistenceResource( //
            final @Reference ItemRegistry itemRegistry, //
            final @Reference LocaleService localeService,
            final @Reference PersistenceServiceRegistry persistenceServiceRegistry,
            final @Reference PersistenceManager persistenceManager,
            final @Reference PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry,
            final @Reference ManagedPersistenceServiceConfigurationProvider managedPersistenceServiceConfigurationProvider,
            final @Reference TimeZoneProvider timeZoneProvider,
            final @Reference ConfigurationService configurationService) {
        this.itemRegistry = itemRegistry;
        this.localeService = localeService;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.persistenceManager = persistenceManager;
        this.persistenceServiceConfigurationRegistry = persistenceServiceConfigurationRegistry;
        this.managedPersistenceServiceConfigurationProvider = managedPersistenceServiceConfigurationProvider;
        this.timeZoneProvider = timeZoneProvider;
        this.configurationService = configurationService;
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(operationId = "getPersistenceServices", summary = "Gets a list of persistence services.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = PersistenceServiceDTO.class)))) })
    public Response httpGetPersistenceServices(@Context HttpHeaders headers,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language) {
        Locale locale = localeService.getLocale(language);

        Object responseObject = getPersistenceServiceList(locale);
        return Response.ok(responseObject).build();
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Produces({ MediaType.APPLICATION_JSON })
    @Path("{serviceId: [a-zA-Z0-9]+}")
    @Operation(operationId = "getPersistenceServiceConfiguration", summary = "Gets a persistence service configuration.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = PersistenceServiceConfigurationDTO.class))),
                    @ApiResponse(responseCode = "404", description = "Service configuration not found.") })
    public Response httpGetPersistenceServiceConfiguration(@Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service.") @PathParam("serviceId") String serviceId) {
        PersistenceServiceConfiguration configuration = persistenceServiceConfigurationRegistry.get(serviceId);

        if (configuration != null) {
            PersistenceServiceConfigurationDTO configurationDTO = PersistenceServiceConfigurationDTOMapper
                    .map(configuration);
            configurationDTO.editable = managedPersistenceServiceConfigurationProvider.get(serviceId) != null;
            return JSONResponse.createResponse(Status.OK, configurationDTO, null);
        } else {
            return Response.status(Status.NOT_FOUND).build();
        }
    }

    @PUT
    @RolesAllowed({ Role.ADMIN })
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Path("{serviceId: [a-zA-Z0-9]+}")
    @Operation(operationId = "putPersistenceServiceConfiguration", summary = "Sets a persistence service configuration.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = PersistenceServiceConfigurationDTO.class))),
                    @ApiResponse(responseCode = "201", description = "PersistenceServiceConfiguration created"),
                    @ApiResponse(responseCode = "400", description = "Payload invalid"),
                    @ApiResponse(responseCode = "405", description = "PersistenceServiceConfiguration not editable") })
    public Response httpPutPersistenceServiceConfiguration(@Context UriInfo uriInfo, @Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service.") @PathParam("serviceId") String serviceId,
            @Parameter(description = "service configuration", required = true) @Nullable PersistenceServiceConfigurationDTO serviceConfigurationDTO) {
        if (serviceConfigurationDTO == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Payload must not be null.");
        }
        if (!serviceId.equals(serviceConfigurationDTO.serviceId)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "serviceId in payload '"
                    + serviceConfigurationDTO.serviceId + "' differs from serviceId in URL '" + serviceId + "'");
        }

        PersistenceServiceConfiguration persistenceServiceConfiguration;
        try {
            persistenceServiceConfiguration = PersistenceServiceConfigurationDTOMapper.map(serviceConfigurationDTO);
        } catch (IllegalArgumentException e) {
            logger.warn("Received HTTP PUT request at '{}' with an invalid payload: '{}'.", uriInfo.getPath(),
                    e.getMessage());
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }

        if (persistenceServiceConfigurationRegistry.get(serviceId) == null) {
            managedPersistenceServiceConfigurationProvider.add(persistenceServiceConfiguration);
            return JSONResponse.createResponse(Status.CREATED, serviceConfigurationDTO, null);
        } else if (managedPersistenceServiceConfigurationProvider.get(serviceId) != null) {
            // item already exists as a managed item, update it
            managedPersistenceServiceConfigurationProvider.update(persistenceServiceConfiguration);
            return JSONResponse.createResponse(Status.OK, serviceConfigurationDTO, null);
        } else {
            // Configuration exists but cannot be updated
            logger.warn("Cannot update existing persistence service configuration '{}', because is not managed.",
                    serviceId);
            return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                    "Cannot update non-managed persistence service configuration " + serviceId);
        }
    }

    @DELETE
    @RolesAllowed({ Role.ADMIN })
    @Path("{serviceId: [a-zA-Z0-9]+}")
    @Operation(operationId = "deletePersistenceServiceConfiguration", summary = "Deletes a persistence service configuration.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK"),
                    @ApiResponse(responseCode = "404", description = "Persistence service configuration not found"),
                    @ApiResponse(responseCode = "405", description = "Persistence service configuration not editable") })
    public Response httpDeletePersistenceServiceConfiguration(@Context UriInfo uriInfo, @Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service.") @PathParam("serviceId") String serviceId) {
        if (persistenceServiceConfigurationRegistry.get(serviceId) == null) {
            return Response.status(Status.NOT_FOUND).build();
        }

        if (managedPersistenceServiceConfigurationProvider.remove(serviceId) == null) {
            return Response.status(Status.METHOD_NOT_ALLOWED).build();
        } else {
            return Response.ok().build();
        }
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Path("/items")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(operationId = "getItemsForPersistenceService", summary = "Gets a list of stored Items available via a specific persistence service with their stored name.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = PersistenceItemInfoDTO.class), uniqueItems = true))),
                    @ApiResponse(responseCode = "404", description = "Unknown persistence service or Item not found in persistence store"),
                    @ApiResponse(responseCode = "405", description = "Persistence service not queryable or getting Item info not allowed") })
    public Response httpGetPersistenceServiceItems(@Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service. If not provided the default service will be used") @QueryParam("serviceId") @Nullable String serviceId,
            @Parameter(description = "An Item name, if provided response will only contain information for this Item") @QueryParam("itemName") @Nullable String itemName) {
        return getServiceItemListDTO(serviceId, itemName);
    }

    @GET
    @RolesAllowed({ Role.USER, Role.ADMIN })
    @Path("/items/{itemName: [a-zA-Z_0-9]+}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(operationId = "getItemDataFromPersistenceService", summary = "Gets Item persistence data from the persistence service.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ItemHistoryDTO.class))),
            @ApiResponse(responseCode = "404", description = "Unknown persistence service or Item not found in persistence store"),
            @ApiResponse(responseCode = "405", description = "Persistence service not queryable") })
    public Response httpGetPersistenceItemData(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @Parameter(description = "Id of the persistence service. If not provided the default service will be used") @QueryParam("serviceId") @Nullable String serviceId,
            @Parameter(description = "The Item name") @PathParam("itemName") String itemName,
            @Parameter(description = "Start time of the data to return. Will default to 1 day before endtime. ["
                    + DateTimeType.DATE_PATTERN_WITH_TZ_AND_MS
                    + "]") @QueryParam("starttime") @Nullable String startTime,
            @Parameter(description = "End time of the data to return. Will default to current time. ["
                    + DateTimeType.DATE_PATTERN_WITH_TZ_AND_MS + "]") @QueryParam("endtime") @Nullable String endTime,
            @Parameter(description = "Page number of data to return. This parameter will enable paging.") @QueryParam("page") int pageNumber,
            @Parameter(description = "The length of each page.") @QueryParam("pagelength") int pageLength,
            @Parameter(description = "Gets one value before and after the requested period.") @QueryParam("boundary") boolean boundary,
            @Parameter(description = "Adds the current Item state into the requested period (the Item state will be before or at the endtime)") @QueryParam("itemState") boolean itemState,
            @Parameter(description = "If set to true, formatting from the state description is applied to the values. For QuantityType states, the value in the display unit as defined by the pattern, is returned.") @QueryParam("displayState") boolean displayState) {
        Locale locale = localeService.getLocale(language);

        return getItemHistoryDTO(serviceId, itemName, startTime, endTime, pageNumber, pageLength, boundary, itemState,
                displayState, locale);
    }

    @DELETE
    @RolesAllowed({ Role.ADMIN })
    @Path("/items/{itemName: [a-zA-Z_0-9]+}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(operationId = "deleteItemFromPersistenceService", summary = "Deletes Item persistence data from a specific persistence service in a given time range.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = String.class)))),
                    @ApiResponse(responseCode = "400", description = "Invalid filter parameters"),
                    @ApiResponse(responseCode = "404", description = "Unknown persistence service") })
    public Response httpDeletePersistenceServiceItem(@Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service.", required = true) @QueryParam("serviceId") String serviceId,
            @Parameter(description = "The Item name.") @PathParam("itemName") String itemName,
            @Parameter(description = "Start of the time range to be deleted. ["
                    + DateTimeType.DATE_PATTERN_WITH_TZ_AND_MS
                    + "]", required = true) @QueryParam("starttime") String startTime,
            @Parameter(description = "End of the time range to be deleted. [" + DateTimeType.DATE_PATTERN_WITH_TZ_AND_MS
                    + "]", required = true) @QueryParam("endtime") String endTime) {
        return deletePersistenceItemData(serviceId, itemName, startTime, endTime);
    }

    @PUT
    @RolesAllowed({ Role.ADMIN })
    @Path("/items/{itemName: [a-zA-Z_0-9]+}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(operationId = "storeItemDataInPersistenceService", summary = "Stores Item persistence data into the persistence service.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK"),
                    @ApiResponse(responseCode = "400", description = "Item not found, invalid state, invalid time format, or persistence service not found or not modifiable"),
                    @ApiResponse(responseCode = "404", description = "Unknown Item or persistence service") })
    public Response httpPutPersistenceItemData(@Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service. If not provided the default service will be used") @QueryParam("serviceId") @Nullable String serviceId,
            @Parameter(description = "The Item name.") @PathParam("itemName") String itemName,
            @Parameter(description = "Time of the data to be stored. Will default to current time. ["
                    + DateTimeType.DATE_PATTERN_WITH_TZ_AND_MS + "]", required = true) @QueryParam("time") String time,
            @Parameter(description = "The state to store.", required = true) @QueryParam("state") String value) {
        return putItemState(serviceId, itemName, value, time);
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Produces({ MediaType.APPLICATION_JSON })
    @Path("strategysuggestions")
    @Operation(operationId = "getPersistenceServiceStrategySuggestions", summary = "Gets a persistence service suggested strategies.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(oneOf = {
                            PersistenceStrategyDTO.class, PersistenceCronStrategyDTO.class }), uniqueItems = true))),
                    @ApiResponse(responseCode = "404", description = "Suggested strategies not found.") })
    public Response httpGetPersistenceServiceStrategySuggestions(@Context HttpHeaders headers,
            @Parameter(description = "Id of the persistence service.") @QueryParam("serviceId") String serviceId) {
        PersistenceService service = persistenceServiceRegistry.get(serviceId);
        if (service != null) {
            return JSONResponse.createResponse(Status.OK, service.getSuggestedStrategies(), null);
        }
        return Response.status(Status.NOT_FOUND).build();
    }

    @GET
    @RolesAllowed({ Role.ADMIN })
    @Produces({ MediaType.APPLICATION_JSON })
    @Path("health")
    @Operation(operationId = "getPersistenceHealth", summary = "Gets configuration problems with persistence services.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = PersistenceServiceProblem.class), uniqueItems = true))) })
    public Response httpGetPersistenceHealth(@Context HttpHeaders headers) {
        List<PersistenceServiceProblem> persistenceProblems = new ArrayList<>();

        List<String> configurationConflicts = persistenceServiceConfigurationRegistry
                .getServiceConfigurationConflicts();
        for (String serviceId : configurationConflicts) {
            persistenceProblems.add(new PersistenceServiceProblem(
                    PersistenceServiceProblem.PERSISTENCE_DUPLICATE_CONFIG, serviceId, null, false));
        }

        Set<PersistenceService> persistenceServices = persistenceServiceRegistry.getAll();
        if (persistenceServices.size() > 1) {
            try {
                Configuration configuration = configurationService.get("org.openhab.persistence");
                if (configuration == null || configuration.get("default") == null) {
                    persistenceProblems.add(new PersistenceServiceProblem(
                            PersistenceServiceProblem.PERSISTENCE_NO_DEFAULT, null, null, true));
                }
            } catch (IOException e) {
                logger.warn("Unable to retrieve configuration for 'org.openhab.persistence': {}", e.getMessage());
            }
        }

        for (PersistenceService service : persistenceServices) {
            String serviceId = service.getId();
            PersistenceServiceConfiguration serviceConfig = persistenceServiceConfigurationRegistry.get(serviceId);
            if (serviceConfig == null) {
                persistenceProblems.add(new PersistenceServiceProblem(PersistenceServiceProblem.PERSISTENCE_NO_CONFIG,
                        serviceId, null, true));
            } else {
                boolean editable = managedPersistenceServiceConfigurationProvider.get(serviceId) != null;
                List<PersistenceItemConfiguration> configs = serviceConfig.getConfigs();
                if (configs.isEmpty()) {
                    persistenceProblems.add(new PersistenceServiceProblem(
                            PersistenceServiceProblem.PERSISTENCE_NO_ITEMS, serviceId, null, editable));
                } else {
                    for (PersistenceItemConfiguration config : configs) {
                        List<PersistenceStrategy> strategies = config.strategies();
                        List<String> items = config.items().stream()
                                .map(PersistenceServiceConfigurationDTOMapper::persistenceConfigToString).toList();
                        if (strategies.isEmpty()) {
                            persistenceProblems.add(new PersistenceServiceProblem(
                                    PersistenceServiceProblem.PERSISTENCE_NO_STRATEGY, serviceId, items, editable));
                        } else if (strategies.size() == 1
                                && PersistenceStrategy.Globals.RESTORE.equals(strategies.getFirst())
                                && !isStoredByAnotherConfig(config, configs)) {
                            persistenceProblems.add(new PersistenceServiceProblem(
                                    PersistenceServiceProblem.PERSISTENCE_NO_STORE_STRATEGY, serviceId, items,
                                    editable));
                        }
                    }
                }
            }
        }
        return JSONResponse.createResponse(Status.OK, persistenceProblems, null);
    }

    /**
     * Checks whether the items of {@code config} (which itself only has a {@code restoreOnStartup} strategy) are
     * actually stored by another configuration entry of the same persistence service. Persistence application is
     * additive: every configuration entry that matches an item is applied to it, so a
     * {@link PersistenceServiceProblem#PERSISTENCE_NO_STORE_STRATEGY} warning would be a false positive whenever
     * another entry both has a store strategy and provably covers the same items.
     *
     * @param config the configuration entry that only has a {@code restoreOnStartup} strategy
     * @param configs all configuration entries of the same persistence service
     * @return true if another entry with a store strategy provably covers {@code config}'s items
     */
    private static boolean isStoredByAnotherConfig(PersistenceItemConfiguration config,
            List<PersistenceItemConfiguration> configs) {
        // An entry that selects nothing positively (only excludes) covers no items, so it can never be stored by
        // another entry. This must be checked before the all-items shortcut below, otherwise a '*' store entry
        // would vacuously suppress the warning for such an entry.
        List<PersistenceConfig> selectors = config.items().stream().filter(selector -> !isExcludeSelector(selector))
                .toList();
        if (selectors.isEmpty()) {
            return false;
        }
        // An entry carrying an exclude selector cannot be proven to cover anything, because appliesToItem()
        // drops the entire entry for the excluded items.
        List<PersistenceItemConfiguration> storing = configs.stream().filter(other -> !other.equals(config))
                .filter(PersistenceResource::hasStoreStrategy)
                .filter(other -> other.items().stream().noneMatch(PersistenceResource::isExcludeSelector)).toList();
        if (storing.stream()
                .anyMatch(other -> other.items().stream().anyMatch(PersistenceAllConfig.class::isInstance))) {
            return true;
        }
        // Coverage is additive too: a selector only has to be found in SOME storing entry, not all of them in
        // the same one, so "ItemA, ItemB" is covered by two entries storing ItemA and ItemB separately.
        return selectors.stream().allMatch(selector -> storing.stream().flatMap(other -> other.items().stream())
                .anyMatch(otherSelector -> isStructurallyEqual(selector, otherSelector)));
    }

    /**
     * Only the strategies {@code PersistenceManagerImpl} actually stores for count: {@code everyUpdate},
     * {@code everyChange} and cron strategies. They are identified positively on purpose - a file-based
     * configuration may name arbitrary strategies, which {@code PersistenceModelManager} turns into plain
     * {@link PersistenceStrategy} instances that nothing ever executes. Treating "neither restore nor forecast"
     * as storing would let such a strategy silence a warning that should fire.
     */
    private static boolean hasStoreStrategy(PersistenceItemConfiguration config) {
        return config.strategies().stream().anyMatch(strategy -> PersistenceStrategy.Globals.UPDATE.equals(strategy)
                || PersistenceStrategy.Globals.CHANGE.equals(strategy) || strategy instanceof PersistenceCronStrategy);
    }

    private static boolean isExcludeSelector(PersistenceConfig selector) {
        return selector instanceof PersistenceItemExcludeConfig || selector instanceof PersistenceGroupExcludeConfig;
    }

    /**
     * Compares two selectors by concrete type and identifying field, since the {@link PersistenceConfig}
     * implementations do not override {@link Object#equals(Object)}.
     */
    private static boolean isStructurallyEqual(PersistenceConfig selector, PersistenceConfig otherSelector) {
        if (selector.getClass() != otherSelector.getClass()) {
            return false;
        }
        if (selector instanceof PersistenceItemConfig itemSelector) {
            return itemSelector.getItem().equals(((PersistenceItemConfig) otherSelector).getItem());
        }
        if (selector instanceof PersistenceGroupConfig groupSelector) {
            return groupSelector.getGroup().equals(((PersistenceGroupConfig) otherSelector).getGroup());
        }
        // Any other implementation may carry distinguishing state this method does not know about, and calling
        // two of them equal would silence a warning that should fire. PersistenceAllConfig, the one type where
        // the class alone is decisive, is handled by the caller before this is reached.
        return false;
    }

    private ZonedDateTime convertTime(String sTime) {
        DateTimeType dateTime = new DateTimeType(sTime);
        return dateTime.getZonedDateTime(timeZoneProvider.getTimeZone());
    }

    private Response getItemHistoryDTO(@Nullable String serviceId, String itemName, @Nullable String timeBegin,
            @Nullable String timeEnd, int pageNumber, int pageLength, boolean boundary, boolean itemState,
            boolean displayState, @Nullable Locale locale) {
        // Benchmarking timer...
        long timerStart = System.currentTimeMillis();

        // If serviceId is null, then use the default service
        PersistenceService service;
        String effectiveServiceId = serviceId != null ? serviceId : persistenceServiceRegistry.getDefaultId();

        service = effectiveServiceId != null ? persistenceServiceRegistry.get(effectiveServiceId) : null;
        if (effectiveServiceId == null || service == null) {
            logger.debug("Persistence service not found '{}'.", effectiveServiceId);
            return JSONResponse.createErrorResponse(Status.NOT_FOUND,
                    "Persistence service not found: " + effectiveServiceId);
        }

        if (!(service instanceof QueryablePersistenceService)) {
            logger.debug("Persistence service not queryable '{}'.", effectiveServiceId);
            return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                    "Persistence service not queryable: " + effectiveServiceId);
        }

        QueryablePersistenceService qService = (QueryablePersistenceService) service;

        @Nullable
        ItemHistoryDTO dto = createDTO(qService, itemName, timeBegin, timeEnd, pageNumber, pageLength, boundary,
                itemState, displayState, locale);
        if (dto == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Item not found: " + itemName);
        }
        logger.debug("Persistence returned {} rows in {}ms", dto.datapoints, System.currentTimeMillis() - timerStart);

        return JSONResponse.createResponse(Status.OK, dto, "");
    }

    protected @Nullable ItemHistoryDTO createDTO(QueryablePersistenceService qService, String itemName,
            @Nullable String timeBegin, @Nullable String timeEnd, int pageNumber, int pageLength, boolean boundary,
            boolean itemState, boolean displayState, @Nullable Locale locale) {
        String serviceId = qService.getId();
        PersistenceServiceConfiguration config = persistenceServiceConfigurationRegistry.get(serviceId);
        String alias = config != null ? config.getAliases().get(itemName) : null;

        ZonedDateTime dateTimeBegin = ZonedDateTime.now();
        ZonedDateTime dateTimeEnd = dateTimeBegin;
        if (timeBegin != null) {
            dateTimeBegin = convertTime(timeBegin);
        }

        if (timeEnd != null) {
            dateTimeEnd = convertTime(timeEnd);
        }

        // End now...
        if (dateTimeEnd.toEpochSecond() == 0) {
            dateTimeEnd = ZonedDateTime.of(LocalDateTime.now(), timeZoneProvider.getTimeZone());
        }
        if (dateTimeBegin.toEpochSecond() == 0) {
            // Default to 1 days data if the times are the same or the start time is newer
            // than the end time
            dateTimeBegin = ZonedDateTime.of(dateTimeEnd.toLocalDateTime().plusDays(-1),
                    timeZoneProvider.getTimeZone());
        }

        // Default to 1 days data if the times are the same or the start time is newer
        // than the end time
        if (dateTimeBegin.isAfter(dateTimeEnd) || dateTimeBegin.isEqual(dateTimeEnd)) {
            dateTimeBegin = ZonedDateTime.of(dateTimeEnd.toLocalDateTime().plusDays(-1),
                    timeZoneProvider.getTimeZone());
        }

        @Nullable
        Unit<?> targetUnit = null;
        @Nullable
        String pattern = null;
        List<StateOption> options = List.of();
        Item item = null;
        try {
            item = itemRegistry.getItem(itemName);
            StateDescription stateDescription = item.getStateDescription(locale);
            if (displayState && stateDescription != null) {
                pattern = stateDescription.getPattern();
                options = stateDescription.getOptions();
            }
            if (item instanceof NumberItem numberItem) {
                if (displayState && pattern != null) {
                    targetUnit = UnitUtils.parseUnit(pattern);
                }
                if (targetUnit == null) {
                    targetUnit = numberItem.getUnit();
                }
            }
        } catch (ItemNotFoundException e) {
            if (displayState) {
                logger.warn("Failed to retrieve Item '{}' from registry, display state conversion is not available",
                        itemName);
            }
            displayState = false;
        }

        Iterable<HistoricItem> result;

        long quantity = 0L;

        ItemHistoryDTO dto = new ItemHistoryDTO();
        dto.name = itemName;
        if (targetUnit != null) {
            dto.unit = targetUnit.toString();
        }

        // If "boundary" is true then we want to get one value before and after the requested period
        // This is necessary for values that don't change often otherwise data will start after the start of the graph
        // (or not at all if there's no change during the graph period)
        if (boundary) {
            // Get the value before the start time.
            FilterCriteria filterBeforeStart = new FilterCriteria();
            filterBeforeStart.setItemName(itemName);
            filterBeforeStart.setEndDate(dateTimeBegin);
            filterBeforeStart.setPageSize(1);
            filterBeforeStart.setOrdering(Ordering.DESCENDING);
            result = qService.query(filterBeforeStart, alias);
            if (result.iterator().hasNext()) {
                long timestamp = dateTimeBegin.toInstant().toEpochMilli();
                State state = result.iterator().next().getState();
                addData(dto, state, timestamp, displayState, item, pattern, options, targetUnit);
                quantity++;
            }
        }

        FilterCriteria filter = new FilterCriteria();
        filter.setItemName(itemName);
        if (pageLength == 0) {
            filter.setPageNumber(0);
            filter.setPageSize(Integer.MAX_VALUE);
        } else {
            filter.setPageNumber(pageNumber);
            filter.setPageSize(pageLength);
        }
        filter.setBeginDate(dateTimeBegin);
        filter.setEndDate(dateTimeEnd);
        filter.setOrdering(Ordering.ASCENDING);
        result = qService.query(filter, alias);
        Iterator<HistoricItem> it = result.iterator();

        // Iterate through the data
        State lastState = null;
        while (it.hasNext()) {
            HistoricItem historicItem = it.next();
            State state = historicItem.getState();
            long timestamp = historicItem.getInstant().toEpochMilli();

            // For 'binary' states, we need to replicate the data
            // to avoid diagonal lines
            if (state instanceof OnOffType || state instanceof OpenClosedType) {
                if (lastState != null && !lastState.equals(state)) {
                    addData(dto, lastState, timestamp, displayState, item, pattern, options, targetUnit);
                    quantity++;
                }
            }

            addData(dto, state, timestamp, displayState, item, pattern, options, targetUnit);
            quantity++;
            lastState = state;
        }

        boolean addedBoundaryEnd = false;
        if (boundary) {
            // Get the value after the end time.
            FilterCriteria filterAfterEnd = new FilterCriteria();
            filterAfterEnd.setItemName(itemName);
            filterAfterEnd.setBeginDate(dateTimeEnd);
            filterAfterEnd.setPageSize(1);
            filterAfterEnd.setOrdering(Ordering.ASCENDING);
            result = qService.query(filterAfterEnd, alias);
            if (result.iterator().hasNext()) {
                long timestamp = dateTimeEnd.toInstant().toEpochMilli();
                State state = result.iterator().next().getState();
                addData(dto, state, timestamp, displayState, item, pattern, options, targetUnit);
                quantity++;
                addedBoundaryEnd = true;
            }
        }

        // only add the item state if it was requested and the boundary end was not added
        // if the boundary end was added, there is no need to add the item state moved to the end time
        if (itemState && !addedBoundaryEnd) {
            try {
                long time = Instant.now().toEpochMilli();
                // if the current time is after the requested end time, move the item state to the end time
                if (time > dateTimeEnd.toInstant().toEpochMilli()) {
                    time = dateTimeEnd.toInstant().toEpochMilli();
                }
                State state = itemRegistry.getItem(itemName).getState();
                if (state instanceof UnDefType) {
                    logger.debug("State of Item '{}' is undefined, not adding it to the response.", itemName);
                } else {
                    logger.debug("Adding state of Item '{}' to the response: {} - {}", itemName, time, state);
                    addData(dto, state, time, displayState, item, pattern, options, targetUnit);
                    quantity++;
                    dto.sortData();
                }
            } catch (ItemNotFoundException e) {
                logger.debug("Item '{}' not found, not adding the state to the response.", itemName);
                return null;
            }
        }

        dto.datapoints = Long.toString(quantity);
        return dto;
    }

    private @Nullable String getDisplayState(String itemName, @Nullable String pattern, List<StateOption> options,
            State state) {
        return ItemDisplayStateUtil.formatState(itemName, pattern, options, state, timeZoneProvider.getTimeZone());
    }

    private void addData(ItemHistoryDTO dto, State state, long timestamp, boolean displayState, @Nullable Item item,
            @Nullable String pattern, List<StateOption> options, @Nullable Unit<?> targetUnit) {
        if (state instanceof QuantityType<?> quantityState && targetUnit != null && item != null) {
            QuantityType<?> convertedState = quantityState.toInvertibleUnit(targetUnit);
            if (convertedState != null) {
                dto.addData(timestamp, convertedState);
            } else {
                logger.warn(
                        "Cannot convert state '{}' to unit '{}' for item '{}', excluding this state from the response",
                        state, targetUnit, item.getName());
            }
        } else if (displayState && item != null) {
            String displayStateStr = getDisplayState(item.getName(), pattern, options, state);
            dto.addData(timestamp, displayStateStr != null ? displayStateStr : state.toString());
        } else {
            dto.addData(timestamp, state);
        }
    }

    /**
     * Gets a list of persistence services currently configured in the system
     *
     * @return list of persistence services
     */
    private List<PersistenceServiceDTO> getPersistenceServiceList(Locale locale) {
        List<PersistenceServiceDTO> dtoList = new ArrayList<>();

        for (PersistenceService service : persistenceServiceRegistry.getAll()) {
            PersistenceServiceDTO serviceDTO = new PersistenceServiceDTO();
            serviceDTO.id = service.getId();
            serviceDTO.label = service.getLabel(locale);

            if (service instanceof ModifiablePersistenceService) {
                serviceDTO.type = MODIFYABLE;
            } else if (service instanceof QueryablePersistenceService) {
                serviceDTO.type = QUERYABLE;
            } else {
                serviceDTO.type = STANDARD;
            }

            dtoList.add(serviceDTO);
        }

        return dtoList;
    }

    private Response getServiceItemListDTO(@Nullable String serviceId, @Nullable String itemName) {
        // If serviceId is null, then use the default service
        String effectiveServiceId = serviceId != null ? serviceId : persistenceServiceRegistry.getDefaultId();

        if (effectiveServiceId == null) {
            logger.debug("No default persistence service.");
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No default persistence service.");
        }

        PersistenceService service = persistenceServiceRegistry.get(effectiveServiceId);
        if (service == null) {
            logger.debug("Persistence service not found '{}'.", effectiveServiceId);
            return JSONResponse.createErrorResponse(Status.NOT_FOUND,
                    "Persistence service not found: " + effectiveServiceId);
        }

        if (!(service instanceof QueryablePersistenceService)) {
            logger.debug("Persistence service not queryable '{}'.", effectiveServiceId);
            return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                    "Persistence service not queryable: " + effectiveServiceId);
        }

        QueryablePersistenceService qService = (QueryablePersistenceService) service;
        try {
            Set<PersistenceItemInfoDTO> itemInfo = createDTO(qService, itemName);
            if (itemInfo == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Item '" + itemName
                        + "' could not be found in persistence service '" + effectiveServiceId + "'");
            }

            return JSONResponse.createResponse(Status.OK, itemInfo, "");
        } catch (UnsupportedOperationException e) {
            return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                    "Not supported for persistence service: " + effectiveServiceId);
        }
    }

    protected @Nullable Set<PersistenceItemInfoDTO> createDTO(QueryablePersistenceService qService,
            @Nullable String itemName) throws UnsupportedOperationException {
        String serviceId = qService.getId();
        PersistenceServiceConfiguration config = persistenceServiceConfigurationRegistry.get(serviceId);
        Map<String, String> itemToAlias = config != null ? config.getAliases() : Map.of();

        Set<PersistenceItemInfo> itemInfo;
        if (itemName != null) {
            String alias = itemToAlias.get(itemName);
            PersistenceItemInfo singleItemInfo = qService.getItemInfo(itemName, alias);
            if (singleItemInfo == null) {
                return null;
            }
            itemInfo = Set.of(singleItemInfo);
        } else {
            itemInfo = qService.getItemInfo();
        }

        Set<PersistenceItemInfoDTO> mappedItemInfo = itemInfo.stream()
                .map(info -> new PersistenceItemInfoDTO(info.getName(), info.getCount(), info.getEarliest(),
                        info.getLatest()))
                .collect(Collectors.toSet());
        return mappedItemInfo;
    }

    @Schema(name = "PersistenceItemInfo")
    public record PersistenceItemInfoDTO(String name, @Nullable Integer count, @Nullable Date earliest,
            @Nullable Date latest) {
    }

    private Response deletePersistenceItemData(@Nullable String serviceId, String itemName, @Nullable String timeBegin,
            @Nullable String timeEnd) {
        // For deleting, we must specify a service id - don't use the default service
        if (serviceId == null || serviceId.isEmpty()) {
            logger.debug("Persistence service must be specified for delete operations.");
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "Persistence service must be specified for delete operations.");
        }

        PersistenceService service = persistenceServiceRegistry.get(serviceId);
        if (service == null) {
            logger.debug("Persistence service not found '{}'.", serviceId);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Persistence service not found: " + serviceId);
        }

        if (!(service instanceof ModifiablePersistenceService)) {
            logger.warn("Persistence service not modifiable '{}'.", serviceId);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "Persistence service not modifiable: " + serviceId);
        }

        if (timeBegin == null || timeEnd == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "The start and end time must be set");
        }

        ZonedDateTime dateTimeBegin = convertTime(timeBegin);
        ZonedDateTime dateTimeEnd = convertTime(timeEnd);
        if (dateTimeEnd.isBefore(dateTimeBegin)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Start time must be earlier than end time");
        }

        // First, get the value at the start time.
        // This is necessary for values that don't change often otherwise data will start after the start of the graph
        // (or not at all if there's no change during the graph period)
        FilterCriteria filter = new FilterCriteria();
        PersistenceServiceConfiguration config = persistenceServiceConfigurationRegistry.get(serviceId);
        String alias = config != null ? config.getAliases().get(itemName) : null;
        filter.setItemName(itemName);
        filter.setBeginDate(dateTimeBegin);
        filter.setEndDate(dateTimeEnd);

        ModifiablePersistenceService mService = (ModifiablePersistenceService) service;
        try {
            mService.remove(filter, alias);
        } catch (IllegalArgumentException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Invalid filter parameters.");
        }

        return Response.status(Status.OK).build();
    }

    private Response putItemState(@Nullable String serviceId, String itemName, String value, @Nullable String time) {
        // If serviceId is null, then use the default service
        String effectiveServiceId = serviceId != null ? serviceId : persistenceServiceRegistry.getDefaultId();

        PersistenceService service = persistenceServiceRegistry.get(effectiveServiceId);
        if (effectiveServiceId == null || service == null) {
            logger.warn("Persistence service not found '{}'.", effectiveServiceId);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "Persistence service not found: " + effectiveServiceId);
        }

        if (!(service instanceof ModifiablePersistenceService)) {
            logger.warn("Persistence service not modifiable '{}'.", effectiveServiceId);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "Persistence service not modifiable: " + effectiveServiceId);
        }

        Item item;
        try {
            item = itemRegistry.getItem(itemName);
        } catch (ItemNotFoundException e) {
            logger.warn("Item not found '{}'.", itemName);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Item not found: " + itemName);
        }

        // Try to parse a State from the input
        State state = TypeParser.parseState(item.getAcceptedDataTypes(), value);
        if (state == null) {
            // State could not be parsed
            logger.warn("Can't persist Item {} with invalid state '{}'.", itemName, value);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "State could not be parsed: " + value);
        }

        // Convert it to the state the item would hold, so the service receives it as it does the item state
        State itemState = item.toAcceptedState(state);
        if (itemState == null) {
            logger.warn("Can't persist Item {} with state '{}' that the Item does not accept.", itemName, value);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "State is not accepted by the Item: " + value);
        }

        ZonedDateTime dateTime = null;
        if (time != null && !time.isEmpty()) {
            dateTime = convertTime(time);
        }
        if (dateTime == null || dateTime.toEpochSecond() == 0) {
            logger.warn("Error with persistence store to {}. Time badly formatted {}.", itemName, time);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Time badly formatted.");
        }

        ModifiablePersistenceService mService = (ModifiablePersistenceService) service;
        PersistenceServiceConfiguration config = persistenceServiceConfigurationRegistry.get(effectiveServiceId);
        String alias = config != null ? config.getAliases().get(itemName) : null;
        mService.store(item, dateTime, itemState, alias);

        persistenceManager.handleExternalPersistenceDataChange(mService, item);

        return Response.status(Status.OK).build();
    }
}
