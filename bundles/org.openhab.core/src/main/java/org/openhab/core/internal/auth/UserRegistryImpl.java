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
package org.openhab.core.internal.auth;

import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.AuthenticatedUser;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Credentials;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserApiToken;
import org.openhab.core.auth.UserApiTokenCredentials;
import org.openhab.core.auth.UserProvider;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UserSession;
import org.openhab.core.auth.UsernamePasswordCredentials;
import org.openhab.core.common.registry.AbstractRegistry;
import org.openhab.core.common.registry.ManagedProvider;
import org.openhab.core.common.registry.Provider;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The implementation of a {@link UserRegistry} for {@link ManagedUser} entities.
 *
 * @author Yannick Schaus - initial contribution
 * @author Dan Cunningham - Limit sessions and API tokens, expire idle sessions, remember that accounts have existed
 */
@NonNullByDefault
@Component(service = UserRegistry.class, immediate = true)
public class UserRegistryImpl extends AbstractRegistry<User, String, UserProvider> implements UserRegistry {

    private final Logger logger = LoggerFactory.getLogger(UserRegistryImpl.class);

    private static final int PASSWORD_ITERATIONS = 65536;
    private static final int APITOKEN_ITERATIONS = 1024;
    private static final String APITOKEN_PREFIX = "oh";
    private static final int KEY_LENGTH = 512;
    private static final String ALGORITHM = "PBKDF2WithHmacSHA512";
    private static final SecureRandom RAND = new SecureRandom();

    // The whole user store is written on every change, so what a user can add to their own record is limited.
    static final int MAX_SESSIONS = 100;
    static final int MAX_API_TOKENS = 250;
    static final int MAX_API_TOKEN_NAME_LENGTH = 256;
    static final int MAX_API_TOKEN_SCOPE_LENGTH = 256;

    // The marker is stored apart from the users, so an emptied user store is not mistaken for a new installation.
    static final String STATE_STORAGE_NAME = "users_state";
    static final String ACCOUNT_CREATED_KEY = "accountCreated";

    private static final Comparator<UserSession> LEAST_RECENTLY_REFRESHED = Comparator
            .comparing(UserSession::getLastUsedTime);

    private final @Nullable Storage<String> stateStorage;
    private final Object userRecordLock = new Object();

    @Activate
    public UserRegistryImpl(BundleContext context, Map<String, Object> properties,
            @Reference StorageService storageService) {
        super(UserProvider.class);
        stateStorage = openStateStorage(storageService);
        super.activate(context);
    }

    /**
     * Opens the storage holding the marker. If it cannot be opened, the registry still starts, so sign-ins and the
     * console keep working, and sign-up of a first administrator stays closed.
     */
    private @Nullable Storage<String> openStateStorage(StorageService storageService) {
        try {
            return storageService.getStorage(STATE_STORAGE_NAME, UserRegistryImpl.class.getClassLoader());
        } catch (RuntimeException e) {
            logger.error(
                    "Cannot open the storage '{}' ({}.json in the jsondb folder), so creating a first administrator on the login page stays disabled: {}",
                    STATE_STORAGE_NAME, STATE_STORAGE_NAME, e.getMessage());
            return null;
        }
    }

    @Override
    @Deactivate
    protected void deactivate() {
        super.deactivate();
    }

    // This reference is mandatory so the registry is only available once the stored users are loaded, otherwise the
    // login page would see no users and offer to create a new administrator.
    @Reference
    protected void setManagedProvider(ManagedUserProvider managedProvider) {
        super.setManagedProvider(managedProvider);
        super.addProvider(managedProvider);
        if (!getAll().isEmpty()) {
            markAccountCreated();
        } else if (isAccountCreatedMarked()) {
            logger.warn(
                    "No user accounts exist, and the login page no longer offers to create one because accounts existed before. Add an administrator on the console with 'openhab:users add <name> <password> administrator'.");
        }
        cleanUpStoredUsers();
    }

    protected void unsetManagedProvider(ManagedUserProvider managedProvider) {
        super.unsetManagedProvider(managedProvider);
        super.removeProvider(managedProvider);
    }

    @Override
    public void added(Provider<User> provider, User element) {
        super.added(provider, element);
        markAccountCreated();
    }

    @Override
    public boolean isFirstUserSignupAllowed() {
        Storage<String> storage = stateStorage;
        return storage != null && !storage.containsKey(ACCOUNT_CREATED_KEY) && getAll().isEmpty();
    }

    private void markAccountCreated() {
        Storage<String> storage = stateStorage;
        if (storage != null && !storage.containsKey(ACCOUNT_CREATED_KEY)) {
            storage.put(ACCOUNT_CREATED_KEY, Instant.now().toString());
        }
    }

    private boolean isAccountCreatedMarked() {
        Storage<String> storage = stateStorage;
        return storage != null && storage.containsKey(ACCOUNT_CREATED_KEY);
    }

    /**
     * Removes expired and oversized sessions, trims every user to {@link #MAX_SESSIONS} and removes oversized API
     * tokens, as earlier versions checked, limited and expired none of them. Other API tokens are kept even above
     * {@link #MAX_API_TOKENS}, because removing one would break whatever uses it.
     */
    private void cleanUpStoredUsers() {
        Instant now = Instant.now();
        for (User user : getAll()) {
            if (user instanceof AuthenticatedUser authenticatedUser) {
                // A broken stored user must not stop the registry from starting, since every sign-in needs it.
                try {
                    synchronized (userRecordLock) {
                        List<UserSession> sessions = authenticatedUser.getSessions();
                        List<UserApiToken> apiTokens = authenticatedUser.getApiTokens();
                        int sessionsBefore = sessions.size();
                        int apiTokensBefore = apiTokens.size();
                        sessions.removeIf(UserRegistryImpl::isOversized);
                        pruneSessions(sessions, now, MAX_SESSIONS);
                        apiTokens.removeIf(UserRegistryImpl::isOversized);
                        int removedSessions = sessionsBefore - sessions.size();
                        int removedApiTokens = apiTokensBefore - apiTokens.size();
                        if (removedSessions > 0) {
                            logger.info("Removed {} expired, oversized or excess sessions of user {}", removedSessions,
                                    user.getName());
                        }
                        if (removedApiTokens > 0) {
                            logger.warn("Removed {} API tokens of user {} whose name or scope was too long",
                                    removedApiTokens, user.getName());
                        }
                        if (removedSessions > 0 || removedApiTokens > 0) {
                            update(user);
                        }
                    }
                } catch (RuntimeException e) {
                    logger.warn("Could not clean up the stored sessions and API tokens of user {}: {}", user.getName(),
                            e.getMessage());
                }
            }
        }
    }

    private static boolean isOversized(UserSession session) {
        return length(session.getScope()) > UserSession.MAX_SCOPE_LENGTH
                || length(session.getClientId()) > UserSession.MAX_REDIRECT_URI_LENGTH
                || length(session.getRedirectUri()) > UserSession.MAX_REDIRECT_URI_LENGTH;
    }

    private static boolean isOversized(UserApiToken apiToken) {
        return length(apiToken.getName()) > MAX_API_TOKEN_NAME_LENGTH
                || length(apiToken.getScope()) > MAX_API_TOKEN_SCOPE_LENGTH;
    }

    // A session or API token loaded from a hand-edited user store can lack any of its values.
    private static int length(@Nullable String value) {
        return value == null ? 0 : value.length();
    }

    /**
     * Removes expired sessions, then the least recently refreshed ones until at most {@code limit} sessions are left.
     */
    private static void pruneSessions(List<UserSession> sessions, Instant now, int limit) {
        sessions.removeIf(session -> session.isExpired(now));
        int excess = sessions.size() - limit;
        if (excess > 0) {
            Set<UserSession> oldest = sessions.stream().sorted(LEAST_RECENTLY_REFRESHED).limit(excess)
                    .collect(Collectors.toSet());
            sessions.removeIf(oldest::contains);
        }
    }

    @Override
    public User register(String username, String password, Set<String> roles) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }
        String passwordSalt = generateSalt(KEY_LENGTH / 8).get();
        String passwordHash = hash(password, passwordSalt, PASSWORD_ITERATIONS).get();
        ManagedUser user = new ManagedUser(username, passwordSalt, passwordHash);
        user.setRoles(new HashSet<>(roles));
        super.add(user);
        return user;
    }

    private Optional<String> generateSalt(final int length) {
        if (length < 1) {
            logger.error("error in generateSalt: length must be > 0");
            return Optional.empty();
        }

        byte[] salt = new byte[length];
        RAND.nextBytes(salt);

        return Optional.of(Base64.getEncoder().encodeToString(salt));
    }

    private Optional<String> hash(String password, String salt, int iterations) {
        char[] chars = password.toCharArray();
        byte[] bytes = salt.getBytes();

        PBEKeySpec spec = new PBEKeySpec(chars, bytes, iterations, KEY_LENGTH);

        Arrays.fill(chars, Character.MIN_VALUE);

        try {
            SecretKeyFactory fac = SecretKeyFactory.getInstance(ALGORITHM);
            byte[] securePassword = fac.generateSecret(spec).getEncoded();
            return Optional.of(Base64.getEncoder().encodeToString(securePassword));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            logger.error("Exception encountered while hashing", e);
            return Optional.empty();
        } finally {
            spec.clearPassword();
        }
    }

    @Override
    public Authentication authenticate(Credentials credentials) throws AuthenticationException {
        if (credentials instanceof UsernamePasswordCredentials usernamePasswordCreds) {
            User user = get(usernamePasswordCreds.getUsername());
            if (user == null) {
                throw new AuthenticationException("User not found: " + usernamePasswordCreds.getUsername());
            }

            ManagedUser managedUser = (ManagedUser) user;
            String hashedPassword = hash(usernamePasswordCreds.getPassword(), managedUser.getPasswordSalt(),
                    PASSWORD_ITERATIONS).get();
            if (!hashedPassword.equals(managedUser.getPasswordHash())) {
                throw new AuthenticationException("Wrong password for user " + usernamePasswordCreds.getUsername());
            }

            return new Authentication(managedUser.getName(), managedUser.getRoles().stream().toArray(String[]::new));
        } else if (credentials instanceof UserApiTokenCredentials apiTokenCreds) {
            String[] apiTokenParts = apiTokenCreds.getApiToken().split("\\.");
            if (apiTokenParts.length != 3 || !APITOKEN_PREFIX.equals(apiTokenParts[0])) {
                throw new AuthenticationException("Invalid API token format");
            }
            for (User user : getAll()) {
                if (user instanceof AuthenticatedUser authenticatedUser) {
                    for (UserApiToken userApiToken : authenticatedUser.getApiTokens()) {
                        // only check if the name in the token matches
                        if (!userApiToken.getName().equals(apiTokenParts[1])) {
                            continue;
                        }
                        String[] existingTokenHashAndSalt = userApiToken.getApiToken().split(":");
                        String incomingTokenHash = hash(apiTokenCreds.getApiToken(), existingTokenHashAndSalt[1],
                                APITOKEN_ITERATIONS).get();

                        if (incomingTokenHash.equals(existingTokenHashAndSalt[0])) {
                            return new Authentication(authenticatedUser.getName(),
                                    authenticatedUser.getRoles().toArray(String[]::new), userApiToken.getScope());
                        }
                    }
                }
            }

            throw new AuthenticationException("Unknown API token");
        }

        throw new IllegalArgumentException("Invalid credential type");
    }

    @Override
    public void changePassword(User user, String newPassword) {
        if (!(user instanceof ManagedUser)) {
            throw new IllegalArgumentException("User is not managed: " + user.getName());
        }

        if (newPassword == null || newPassword.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }

        ManagedUser managedUser = (ManagedUser) user;
        String passwordSalt = generateSalt(KEY_LENGTH / 8).get();
        String passwordHash = hash(newPassword, passwordSalt, PASSWORD_ITERATIONS).get();
        managedUser.setPasswordSalt(passwordSalt);
        managedUser.setPasswordHash(passwordHash);
        update(user);
    }

    @Override
    public void addUserSession(User user, UserSession session) {
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        synchronized (userRecordLock) {
            pruneSessions(authenticatedUser.getSessions(), Instant.now(), MAX_SESSIONS - 1);
            authenticatedUser.getSessions().add(session);
            update(user);
        }
    }

    @Override
    public void removeUserSession(User user, UserSession session) {
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        synchronized (userRecordLock) {
            authenticatedUser.getSessions().remove(session);
            update(user);
        }
    }

    @Override
    public void clearSessions(User user) {
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        synchronized (userRecordLock) {
            authenticatedUser.getSessions().clear();
            update(user);
        }
    }

    @Override
    public String addUserApiToken(User user, String name, String scope) {
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }
        if (name.length() > MAX_API_TOKEN_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "API token name too long, at most " + MAX_API_TOKEN_NAME_LENGTH + " characters are allowed");
        }
        if (scope.length() > MAX_API_TOKEN_SCOPE_LENGTH) {
            throw new IllegalArgumentException(
                    "API token scope too long, at most " + MAX_API_TOKEN_SCOPE_LENGTH + " characters are allowed");
        }
        if (!name.matches("[a-zA-Z0-9]*")) {
            throw new IllegalArgumentException("API token name format invalid, alphanumeric characters only");
        }

        String tokenSalt = generateSalt(KEY_LENGTH / 8).get();
        byte[] rnd = new byte[64];
        RAND.nextBytes(rnd);
        String token = APITOKEN_PREFIX + "." + name + "."
                + Base64.getEncoder().encodeToString(rnd).replaceAll("(\\+|/|=)", "");
        String tokenHash = hash(token, tokenSalt, APITOKEN_ITERATIONS).get();

        UserApiToken userApiToken = new UserApiToken(name, tokenHash + ":" + tokenSalt, scope);

        synchronized (userRecordLock) {
            if (authenticatedUser.getApiTokens().size() >= MAX_API_TOKENS) {
                throw new IllegalArgumentException(
                        "Too many API tokens, at most " + MAX_API_TOKENS + " per user, remove unused ones first");
            }
            authenticatedUser.getApiTokens().add(userApiToken);
            update(user);
        }

        return token;
    }

    @Override
    public void removeUserApiToken(User user, UserApiToken userApiToken) {
        if (!(user instanceof AuthenticatedUser authenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        synchronized (userRecordLock) {
            authenticatedUser.getApiTokens().remove(userApiToken);
            update(user);
        }
    }

    @Override
    public @Nullable User update(User element) {
        synchronized (userRecordLock) {
            String key = element.getName();
            Provider<User> provider = getProvider(key);
            // If the provider of this element is a ManagedProvider,
            // invoke the update method of that provider instead of the default one
            // This allows for registering additional ManagedProviders, e.g., for providing LDAP users
            if (provider instanceof ManagedProvider<User, ?> managedProvider) {
                return managedProvider.update(element);
            }
            return super.update(element);
        }
    }

    @Override
    public boolean supports(Class<? extends Credentials> type) {
        return (UsernamePasswordCredentials.class.isAssignableFrom(type));
    }
}
