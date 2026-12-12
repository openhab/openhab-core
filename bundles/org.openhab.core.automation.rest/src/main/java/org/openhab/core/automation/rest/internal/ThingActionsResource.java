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
package org.openhab.core.automation.rest.internal;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.automation.Action;
import org.openhab.core.automation.Visibility;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.automation.handler.ActionHandler;
import org.openhab.core.automation.handler.ModuleHandlerFactory;
import org.openhab.core.automation.module.provider.AnnotationActionModuleTypeHelper;
import org.openhab.core.automation.type.ActionType;
import org.openhab.core.automation.type.Input;
import org.openhab.core.automation.type.ModuleTypeRegistry;
import org.openhab.core.automation.type.Output;
import org.openhab.core.automation.util.ActionInputsHelper;
import org.openhab.core.automation.util.ModuleBuilder;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.dto.ConfigDescriptionDTOMapper;
import org.openhab.core.config.core.dto.ConfigDescriptionParameterDTO;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.Stream2JSONInputStream;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingActionsScope;
import org.openhab.core.thing.binding.ThingHandler;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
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
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * The {@link ThingActionsResource} allows retrieving and executing thing actions via REST API
 *
 * @author Jan N. Klug - Initial contribution
 * @author Laurent Garnier - API enhanced to be able to run thing actions in Main UI
 */
@Component
@JakartarsResource
@JakartarsName(ThingActionsResource.PATH_THINGS)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(ThingActionsResource.PATH_THINGS)
@Tag(name = ThingActionsResource.PATH_THINGS)
@NonNullByDefault
public class ThingActionsResource implements RESTResource {
    public static final String PATH_THINGS = "actions";

    // regex matching an actionUid of the form "scope.actionName" or "scope.actionName#signatureHash", where the
    // scope itself may contain further dot-separated segments (e.g. "mqtt.awtrixlight.reboot") - only the final
    // segment is the action type id. "#" is URL encoded as "%23".
    static final String ACTION_UID_PATH_REGEX = "[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*(?:\\.[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*)+(?:%23[A-Fa-f0-9]+)?";

    private final LocaleService localeService;
    private final ModuleTypeRegistry moduleTypeRegistry;
    private final ActionInputsHelper actionInputsHelper;
    private final AnnotationActionModuleTypeHelper annotationActionModuleTypeHelper;

    Map<ThingUID, Map<String, List<String>>> thingActionsMap = new ConcurrentHashMap<>();
    private List<ModuleHandlerFactory> moduleHandlerFactories = new ArrayList<>();

    @Activate
    public ThingActionsResource(@Reference LocaleService localeService,
            @Reference ModuleTypeRegistry moduleTypeRegistry, @Reference ActionInputsHelper actionInputsHelper,
            @Reference AnnotationActionModuleTypeHelper annotationActionModuleTypeHelper) {
        this.localeService = localeService;
        this.moduleTypeRegistry = moduleTypeRegistry;
        this.actionInputsHelper = actionInputsHelper;
        this.annotationActionModuleTypeHelper = annotationActionModuleTypeHelper;
    }

    @Reference(policy = ReferencePolicy.DYNAMIC, cardinality = ReferenceCardinality.MULTIPLE)
    public void addThingActions(ThingActions thingActions) {
        ThingHandler handler = thingActions.getThingHandler();
        String scope = getScope(thingActions);
        if (handler != null && scope != null) {
            ThingUID thingUID = handler.getThing().getUID();
            Method[] methods = thingActions.getClass().getDeclaredMethods();
            List<String> actionUIDs = new ArrayList<>();
            for (Method method : methods) {
                if (!method.isAnnotationPresent(RuleAction.class)) {
                    continue;
                }
                actionUIDs.add(annotationActionModuleTypeHelper.getModuleIdFromMethod(scope, method));
            }
            if (actionUIDs.isEmpty()) {
                return;
            }
            Objects.requireNonNull(thingActionsMap.computeIfAbsent(thingUID, thingUid -> new ConcurrentHashMap<>()))
                    .put(scope, actionUIDs);
        }
    }

    public void removeThingActions(ThingActions thingActions) {
        ThingHandler handler = thingActions.getThingHandler();
        String scope = getScope(thingActions);
        if (handler != null && scope != null) {
            ThingUID thingUID = handler.getThing().getUID();
            Map<String, List<String>> actionMap = thingActionsMap.get(thingUID);
            if (actionMap != null) {
                actionMap.remove(scope);
                if (actionMap.isEmpty()) {
                    thingActionsMap.remove(thingUID);
                }
            }
        }
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addModuleHandlerFactory(ModuleHandlerFactory moduleHandlerFactory) {
        moduleHandlerFactories.add(moduleHandlerFactory);
    }

    protected void removeModuleHandlerFactory(ModuleHandlerFactory moduleHandlerFactory) {
        moduleHandlerFactories.remove(moduleHandlerFactory);
    }

    @GET
    @RolesAllowed({ Role.USER, Role.ADMIN })
    @Path("/{thingUID}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getAvailableActionsForThing", summary = "Get all available actions for provided thing UID", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = ThingActionDTO.class), uniqueItems = true))),
            @ApiResponse(responseCode = "204", description = "No actions found") })
    public Response getActions(@PathParam("thingUID") @Parameter(description = "thingUID") String thingUID,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language) {
        Locale locale = localeService.getLocale(language);
        ThingUID aThingUID = new ThingUID(thingUID);

        List<ThingActionDTO> actions = new ArrayList<>();
        Map<String, List<String>> thingActionsMap = this.thingActionsMap.get(aThingUID);
        if (thingActionsMap == null) {
            return Response.noContent().build();
        }

        // inspect ThingActions
        for (Map.Entry<String, List<String>> thingActionsEntry : thingActionsMap.entrySet()) {
            for (String actionUID : thingActionsEntry.getValue()) {
                ActionType actionType = (ActionType) moduleTypeRegistry.get(actionUID, locale);
                if (actionType == null) {
                    continue;
                }

                // Filter the configuration description parameters that correspond to inputs
                List<ConfigDescriptionParameter> inputParameters = new ArrayList<>();
                for (ConfigDescriptionParameter parameter : actionType.getConfigurationDescriptions()) {
                    if (actionType.getInputs().stream().anyMatch(i -> i.getName().equals(parameter.getName()))) {
                        inputParameters.add(parameter);
                    }
                }
                // If the resulting list of configuration description parameters is empty while the list of
                // inputs is not empty, this is because the conversion of inputs into configuration description
                // parameters failed for at least one input
                if (inputParameters.isEmpty() && !actionType.getInputs().isEmpty()) {
                    inputParameters = null;
                }

                ThingActionDTO actionDTO = new ThingActionDTO();
                actionDTO.actionUid = actionType.getUID();
                actionDTO.description = actionType.getDescription();
                actionDTO.label = actionType.getLabel();
                actionDTO.inputs = actionType.getInputs();
                actionDTO.inputConfigDescriptions = inputParameters == null ? null
                        : ConfigDescriptionDTOMapper.mapParameters(inputParameters);
                actionDTO.outputs = actionType.getOutputs();
                actionDTO.visibility = actionType.getVisibility();
                actions.add(actionDTO);
            }
        }

        return Response.ok().entity(new Stream2JSONInputStream(actions.stream())).build();
    }

    @POST
    @RolesAllowed({ Role.USER, Role.ADMIN })
    // accept actionUid in the form of "scope.actionTypeUid" or "scope.actionTypeUid#signatureHash", where the scope
    // itself may contain further dot-separated segments (e.g. "mqtt.awtrixlight.reboot") - only the final segment
    // is the action type id, see ACTION_UID_PATH_REGEX
    // # is URL encoded as %23
    @Path("/{thingUID}/{actionUid: " + ACTION_UID_PATH_REGEX + "}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "executeThingAction", summary = "Executes a thing action.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = Map.class))),
            @ApiResponse(responseCode = "404", description = "Action not found"),
            @ApiResponse(responseCode = "500", description = "Creation of action handler or execution failed") })
    public Response executeThingAction(@PathParam("thingUID") @Parameter(description = "thingUID") String thingUID,
            @PathParam("actionUid") @Parameter(description = "action type UID (including scope, separated by '.')") String actionTypeUid,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @Parameter(description = "action inputs as map (parameter name as key / argument as value)") Map<String, Object> actionInputs) {
        // Only the actions of this Thing may run here, since other action types are meant for rules, which only
        // administrators can create.
        if (!isActionOfThing(thingUID, actionTypeUid)) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }

        ActionType actionType = (ActionType) moduleTypeRegistry.get(actionTypeUid);
        if (actionType == null) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }

        String ruleUID = UUID.randomUUID().toString();

        Configuration configuration = new Configuration();
        configuration.put("config", thingUID);
        Action action = ModuleBuilder.createAction().withConfiguration(configuration)
                .withId(UUID.randomUUID().toString()).withTypeUID(actionTypeUid).build();

        ModuleHandlerFactory moduleHandlerFactory = moduleHandlerFactories.stream()
                .filter(f -> f.getTypes().contains(actionTypeUid)).findFirst().orElse(null);
        if (moduleHandlerFactory == null) {
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR).build();
        }

        ActionHandler handler = (ActionHandler) moduleHandlerFactory.getHandler(action, ruleUID);
        if (handler == null) {
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR).build();
        }

        try {
            Map<String, @Nullable Object> returnValue = Objects.requireNonNullElse(
                    handler.execute(actionInputsHelper.mapSerializedInputsToActionInputs(actionType, actionInputs)),
                    Map.of());
            moduleHandlerFactory.ungetHandler(action, ruleUID, handler);
            return Response.ok(returnValue).build();
        } catch (Exception e) {
            moduleHandlerFactory.ungetHandler(action, ruleUID, handler);
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR).entity(e).build();
        }
    }

    private boolean isActionOfThing(String thingUID, String actionTypeUid) {
        @Nullable
        Map<String, List<String>> actionsByScope;
        try {
            actionsByScope = thingActionsMap.get(new ThingUID(thingUID));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return actionsByScope != null
                && actionsByScope.values().stream().anyMatch(actionUIDs -> actionUIDs.contains(actionTypeUid));
    }

    private @Nullable String getScope(ThingActions actions) {
        ThingActionsScope scopeAnnotation = actions.getClass().getAnnotation(ThingActionsScope.class);
        if (scopeAnnotation == null) {
            return null;
        }
        return scopeAnnotation.name();
    }

    @Schema(name = "ThingAction")
    private static class ThingActionDTO {
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        public String actionUid = "";

        public @Nullable String label;
        public @Nullable String description;
        public @Nullable Visibility visibility;

        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        public List<Input> inputs = new ArrayList<>();

        public @Nullable List<ConfigDescriptionParameterDTO> inputConfigDescriptions;

        public List<Output> outputs = new ArrayList<>();
    }
}
