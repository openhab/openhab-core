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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserApiToken;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UserSession;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link UserResource}.
 *
 * @author Gabor Bicskei - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class UserResourceTest {

    private @Mock @NonNullByDefault({}) UserRegistry userRegistry;
    private @Mock @NonNullByDefault({}) SecurityContext securityContext;
    private @Mock @NonNullByDefault({}) Principal principal;

    private @NonNullByDefault({}) UserResource userResource;

    @BeforeEach
    public void setUp() {
        userResource = new UserResource(userRegistry);
        when(securityContext.getUserPrincipal()).thenReturn(principal);
        when(principal.getName()).thenReturn("admin");
        // The registry answers null when it did not store the record, anything else means it was stored.
        when(userRegistry.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    // --- GET /auth/users ---

    @Test
    public void testGetUsersReturnsAllUsers() {
        ManagedUser user1 = createManagedUser("admin", Set.of("administrator"));
        ManagedUser user2 = createManagedUser("john", Set.of("user"));
        when(userRegistry.getAll()).thenReturn(List.of(user1, user2));

        Response response = userResource.getUsers();

        assertThat(response.getStatus(), is(200));
    }

    @Test
    public void testGetUsersReturnsEmptyList() {
        when(userRegistry.getAll()).thenReturn(List.of());

        Response response = userResource.getUsers();

        assertThat(response.getStatus(), is(200));
    }

    // --- GET /auth/users/{userId} ---

    @Test
    public void testGetUserReturnsUserWhenFound() {
        ManagedUser user = createManagedUser("admin", Set.of("administrator"));
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.getUser("admin");

        assertThat(response.getStatus(), is(200));
    }

    @Test
    public void testGetUserReturns404WhenNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.getUser("unknown");

        assertThat(response.getStatus(), is(404));
    }

    // --- POST /auth/users ---

    @Test
    public void testCreateUserSuccess() {
        ManagedUser newUser = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(null);
        when(userRegistry.register(eq("john"), eq("secret123"), any())).thenReturn(newUser);

        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "secret123";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(201));
        verify(userRegistry).register(eq("john"), eq("secret123"), eq(new HashSet<>(List.of("user"))));
    }

    @Test
    public void testCreateUserReturns400WhenNameMissing() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = null;
        dto.password = "secret123";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns400WhenNameEmpty() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "";
        dto.password = "secret123";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns400WhenPasswordMissing() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = null;
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns400WhenPasswordEmpty() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns400WhenRolesMissing() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "secret123";
        dto.roles = null;

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns400WhenRolesEmpty() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "secret123";
        dto.roles = List.of();

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns400WhenRolesInvalid() {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "secret123";
        dto.roles = List.of("superadmin");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns409WhenUserAlreadyExists() {
        ManagedUser existingUser = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(existingUser);

        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "secret123";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(409));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testCreateUserReturns409WhenTheNameWasRegisteredInTheMeantime() {
        when(userRegistry.get("john")).thenReturn(null);
        when(userRegistry.register(eq("john"), any(), any())).thenThrow(new IllegalArgumentException("exists"));

        CreateUserDTO dto = new CreateUserDTO();
        dto.name = "john";
        dto.password = "secret123";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(409));
    }

    // --- PUT /auth/users/{userId}/roles ---

    @Test
    public void testUpdateUserRolesSuccess() {
        ManagedUser user = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(user);

        Response response = userResource.updateUserRoles("john", Set.of("user", "administrator"));

        assertThat(response.getStatus(), is(200));
        verify(userRegistry).update(user);
    }

    @Test
    public void testUpdateUserRolesReturns409WhenTheRecordWasNotStored() {
        ManagedUser user = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(user);
        when(userRegistry.update(user)).thenReturn(null);

        Response response = userResource.updateUserRoles("john", Set.of("user", "administrator"));

        assertThat(response.getStatus(), is(409));
    }

    @Test
    public void testUpdateUserRolesReturns400WhenRolesInvalid() {
        Response response = userResource.updateUserRoles("john", Set.of("superadmin"));

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).update(any());
    }

    @Test
    public void testUpdateUserRolesReturns404WhenNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.updateUserRoles("unknown", Set.of("user"));

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).update(any());
    }

    @Test
    public void testUpdateUserRolesReturns500WhenNotManagedUser() {
        User mockUser = when(org.mockito.Mockito.mock(User.class).getName()).thenReturn("external").getMock();
        when(userRegistry.get("external")).thenReturn(mockUser);

        Response response = userResource.updateUserRoles("external", Set.of("user"));

        assertThat(response.getStatus(), is(500));
        verify(userRegistry, never()).update(any());
    }

    // --- PUT /auth/users/{userId}/password ---

    @Test
    public void testChangeUserPasswordSuccess() {
        ManagedUser user = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(user);

        ChangePasswordDTO dto = new ChangePasswordDTO();
        dto.newPassword = "newSecret456";

        Response response = userResource.changeUserPassword("john", dto);

        assertThat(response.getStatus(), is(200));
        verify(userRegistry).changePassword(user, "newSecret456");
    }

    @Test
    public void testChangeUserPasswordReturns404WhenNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        ChangePasswordDTO dto = new ChangePasswordDTO();
        dto.newPassword = "newSecret456";

        Response response = userResource.changeUserPassword("unknown", dto);

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).changePassword(any(), any());
    }

    @Test
    public void testChangeUserPasswordReturns400WhenPasswordMissing() {
        ChangePasswordDTO dto = new ChangePasswordDTO();
        dto.newPassword = null;

        Response response = userResource.changeUserPassword("john", dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).changePassword(any(), any());
    }

    @Test
    public void testChangeUserPasswordReturns400WhenPasswordEmpty() {
        ChangePasswordDTO dto = new ChangePasswordDTO();
        dto.newPassword = "";

        Response response = userResource.changeUserPassword("john", dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).changePassword(any(), any());
    }

    // --- DELETE /auth/users/{userId} ---

    @Test
    public void testDeleteUserSuccess() {
        ManagedUser user = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(user);
        when(userRegistry.remove("john")).thenReturn(user);

        Response response = userResource.deleteUser("john", securityContext);

        assertThat(response.getStatus(), is(200));
        verify(userRegistry).remove("john");
    }

    @Test
    public void testDeleteUserReturns405WhenTheRegistryCannotRemoveTheUser() {
        ManagedUser user = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(user);
        when(userRegistry.remove("john")).thenReturn(null);

        Response response = userResource.deleteUser("john", securityContext);

        assertThat(response.getStatus(), is(405));
    }

    @Test
    public void testDeleteUserReturns404WhenNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.deleteUser("unknown", securityContext);

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).remove(any());
    }

    @Test
    public void testDeleteUserReturns400WhenDeletingSelf() {
        ManagedUser user = createManagedUser("admin", Set.of("administrator"));
        when(userRegistry.get("admin")).thenReturn(user);
        when(principal.getName()).thenReturn("admin");

        Response response = userResource.deleteUser("admin", securityContext);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).remove(any());
    }

    // --- GET /auth/users/sessions (all users) ---

    @Test
    public void testGetAllSessionsReturnsSessionsFromAllUsers() throws IOException {
        ManagedUser user1 = createManagedUserWithSessions("admin", 2);
        ManagedUser user2 = createManagedUserWithSessions("john", 1);
        when(userRegistry.getAll()).thenReturn(List.of(user1, user2));

        Response response = userResource.getAllSessions(null, 0, 0, "user", "asc");

        assertThat(response.getStatus(), is(200));
        assertThat(field(readList(response), "user"), is(List.of("admin", "admin", "john")));
    }

    @Test
    public void testGetAllSessionsReturnsEmptyWhenNoSessions() throws IOException {
        ManagedUser user = createManagedUser("admin", Set.of("administrator"));
        when(userRegistry.getAll()).thenReturn(List.of(user));

        Response response = userResource.getAllSessions(null, 0, 0, null, null);

        assertThat(response.getStatus(), is(200));
        assertThat(readList(response).size(), is(0));
    }

    @Test
    public void testGetAllSessionsPagination() throws IOException {
        ManagedUser user = createManagedUserWithSessions("admin", 5);
        when(userRegistry.getAll()).thenReturn(List.of(user));

        // newest refresh first by default
        assertThat(field(readList(userResource.getAllSessions(null, 0, 2, null, null)), "sessionId"),
                is(List.of("sess4", "sess3")));
        assertThat(field(readList(userResource.getAllSessions(null, 1, 2, null, null)), "sessionId"),
                is(List.of("sess2", "sess1")));
        assertThat(field(readList(userResource.getAllSessions(null, 2, 2, null, null)), "sessionId"),
                is(List.of("sess0")));
    }

    @Test
    public void testGetAllSessionsNoPagingWhenPageLengthZero() throws IOException {
        ManagedUser user = createManagedUserWithSessions("admin", 3);
        when(userRegistry.getAll()).thenReturn(List.of(user));

        // pagelength 0 means return all
        Response response = userResource.getAllSessions(null, 0, 0, null, null);

        assertThat(response.getStatus(), is(200));
        assertThat(readList(response).size(), is(3));
    }

    @Test
    public void testGetAllSessionsFilterByUser() throws IOException {
        ManagedUser user1 = createManagedUserWithSessions("admin", 2);
        ManagedUser user2 = createManagedUserWithSessions("john", 1);
        when(userRegistry.getAll()).thenReturn(List.of(user1, user2));

        Response response = userResource.getAllSessions("john", 0, 0, null, null);

        assertThat(response.getStatus(), is(200));
        List<Map<String, Object>> sessions = readList(response);
        assertThat(field(sessions, "user"), is(List.of("john")));
        assertThat(field(sessions, "sessionId"), is(List.of("sess0")));
    }

    @Test
    public void testGetAllSessionsOrderBy() throws IOException {
        ManagedUser user = createManagedUserWithSessions("admin", 3);
        when(userRegistry.getAll()).thenReturn(List.of(user));

        assertThat(field(readList(userResource.getAllSessions(null, 0, 0, "lastRefreshTime", "asc")), "sessionId"),
                is(List.of("sess0", "sess1", "sess2")));
        assertThat(field(readList(userResource.getAllSessions(null, 0, 0, "lastRefreshTime", "desc")), "sessionId"),
                is(List.of("sess2", "sess1", "sess0")));
    }

    // --- GET /auth/users/{userId}/sessions ---

    @Test
    public void testGetUserSessionsReturnsSessionsForUser() {
        ManagedUser user = createManagedUserWithSessions("admin", 2);
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.getUserSessions("admin");

        assertThat(response.getStatus(), is(200));
    }

    @Test
    public void testGetUserSessionsReturns404WhenUserNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.getUserSessions("unknown");

        assertThat(response.getStatus(), is(404));
    }

    @Test
    public void testGetUserSessionsReturns400WhenNotManagedUser() {
        User mockUser = when(org.mockito.Mockito.mock(User.class).getName()).thenReturn("external").getMock();
        when(userRegistry.get("external")).thenReturn(mockUser);

        Response response = userResource.getUserSessions("external");

        assertThat(response.getStatus(), is(400));
    }

    // --- DELETE /auth/users/{userId}/sessions/{sessionId} ---

    @Test
    public void testRevokeUserSessionSuccess() {
        ManagedUser user = createManagedUserWithSessions("admin", 1);
        when(userRegistry.get("admin")).thenReturn(user);
        // session ID is "session-0-uuid...", prefix is "session-0"
        // but our helper creates "sess0-xxxxx", so prefix is "sess0"

        Response response = userResource.revokeUserSession("admin", "sess0");

        assertThat(response.getStatus(), is(200));
        verify(userRegistry).removeUserSession(eq(user), any(UserSession.class));
    }

    @Test
    public void testRevokeUserSessionReturns404WhenUserNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.revokeUserSession("unknown", "sess0");

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).removeUserSession(any(), any());
    }

    @Test
    public void testRevokeUserSessionReturns404WhenSessionNotFound() {
        ManagedUser user = createManagedUserWithSessions("admin", 1);
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.revokeUserSession("admin", "nonexistent");

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).removeUserSession(any(), any());
    }

    @Test
    public void testRevokeUserSessionReturns409WhenTheIdMatchesSeveralSessions() {
        ManagedUser user = createManagedUser("admin", Set.of("administrator"));
        user.setSessions(new ArrayList<>(List.of(
                new UserSession("12345678-1111-4111-8111-111111111111", "refresh1", "client1", "http://localhost:8080",
                        "admin"),
                new UserSession("12345678-2222-4222-8222-222222222222", "refresh2", "client2", "http://localhost:8080",
                        "admin"))));
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.revokeUserSession("admin", "12345678");

        assertThat(response.getStatus(), is(409));
        verify(userRegistry, never()).removeUserSession(any(), any());
    }

    // --- GET /auth/users/apitokens (all users) ---

    @Test
    public void testGetAllApiTokensReturnsTokensFromAllUsers() throws IOException {
        ManagedUser user1 = createManagedUserWithTokens("admin", 2);
        ManagedUser user2 = createManagedUserWithTokens("john", 1);
        when(userRegistry.getAll()).thenReturn(List.of(user1, user2));

        Response response = userResource.getAllApiTokens(null, 0, 0, "user", "asc");

        assertThat(response.getStatus(), is(200));
        assertThat(field(readList(response), "user"), is(List.of("admin", "admin", "john")));
    }

    @Test
    public void testGetAllApiTokensReturnsEmptyWhenNoTokens() throws IOException {
        ManagedUser user = createManagedUser("admin", Set.of("administrator"));
        when(userRegistry.getAll()).thenReturn(List.of(user));

        Response response = userResource.getAllApiTokens(null, 0, 0, null, null);

        assertThat(response.getStatus(), is(200));
        assertThat(readList(response).size(), is(0));
    }

    @Test
    public void testGetAllApiTokensPagination() throws IOException {
        ManagedUser user = createManagedUserWithTokens("admin", 5);
        when(userRegistry.getAll()).thenReturn(List.of(user));

        assertThat(field(readList(userResource.getAllApiTokens(null, 0, 2, "name", "asc")), "name"),
                is(List.of("token-0", "token-1")));
        assertThat(field(readList(userResource.getAllApiTokens(null, 1, 2, "name", "asc")), "name"),
                is(List.of("token-2", "token-3")));
        assertThat(field(readList(userResource.getAllApiTokens(null, 2, 2, "name", "asc")), "name"),
                is(List.of("token-4")));
    }

    @Test
    public void testGetAllApiTokensNoPagingWhenPageLengthZero() throws IOException {
        ManagedUser user = createManagedUserWithTokens("admin", 3);
        when(userRegistry.getAll()).thenReturn(List.of(user));

        // pagelength 0 means return all
        Response response = userResource.getAllApiTokens(null, 0, 0, null, null);

        assertThat(response.getStatus(), is(200));
        assertThat(readList(response).size(), is(3));
    }

    @Test
    public void testGetAllApiTokensFilterByUser() throws IOException {
        ManagedUser user1 = createManagedUserWithTokens("admin", 2);
        ManagedUser user2 = createManagedUserWithTokens("john", 1);
        when(userRegistry.getAll()).thenReturn(List.of(user1, user2));

        Response response = userResource.getAllApiTokens("john", 0, 0, null, null);

        assertThat(response.getStatus(), is(200));
        List<Map<String, Object>> tokens = readList(response);
        assertThat(field(tokens, "user"), is(List.of("john")));
        assertThat(field(tokens, "name"), is(List.of("token-0")));
    }

    @Test
    public void testGetAllApiTokensOrderBy() throws IOException {
        ManagedUser user = createManagedUserWithTokens("admin", 3);
        when(userRegistry.getAll()).thenReturn(List.of(user));

        assertThat(field(readList(userResource.getAllApiTokens(null, 0, 0, "name", "asc")), "name"),
                is(List.of("token-0", "token-1", "token-2")));
        assertThat(field(readList(userResource.getAllApiTokens(null, 0, 0, "name", "desc")), "name"),
                is(List.of("token-2", "token-1", "token-0")));
    }

    // --- GET /auth/users/{userId}/apitokens ---

    @Test
    public void testGetUserApiTokensReturnsTokensForUser() {
        ManagedUser user = createManagedUserWithTokens("admin", 2);
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.getUserApiTokens("admin");

        assertThat(response.getStatus(), is(200));
    }

    @Test
    public void testGetUserApiTokensReturns404WhenUserNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.getUserApiTokens("unknown");

        assertThat(response.getStatus(), is(404));
    }

    @Test
    public void testGetUserApiTokensReturns400WhenNotManagedUser() {
        User mockUser = when(org.mockito.Mockito.mock(User.class).getName()).thenReturn("external").getMock();
        when(userRegistry.get("external")).thenReturn(mockUser);

        Response response = userResource.getUserApiTokens("external");

        assertThat(response.getStatus(), is(400));
    }

    // --- DELETE /auth/users/{userId}/apitokens/{tokenName} ---

    @Test
    public void testRevokeUserApiTokenSuccess() {
        ManagedUser user = createManagedUserWithTokens("admin", 2);
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.revokeUserApiToken("admin", "token-0");

        assertThat(response.getStatus(), is(200));
        verify(userRegistry).removeUserApiToken(eq(user), argThat(token -> "token-0".equals(token.getName())));
    }

    @Test
    public void testRevokeUserApiTokenReturns404WhenUserNotFound() {
        when(userRegistry.get("unknown")).thenReturn(null);

        Response response = userResource.revokeUserApiToken("unknown", "token-0");

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).removeUserApiToken(any(), any());
    }

    @Test
    public void testRevokeUserApiTokenReturns404WhenTokenNotFound() {
        ManagedUser user = createManagedUserWithTokens("admin", 1);
        when(userRegistry.get("admin")).thenReturn(user);

        Response response = userResource.revokeUserApiToken("admin", "nonexistent");

        assertThat(response.getStatus(), is(404));
        verify(userRegistry, never()).removeUserApiToken(any(), any());
    }

    // --- last administrator ---

    @Test
    public void testLastAdministratorCannotBeDemotedOrDeleted() {
        ManagedUser admin = createManagedUser("john", Set.of("administrator"));
        ManagedUser user = createManagedUser("jane", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(admin);
        when(userRegistry.getAll()).thenReturn(List.of(admin, user));

        assertThat(userResource.updateUserRoles("john", Set.of("user")).getStatus(), is(409));
        assertThat(userResource.updateUserRoles("john", Set.of()).getStatus(), is(400));
        assertThat(userResource.deleteUser("john", securityContext).getStatus(), is(409));

        assertThat(admin.getRoles(), is(Set.of("administrator")));
        verify(userRegistry, never()).update(any());
        verify(userRegistry, never()).remove(any());
    }

    @Test
    public void testAdministratorCanBeDemotedWhenAnotherOneIsLeft() {
        ManagedUser john = createManagedUser("john", Set.of("administrator"));
        ManagedUser jane = createManagedUser("jane", Set.of("administrator"));
        when(userRegistry.get("john")).thenReturn(john);
        when(userRegistry.getAll()).thenReturn(List.of(john, jane));

        assertThat(userResource.updateUserRoles("john", Set.of("user")).getStatus(), is(200));
        assertThat(john.getRoles(), is(Set.of("user")));
    }

    @Test
    public void testMissingBodyIsRefused() {
        assertThat(userResource.createUser(null).getStatus(), is(400));
        assertThat(userResource.updateUserRoles("john", null).getStatus(), is(400));
        assertThat(userResource.changeUserPassword("john", null).getStatus(), is(400));
    }

    @Test
    public void testNullRoleIsRefused() {
        Set<String> roles = new Gson().fromJson("[null]", new TypeToken<Set<String>>() {
        }.getType());

        assertThat(userResource.updateUserRoles("john", roles).getStatus(), is(400));
    }

    // --- Helper methods ---

    private ManagedUser createManagedUser(String name, Set<String> roles) {
        ManagedUser user = new ManagedUser(name, "salt", "hash");
        user.setRoles(roles);
        return user;
    }

    private ManagedUser createManagedUserWithSessions(String name, int sessionCount) {
        ManagedUser user = createManagedUser(name, Set.of("administrator"));
        List<UserSession> sessions = new ArrayList<>();
        for (int i = 0; i < sessionCount; i++) {
            UserSession session = new UserSession("sess" + i + "-uuid-" + i, "refresh" + i, "client" + i,
                    "http://localhost:8080", "admin");
            // distinct refresh times, so the order doesn't depend on how fast the test runs
            session.setLastRefreshTime(new Date(1_700_000_000_000L + i * 60_000L));
            sessions.add(session);
        }
        user.setSessions(sessions);
        return user;
    }

    private static List<Map<String, Object>> readList(Response response) throws IOException {
        try (InputStream entity = (InputStream) response.getEntity()) {
            return Objects.requireNonNull(new Gson().fromJson(new String(entity.readAllBytes(), StandardCharsets.UTF_8),
                    new TypeToken<List<Map<String, Object>>>() {
                    }.getType()));
        }
    }

    private static List<String> field(List<Map<String, Object>> records, String name) {
        return records.stream().map(record -> String.valueOf(record.get(name))).toList();
    }

    private ManagedUser createManagedUserWithTokens(String name, int tokenCount) {
        ManagedUser user = createManagedUser(name, Set.of("administrator"));
        List<UserApiToken> tokens = new ArrayList<>();
        for (int i = 0; i < tokenCount; i++) {
            tokens.add(new UserApiToken("token-" + i, "hashed-token-" + i, "admin"));
        }
        user.setApiTokens(tokens);
        return user;
    }

    @Test
    public void testUpdateUserRolesRefusesAnEmptyList() {
        ManagedUser admin = createManagedUser("admin", Set.of("administrator"));
        ManagedUser user = createManagedUser("john", Set.of("user"));
        when(userRegistry.get("john")).thenReturn(user);
        when(userRegistry.getAll()).thenReturn(List.of(admin, user));

        assertThat(userResource.updateUserRoles("john", Set.of()).getStatus(), is(400));
        assertThat(user.getRoles(), is(Set.of("user")));
        verify(userRegistry, never()).update(any());
    }

    @ParameterizedTest
    @ValueSource(strings = { " ", "   ", "\t" })
    public void createUserRefusesBlankNames(String name) {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = name;
        dto.password = "password";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }

    @Test
    public void testListingsRefuseANegativePage() {
        when(userRegistry.getAll()).thenReturn(List.of(createManagedUserWithSessions("admin", 1)));

        assertThat(userResource.getAllSessions(null, -1, 10, null, null).getStatus(), is(400));
        assertThat(userResource.getAllApiTokens(null, -1, 10, null, null).getStatus(), is(400));
    }

    @Test
    public void testListingsFilterByPartOfTheNameIgnoringCase() throws IOException {
        ManagedUser admin = createManagedUserWithSessions("admin", 1);
        admin.setApiTokens(createManagedUserWithTokens("admin", 1).getApiTokens());
        ManagedUser john = createManagedUserWithSessions("john", 1);
        john.setApiTokens(createManagedUserWithTokens("john", 1).getApiTokens());
        when(userRegistry.getAll()).thenReturn(List.of(admin, john));

        assertThat(field(readList(userResource.getAllSessions("JO", 0, 0, null, null)), "user"), is(List.of("john")));
        assertThat(field(readList(userResource.getAllApiTokens("oh", 0, 0, null, null)), "user"), is(List.of("john")));
        assertThat(readList(userResource.getAllSessions("x", 0, 0, null, null)).size(), is(0));
    }

    @ParameterizedTest
    @ValueSource(strings = { "a/b", "a\\b", "50%", "..", "sessions", "apitokens" })
    public void createUserRefusesNamesThatCannotBeUsedInThePath(String name) {
        CreateUserDTO dto = new CreateUserDTO();
        dto.name = name;
        dto.password = "password";
        dto.roles = List.of("user");

        Response response = userResource.createUser(dto);

        assertThat(response.getStatus(), is(400));
        verify(userRegistry, never()).register(any(), any(), any());
    }
}
