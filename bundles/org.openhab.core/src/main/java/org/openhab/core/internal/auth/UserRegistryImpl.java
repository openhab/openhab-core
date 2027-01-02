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
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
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
import org.openhab.core.auth.PendingToken;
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
 * @author Dan Cunningham - Change each user's record under a lock of that user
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
    // Every change to a user's record, and removing the user, holds the lock of that user name. The names come from
    // existing users and from administrators removing users, so this stays small.
    private final Map<String, Object> userLocks = new ConcurrentHashMap<>();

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
                    synchronized (lockFor(user.getName())) {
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
        String passwordSalt = generateSalt(KEY_LENGTH / 8).get();
        String passwordHash = hash(password, passwordSalt, PASSWORD_ITERATIONS).get();
        ManagedUser user = new ManagedUser(username, passwordSalt, passwordHash);
        user.setRoles(new HashSet<>(roles));
        // The managed provider checks for an existing record and writes the new one in two steps. Holding the user's
        // lock makes them one, so of two registrations of the same name only one is stored and the other is refused.
        synchronized (lockFor(username)) {
            super.add(user);
        }
        return user;
    }

    @Override
    public @Nullable User remove(String username) {
        synchronized (lockFor(username)) {
            return super.remove(username);
        }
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

    Optional<String> hash(String password, String salt, int iterations) {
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

        String passwordSalt = generateSalt(KEY_LENGTH / 8).get();
        String passwordHash = hash(newPassword, passwordSalt, PASSWORD_ITERATIONS).get();
        if (!changeUser(user, current -> {
            if (!(current instanceof ManagedUser managedUser)) {
                return false;
            }
            setPassword(managedUser, passwordSalt, passwordHash);
            return true;
        })) {
            throw new IllegalArgumentException("User not found: " + user.getName());
        }
    }

    @Override
    public void changePassword(User user, String currentPassword, String newPassword) throws AuthenticationException {
        String checkedSalt;
        String checkedHash;
        synchronized (lockFor(user.getName())) {
            if (!(get(user.getName()) instanceof ManagedUser managedUser)) {
                throw new AuthenticationException("User not found: " + user.getName());
            }
            checkedSalt = managedUser.getPasswordSalt();
            checkedHash = managedUser.getPasswordHash();
        }
        if (!hash(currentPassword, checkedSalt, PASSWORD_ITERATIONS).get().equals(checkedHash)) {
            throw new AuthenticationException("Wrong password for user " + user.getName());
        }

        String passwordSalt = generateSalt(KEY_LENGTH / 8).get();
        String passwordHash = hash(newPassword, passwordSalt, PASSWORD_ITERATIONS).get();
        // Hashing takes a while, and the checked password only allows this change if it is still the stored one.
        if (!changeUser(user, current -> {
            if (!(current instanceof ManagedUser managedUser) || !checkedHash.equals(managedUser.getPasswordHash())) {
                return false;
            }
            setPassword(managedUser, passwordSalt, passwordHash);
            return true;
        })) {
            throw new AuthenticationException(
                    "The password of user " + user.getName() + " was changed, or the user removed, in the meantime");
        }
    }

    // A password change is how an account is taken back, so what was obtained with the old password ends too.
    private static void setPassword(ManagedUser user, String passwordSalt, String passwordHash) {
        user.setPasswordSalt(passwordSalt);
        user.setPasswordHash(passwordHash);
        user.getSessions().clear();
        user.setPendingToken(null);
    }

    @Override
    public boolean setPendingToken(User user, PendingToken pendingToken, @Nullable String checkedPasswordHash) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        return changeUser(user, current -> {
            if (!Objects.equals(passwordHash(current), checkedPasswordHash)) {
                return false;
            }
            current.setPendingToken(pendingToken);
            return true;
        });
    }

    @Override
    public boolean exchangePendingToken(User user, String authorizationCode, UserSession session) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        Instant now = Instant.now();
        return changeUser(user, current -> {
            PendingToken pendingToken = current.getPendingToken();
            if (pendingToken == null || !pendingToken.getAuthorizationCode().equals(authorizationCode)
                    || pendingToken.isExpired(now)) {
                return false;
            }
            current.setPendingToken(null);
            pruneSessions(current.getSessions(), now, MAX_SESSIONS - 1);
            current.getSessions().add(session);
            return true;
        });
    }

    @Override
    public void addUserSession(User user, UserSession session) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        if (!changeUser(user, current -> {
            pruneSessions(current.getSessions(), Instant.now(), MAX_SESSIONS - 1);
            current.getSessions().add(session);
            return true;
        })) {
            throw new IllegalArgumentException("User not found: " + user.getName());
        }
    }

    @Override
    public boolean refreshUserSession(User user, UserSession session) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        Instant now = Instant.now();
        return changeUser(user, current -> {
            Optional<UserSession> currentSession = current.getSessions().stream().filter(s -> isSameSession(s, session))
                    .findAny();
            if (currentSession.isEmpty() || currentSession.get().isExpired(now)) {
                return false;
            }
            currentSession.get().setLastRefreshTime(Date.from(now));
            return true;
        });
    }

    @Override
    public void removeUserSession(User user, UserSession session) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        changeUser(user, current -> current.getSessions().removeIf(s -> isSameSession(s, session)));
    }

    @Override
    public void clearSessions(User user) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        changeUser(user, current -> {
            current.getSessions().clear();
            current.setPendingToken(null);
            return true;
        });
    }

    @Override
    public String addUserApiToken(User user, String name, String scope) {
        String token = addApiToken(user, name, scope, current -> true);
        if (token == null) {
            throw new IllegalArgumentException("User not found: " + user.getName());
        }
        return token;
    }

    @Override
    public String addUserApiToken(User user, String name, String scope, @Nullable String checkedPasswordHash)
            throws AuthenticationException {
        String token = addApiToken(user, name, scope,
                current -> Objects.equals(passwordHash(current), checkedPasswordHash));
        if (token == null) {
            throw new AuthenticationException(
                    "The password of user " + user.getName() + " was changed, or the user removed, in the meantime");
        }
        return token;
    }

    /**
     * Adds an API token, if the user still exists and the current record is allowed to get it.
     *
     * @return the new API token, or null if it was not added
     */
    private @Nullable String addApiToken(User user, String name, String scope, Predicate<AuthenticatedUser> allowed) {
        if (!(user instanceof AuthenticatedUser)) {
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

        return changeUser(user, current -> {
            if (!allowed.test(current)) {
                return false;
            }
            if (current.getApiTokens().size() >= MAX_API_TOKENS) {
                throw new IllegalArgumentException(
                        "Too many API tokens, at most " + MAX_API_TOKENS + " per user, remove unused ones first");
            }
            current.getApiTokens().add(userApiToken);
            return true;
        }) ? token : null;
    }

    private static @Nullable String passwordHash(AuthenticatedUser user) {
        return user instanceof ManagedUser managedUser ? managedUser.getPasswordHash() : null;
    }

    @Override
    public void removeUserApiToken(User user, UserApiToken userApiToken) {
        if (!(user instanceof AuthenticatedUser)) {
            throw new IllegalArgumentException("User authentication is not managed by openHAB: " + user.getName());
        }

        changeUser(user, current -> current.getApiTokens()
                .removeIf(apiToken -> Objects.equals(apiToken.getName(), userApiToken.getName())));
    }

    // The given session can be a copy of the stored one, so it is compared by its ID.
    private static boolean isSameSession(UserSession session, UserSession other) {
        return Objects.equals(session.getSessionId(), other.getSessionId());
    }

    /**
     * Updates the record of a user, if the given element is the registry's current record of that user. An older copy,
     * for example one read before the user was removed, or removed and added again, is not stored.
     */
    @Override
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    public @Nullable User update(User element) {
        synchronized (lockFor(element.getName())) {
            if (get(element.getName()) != element) {
                logger.debug("Not updating user {}, as the given record is no longer the current one",
                        element.getName());
                return null;
            }
            return store(element);
        }
    }

    /**
     * Changes the record of a user and stores it, holding that user's lock. The change is made to the registry's
     * current record of the user, not to the given object, which can be an older copy. Before the change, its session
     * and API token lists are replaced by copy-on-write copies, so a thread that reads them without the lock gets
     * either an old list, which no longer changes, or a copy-on-write list, which it can go through while it changes.
     *
     * @param change changes the record and returns true, or returns false to leave it as it is
     * @return true if the user exists and the change was made and stored
     */
    private boolean changeUser(User user, Predicate<AuthenticatedUser> change) {
        synchronized (lockFor(user.getName())) {
            if (!(get(user.getName()) instanceof AuthenticatedUser current)) {
                return false;
            }
            if (current instanceof ManagedUser managedUser) {
                managedUser.setSessions(new CopyOnWriteArrayList<>(managedUser.getSessions()));
                managedUser.setApiTokens(new CopyOnWriteArrayList<>(managedUser.getApiTokens()));
            }
            if (!change.test(current)) {
                return false;
            }
            store(current);
            return true;
        }
    }

    private @Nullable User store(User element) {
        Provider<User> provider = getProvider(element.getName());
        // If the provider of this element is a ManagedProvider,
        // invoke the update method of that provider instead of the default one
        // This allows for registering additional ManagedProviders, e.g., for providing LDAP users
        if (provider instanceof ManagedProvider<User, ?> managedProvider) {
            return managedProvider.update(element);
        }
        return super.update(element);
    }

    private Object lockFor(String username) {
        return Objects.requireNonNull(userLocks.computeIfAbsent(username, name -> new Object()));
    }

    @Override
    public boolean supports(Class<? extends Credentials> type) {
        return (UsernamePasswordCredentials.class.isAssignableFrom(type));
    }
}
