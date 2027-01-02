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
package org.openhab.core.io.rest.auth.internal;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.AuthenticatedUser;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserApiToken;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UserSession;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.Stream2JSONInputStream;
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
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;

/**
 * This resource provides REST endpoints for user management operations.
 * <p>
 * All endpoints require administrator privileges. The resource exposes the capabilities of the
 * {@link UserRegistry} which are otherwise only accessible via Karaf console commands.
 * <p>
 * Supported operations:
 * <ul>
 * <li>List all registered users</li>
 * <li>Get a specific user by name</li>
 * <li>Create a new user with roles</li>
 * <li>Update a user's role assignments</li>
 * <li>Change a user's password</li>
 * <li>Delete a user (with self-deletion protection)</li>
 * <li>List and revoke sessions per user or across all users</li>
 * <li>List and revoke API tokens per user or across all users</li>
 * </ul>
 *
 * @author Gabor Bicskei - Initial contribution
 * @author Stamate Viorel - Keep at least one administrator
 */
@Component(service = { RESTResource.class, UserResource.class })
@JakartarsResource
@JakartarsName(UserResource.PATH_USERS)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(UserResource.PATH_USERS)
@RolesAllowed({ Role.ADMIN })
@SecurityRequirement(name = "oauth2", scopes = { "admin" })
@Tag(name = TokenResource.PATH_AUTH)
@NonNullByDefault
public class UserResource implements RESTResource {

    private final Logger logger = LoggerFactory.getLogger(UserResource.class);

    /** The URI path to this resource */
    public static final String PATH_USERS = "auth/users";

    // users with such a name could be created, but not be changed or deleted through this resource afterwards
    private static final Set<String> RESERVED_NAMES = Set.of(".", "..", "apitokens", "sessions");
    private static final String UNSUPPORTED_IN_PATH = "/\\%";

    /** The set of valid role names that can be assigned to users */
    private static final Set<String> VALID_ROLES = Set.of(Role.ADMIN, Role.USER);

    private final UserRegistry userRegistry;

    @Activate
    public UserResource(final @Reference UserRegistry userRegistry) {
        this.userRegistry = userRegistry;
    }

    // --- User CRUD endpoints ---

    /**
     * Returns all registered users as a JSON array.
     *
     * @return a {@link Response} containing a JSON array of {@link UserDTO} objects
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getUsers", summary = "Get all registered users.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = UserDTO.class)))) })
    public Response getUsers() {
        Stream<UserDTO> users = userRegistry.getAll().stream().map(UserDTO::new);
        return Response.ok(new Stream2JSONInputStream(users)).build();
    }

    /**
     * Returns a specific user identified by the given user ID (username).
     *
     * @param userId the username to look up
     * @return a {@link Response} containing the {@link UserDTO}, or 404 if not found
     */
    @GET
    @Path("/{userId}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getUserById", summary = "Get a specific user by user ID.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = UserDTO.class))),
            @ApiResponse(responseCode = "404", description = "User not found") })
    public Response getUser(@PathParam("userId") String userId) {
        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }
        return JSONResponse.createResponse(Status.OK, new UserDTO(user), null);
    }

    /**
     * Creates a new user with the given name, password, and roles.
     * <p>
     * The roles must be valid framework roles ({@link Role#ADMIN} or {@link Role#USER}).
     * Returns 409 if a user with the given name already exists.
     *
     * @param data the {@link CreateUserDTO} containing name, password, and roles
     * @return a {@link Response} containing the created {@link UserDTO}, or an error response
     */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "createUser", summary = "Create a new user.", responses = {
            @ApiResponse(responseCode = "201", description = "User created", content = @Content(schema = @Schema(implementation = UserDTO.class))),
            @ApiResponse(responseCode = "400", description = "Missing or invalid fields"),
            @ApiResponse(responseCode = "409", description = "User already exists") })
    public Response createUser(@Nullable CreateUserDTO data) {
        if (data == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "A user is required.");
        }
        String name = data.name;
        String password = data.password;
        Collection<String> roles = data.roles;

        if (name == null || name.isBlank()) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "A name is required.");
        }
        if (RESERVED_NAMES.contains(name) || name.chars().anyMatch(c -> UNSUPPORTED_IN_PATH.indexOf(c) >= 0)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "This name cannot be used for a user.");
        }
        if (password == null || password.isEmpty()) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "A password is required.");
        }
        if (roles == null || roles.isEmpty()) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "At least one role is required.");
        }
        if (!areValidRoles(roles)) {
            return invalidRoles();
        }

        if (userRegistry.get(name) != null) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, "A user with name '" + name + "' already exists.");
        }

        User newUser;
        try {
            newUser = userRegistry.register(name, password, new HashSet<>(roles));
        } catch (IllegalArgumentException e) {
            // the name was registered in the meantime, e.g. by a request that ran at the same time
            return JSONResponse.createErrorResponse(Status.CONFLICT, "A user with name '" + name + "' already exists.");
        }
        logger.info("Created user '{}'", name);
        return JSONResponse.createResponse(Status.CREATED, new UserDTO(newUser), null);
    }

    /**
     * Replaces all roles of a user with the provided set of roles.
     * <p>
     * The roles must be valid framework roles ({@link Role#ADMIN} or {@link Role#USER}).
     *
     * @param userId the username of the user to update
     * @param roles the new set of roles to assign
     * @return a {@link Response} containing the updated {@link UserDTO}, or an error response
     */
    @PUT
    @Path("/{userId}/roles")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "updateUserRoles", summary = "Update the roles of a user (replaces all existing roles).", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = UserDTO.class))),
            @ApiResponse(responseCode = "400", description = "Invalid roles"),
            @ApiResponse(responseCode = "404", description = "User not found"),
            @ApiResponse(responseCode = "409", description = "The user is the last administrator, or was changed in the meantime") })
    public synchronized Response updateUserRoles(@PathParam("userId") String userId, @Nullable Set<String> roles) {
        if (roles == null || !areValidRoles(roles)) {
            return invalidRoles();
        }
        if (roles.isEmpty()) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "At least one role is required.");
        }

        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }
        if (!(user instanceof ManagedUser managedUser)) {
            return JSONResponse.createErrorResponse(Status.INTERNAL_SERVER_ERROR,
                    "Cannot update roles for user: " + userId);
        }

        if (!roles.contains(Role.ADMIN) && isLastAdministrator(user)) {
            return lastAdministrator();
        }

        managedUser.setRoles(new HashSet<>(roles));
        // The registry only stores its current record of the user, so a record read before the user was removed, or
        // removed and added again, is not stored.
        if (userRegistry.update(managedUser) == null) {
            return JSONResponse.createErrorResponse(Status.CONFLICT,
                    "The user was changed in the meantime, try again: " + userId);
        }
        logger.info("Updated roles for user '{}' to {}", userId, roles);
        return JSONResponse.createResponse(Status.OK, new UserDTO(managedUser), null);
    }

    /**
     * Changes the password of the specified user. All sessions of the user end, as they were obtained with the old
     * password. API tokens stay valid.
     *
     * @param userId the username of the user whose password should be changed
     * @param data the {@link ChangePasswordDTO} containing the new password
     * @return a {@link Response} with status 200 on success, or an error response
     */
    @PUT
    @Path("/{userId}/password")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "changeUserPassword", summary = "Change the password of a user.", description = "All sessions of the user end. API tokens stay valid.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "400", description = "Missing required fields"),
            @ApiResponse(responseCode = "404", description = "User not found") })
    public Response changeUserPassword(@PathParam("userId") String userId, @Nullable ChangePasswordDTO data) {
        String newPassword = data == null ? null : data.newPassword;
        if (newPassword == null || newPassword.isEmpty()) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "A new password is required.");
        }

        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }

        userRegistry.changePassword(user, newPassword);
        logger.info("Changed password for user '{}'", userId);
        return Response.ok().build();
    }

    /**
     * Deletes a user from the registry.
     * <p>
     * A user cannot delete their own account (self-deletion protection).
     *
     * @param userId the username of the user to delete
     * @param securityContext the JAX-RS security context to identify the current user
     * @return a {@link Response} with status 200 on success, or an error response
     */
    @DELETE
    @Path("/{userId}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "deleteUser", summary = "Delete a user.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "400", description = "Cannot delete own account"),
            @ApiResponse(responseCode = "404", description = "User not found"),
            @ApiResponse(responseCode = "405", description = "User is not editable"),
            @ApiResponse(responseCode = "409", description = "The user is the last administrator") })
    public synchronized Response deleteUser(@PathParam("userId") String userId,
            @Context SecurityContext securityContext) {
        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }

        if (securityContext.getUserPrincipal() != null
                && user.getName().equals(securityContext.getUserPrincipal().getName())) {
            logger.warn("Rejected attempt to delete own account '{}'", userId);
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Cannot delete your own account.");
        }
        if (isLastAdministrator(user)) {
            return lastAdministrator();
        }

        // the registry only removes users of its managed provider
        if (userRegistry.remove(userId) == null) {
            return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED,
                    "User '" + userId + "' is not editable.");
        }
        logger.info("Deleted user '{}'", userId);
        return Response.ok().build();
    }

    private static boolean areValidRoles(Collection<String> roles) {
        return roles.stream().noneMatch(Objects::isNull) && VALID_ROLES.containsAll(roles);
    }

    private static Response invalidRoles() {
        return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Invalid roles. Allowed values: " + VALID_ROLES);
    }

    /**
     * Checks whether nobody could manage users anymore without this user.
     */
    private boolean isLastAdministrator(User user) {
        return user.getRoles().contains(Role.ADMIN) && userRegistry.getAll().stream()
                .noneMatch(other -> !other.getName().equals(user.getName()) && other.getRoles().contains(Role.ADMIN));
    }

    private static Response lastAdministrator() {
        return JSONResponse.createErrorResponse(Status.CONFLICT, "At least one administrator is required.");
    }

    // --- Session management endpoints ---

    /**
     * Returns all sessions across all users.
     * <p>
     * Supports optional filtering by username, sorting, and pagination.
     * When {@code pagelength} is 0 (default), all matching sessions are returned.
     *
     * @param user optional text the user name must contain, ignoring case
     * 
     * @param page the page number (0-based)
     * @param pagelength the number of entries per page (0 = no paging, returns all)
     * @param orderby field to sort by: user, createdTime, lastRefreshTime (default lastRefreshTime)
     * @param order sort direction: asc or desc (default desc)
     * @return a {@link Response} containing a JSON array of {@link AdminUserSessionDTO} objects
     */
    @GET
    @Path("/sessions")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getAllUserSessions", summary = "Get all sessions across all users.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = AdminUserSessionDTO.class)))),
            @ApiResponse(responseCode = "400", description = "The page is negative") })
    public Response getAllSessions(
            @Parameter(description = "Only users whose name contains this text, ignoring case.") @QueryParam("user") @Nullable String user,
            @Parameter(description = "Page number of data to return. This parameter will enable paging.") @QueryParam("page") int page,
            @Parameter(description = "The length of each page.") @QueryParam("pagelength") int pagelength,
            @Parameter(description = "Order by field: user, createdTime, lastRefreshTime.") @QueryParam("orderby") @Nullable String orderby,
            @Parameter(description = "Sort direction: asc or desc.") @QueryParam("order") @Nullable String order) {
        if (page < 0) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "The page must not be negative.");
        }
        Stream<AdminUserSessionDTO> sessions = userRegistry.getAll().stream()
                .filter(AuthenticatedUser.class::isInstance).map(AuthenticatedUser.class::cast)
                .flatMap(u -> u.getSessions().stream().map(s -> toAdminSessionDTO(u.getName(), s)));

        // Filter by user
        if (user != null && !user.isEmpty()) {
            String part = user.toLowerCase(Locale.ROOT);
            sessions = sessions.filter(s -> s.user.toLowerCase(Locale.ROOT).contains(part));
        }

        // Sort
        String sortField = (orderby != null) ? orderby : "lastRefreshTime";
        boolean ascending = "asc".equalsIgnoreCase(order);
        Comparator<AdminUserSessionDTO> comparator = switch (sortField) {
            case "user" -> Comparator.comparing(s -> s.user);
            case "createdTime" -> Comparator.comparing(s -> s.createdTime);
            default -> Comparator.comparing(s -> s.lastRefreshTime);
        };
        if (!ascending) {
            comparator = comparator.reversed();
        }
        List<AdminUserSessionDTO> sorted = sessions.sorted(comparator).collect(Collectors.toList());

        // Paginate
        Stream<AdminUserSessionDTO> result = sorted.stream();
        if (pagelength > 0) {
            result = result.skip((long) page * pagelength).limit(pagelength);
        }

        return Response.ok(new Stream2JSONInputStream(result)).build();
    }

    /**
     * Returns all sessions for a specific user.
     *
     * @param userId the username to look up
     * @return a {@link Response} containing a JSON array of {@link UserSessionDTO} objects
     */
    @GET
    @Path("/{userId}/sessions")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getUserSessions", summary = "Get all sessions for a specific user.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = UserSessionDTO.class)))),
            @ApiResponse(responseCode = "400", description = "User authentication is not managed by openHAB"),
            @ApiResponse(responseCode = "404", description = "User not found") })
    public Response getUserSessions(@PathParam("userId") String userId) {
        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "User authentication is not managed by openHAB");
        }

        Stream<UserSessionDTO> sessions = authenticatedUser.getSessions().stream().map(this::toSessionDTO);
        return Response.ok(new Stream2JSONInputStream(sessions)).build();
    }

    /**
     * Revokes a specific session for a user.
     * <p>
     * The session is identified by its ID prefix (the part before the first dash),
     * matching the security pattern used in {@link TokenResource}.
     *
     * @param userId the username of the session owner
     * @param sessionId the session ID prefix
     * @return a {@link Response} with status 200 on success, or an error response
     */
    @DELETE
    @Path("/{userId}/sessions/{sessionId}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "revokeUserSession", summary = "Revoke a specific session for a user.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "User or session not found"),
            @ApiResponse(responseCode = "409", description = "The session ID matches more than one session") })
    public Response revokeUserSession(@PathParam("userId") String userId, @PathParam("sessionId") String sessionId) {
        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }

        // the listings only show the first part of a session ID, which two sessions can share
        List<UserSession> sessions = authenticatedUser.getSessions().stream()
                .filter(s -> s.getSessionId().startsWith(sessionId + "-")).toList();
        if (sessions.isEmpty()) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Session not found: " + sessionId);
        }
        if (sessions.size() > 1) {
            return JSONResponse.createErrorResponse(Status.CONFLICT,
                    "The session ID " + sessionId + " matches more than one session.");
        }
        userRegistry.removeUserSession(user, sessions.getFirst());
        logger.info("Revoked session '{}' for user '{}'", sessionId, userId);
        return Response.ok().build();
    }

    // --- API token management endpoints ---

    /**
     * Returns all API tokens across all users.
     * <p>
     * Supports optional filtering by username, sorting, and pagination.
     * When {@code pagelength} is 0 (default), all matching tokens are returned.
     *
     * @param user optional text the user name must contain, ignoring case
     * 
     * @param page the page number (0-based)
     * @param pagelength the number of entries per page (0 = no paging, returns all)
     * @param orderby field to sort by: user, name, createdTime (default createdTime)
     * @param order sort direction: asc or desc (default desc)
     * @return a {@link Response} containing a JSON array of {@link AdminUserApiTokenDTO} objects
     */
    @GET
    @Path("/apitokens")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getAllUserApiTokens", summary = "Get all API tokens across all users.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = AdminUserApiTokenDTO.class)))),
            @ApiResponse(responseCode = "400", description = "The page is negative") })
    public Response getAllApiTokens(
            @Parameter(description = "Only users whose name contains this text, ignoring case.") @QueryParam("user") @Nullable String user,
            @Parameter(description = "Page number of data to return. This parameter will enable paging.") @QueryParam("page") int page,
            @Parameter(description = "The length of each page.") @QueryParam("pagelength") int pagelength,
            @Parameter(description = "Order by field: user, name, createdTime.") @QueryParam("orderby") @Nullable String orderby,
            @Parameter(description = "Sort direction: asc or desc.") @QueryParam("order") @Nullable String order) {
        if (page < 0) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "The page must not be negative.");
        }
        Stream<AdminUserApiTokenDTO> tokens = userRegistry.getAll().stream().filter(AuthenticatedUser.class::isInstance)
                .map(AuthenticatedUser.class::cast)
                .flatMap(u -> u.getApiTokens().stream().map(t -> toAdminApiTokenDTO(u.getName(), t)));

        // Filter by user
        if (user != null && !user.isEmpty()) {
            String part = user.toLowerCase(Locale.ROOT);
            tokens = tokens.filter(t -> t.user.toLowerCase(Locale.ROOT).contains(part));
        }

        // Sort
        String sortField = (orderby != null) ? orderby : "createdTime";
        boolean ascending = "asc".equalsIgnoreCase(order);
        Comparator<AdminUserApiTokenDTO> comparator = switch (sortField) {
            case "user" -> Comparator.comparing(t -> t.user);
            case "name" -> Comparator.comparing(t -> t.name);
            default -> Comparator.comparing(t -> t.createdTime);
        };
        if (!ascending) {
            comparator = comparator.reversed();
        }
        List<AdminUserApiTokenDTO> sorted = tokens.sorted(comparator).collect(Collectors.toList());

        // Paginate
        Stream<AdminUserApiTokenDTO> result = sorted.stream();
        if (pagelength > 0) {
            result = result.skip((long) page * pagelength).limit(pagelength);
        }

        return Response.ok(new Stream2JSONInputStream(result)).build();
    }

    /**
     * Returns all API tokens for a specific user.
     *
     * @param userId the username to look up
     * @return a {@link Response} containing a JSON array of {@link UserApiTokenDTO} objects
     */
    @GET
    @Path("/{userId}/apitokens")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getUserApiTokens", summary = "Get all API tokens for a specific user.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = UserApiTokenDTO.class)))),
            @ApiResponse(responseCode = "400", description = "User authentication is not managed by openHAB"),
            @ApiResponse(responseCode = "404", description = "User not found") })
    public Response getUserApiTokens(@PathParam("userId") String userId) {
        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "User authentication is not managed by openHAB");
        }

        Stream<UserApiTokenDTO> tokens = authenticatedUser.getApiTokens().stream().map(this::toApiTokenDTO);
        return Response.ok(new Stream2JSONInputStream(tokens)).build();
    }

    /**
     * Revokes a specific API token for a user.
     *
     * @param userId the username of the token owner
     * @param tokenName the name of the API token to revoke
     * @return a {@link Response} with status 200 on success, or an error response
     */
    @DELETE
    @Path("/{userId}/apitokens/{tokenName}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "revokeUserApiToken", summary = "Revoke a specific API token for a user.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "User or API token not found") })
    public Response revokeUserApiToken(@PathParam("userId") String userId, @PathParam("tokenName") String tokenName) {
        User user = userRegistry.get(userId);
        if (user == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "User not found: " + userId);
        }

        Optional<UserApiToken> apiToken = authenticatedUser.getApiTokens().stream()
                .filter(t -> t.getName().equals(tokenName)).findAny();
        if (apiToken.isEmpty()) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "API token not found: " + tokenName);
        }

        userRegistry.removeUserApiToken(user, apiToken.get());
        logger.info("Revoked API token '{}' for user '{}'", tokenName, userId);
        return Response.ok().build();
    }

    // --- DTO conversion helpers ---

    private UserSessionDTO toSessionDTO(UserSession session) {
        return new UserSessionDTO(session.getSessionId().split("-")[0], session.getCreatedTime(),
                session.getLastRefreshTime(), session.getClientId(), session.getScope());
    }

    private AdminUserSessionDTO toAdminSessionDTO(String userName, UserSession session) {
        return new AdminUserSessionDTO(userName, session.getSessionId().split("-")[0], session.getCreatedTime(),
                session.getLastRefreshTime(), session.getClientId(), session.getScope());
    }

    private UserApiTokenDTO toApiTokenDTO(UserApiToken apiToken) {
        return new UserApiTokenDTO(apiToken.getName(), apiToken.getCreatedTime(), apiToken.getScope());
    }

    private AdminUserApiTokenDTO toAdminApiTokenDTO(String userName, UserApiToken apiToken) {
        return new AdminUserApiTokenDTO(userName, apiToken.getName(), apiToken.getCreatedTime(), apiToken.getScope());
    }
}
