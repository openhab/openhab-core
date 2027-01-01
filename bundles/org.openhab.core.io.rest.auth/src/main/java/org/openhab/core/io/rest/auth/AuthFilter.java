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
package org.openhab.core.io.rest.auth;

import java.io.IOException;
import java.net.IDN;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserApiTokenCredentials;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UsernamePasswordCredentials;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.auth.internal.CorsConfiguration;
import org.openhab.core.io.rest.auth.internal.ExpiringUserSecurityContextCache;
import org.openhab.core.io.rest.auth.internal.JwtHelper;
import org.openhab.core.io.rest.auth.internal.JwtSecurityContext;
import org.openhab.core.io.rest.auth.internal.LearnedHostNameDTO;
import org.openhab.core.io.rest.auth.internal.UserSecurityContext;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.annotation.Priority;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.ext.Provider;

/**
 * This filter is responsible for parsing credentials provided with a request, and hydrating a {@link SecurityContext}
 * from these credentials if they are valid.
 *
 * @author Yannick Schaus - initial contribution
 * @author Yannick Schaus - Allow basic authentication
 * @author Yannick Schaus - Add support for API tokens
 * @author Sebastian Gerber - Add basic auth caching
 * @author Kai Kreuzer - Add null annotations, constructor initialization
 * @author Miguel Álvarez - Add trusted networks for implicit user role
 * @author Dan Cunningham - Check access tokens against the current user
 * @author Dan Cunningham - Keep the implicit user role from pages of other sites
 */
@PreMatching
@Component(configurationPid = "org.openhab.restauth", property = Constants.SERVICE_PID
        + "=org.openhab.restauth", service = { ContainerRequestFilter.class, AuthFilter.class })
@ConfigurableService(category = "system", label = "API Security", description_uri = AuthFilter.CONFIG_URI)
@JakartarsExtension
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@Priority(Priorities.AUTHENTICATION)
@Provider
@NonNullByDefault
public class AuthFilter implements ContainerRequestFilter {
    private final Logger logger = LoggerFactory.getLogger(AuthFilter.class);

    static final String ALT_AUTH_HEADER = "X-OPENHAB-TOKEN";
    static final String API_TOKEN_PREFIX = "oh.";
    protected static final String CONFIG_URI = "system:restauth";
    static final String CONFIG_ALLOW_BASIC_AUTH = "allowBasicAuth";
    static final String CONFIG_IMPLICIT_USER_ROLE = "implicitUserRole";
    static final String CONFIG_TRUSTED_NETWORKS = "trustedNetworks";
    static final String CONFIG_TRUSTED_HOSTS = "trustedHosts";
    static final String CONFIG_CACHE_EXPIRATION = "cacheExpiration";

    private static final String ORIGIN_HEADER = "Origin";
    private static final String SEC_FETCH_SITE_HEADER = "Sec-Fetch-Site";
    private static final String SEC_WEBSOCKET_VERSION_HEADER = "Sec-WebSocket-Version";
    private static final String UPGRADE_HEADER = "Upgrade";
    private static final String X_FORWARDED_HOST_HEADER = "X-Forwarded-Host";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    // A serialized origin: scheme, host and optional port. java.net.URI refuses host names with an underscore, which
    // browsers accept.
    private static final Pattern ORIGIN_PATTERN = Pattern
            .compile("[a-z][a-z0-9+.-]*://(\\[[0-9a-f:.]+]|[^:/\\[\\]@\\s]+)(:\\d{1,5})?");

    // IP addresses and names without a dot. A web site cannot serve its pages under such a name and then point it at
    // this server.
    private static final Pattern LOCAL_HOST_NAME_PATTERN = Pattern
            .compile("\\d{1,3}(\\.\\d{1,3}){3}|\\[[0-9a-f:.]+(%[\\w.~-]+)?]|[\\w-]+");
    // Domains that are reserved for local use or not delegated in public DNS, so names in them only resolve in the
    // local network, and myopenHAB, which forwards requests under its own names.
    private static final List<String> TRUSTED_DOMAINS = List.of("localhost", "local", "home.arpa", "internal",
            "localdomain", "lan", "home", "corp", "myopenhab.org");
    // Only valid host names are remembered from requests or accepted in the setting.
    private static final Pattern HOST_NAME_PATTERN = Pattern
            .compile("(?=.{1,253}$)[a-z0-9_-]{1,63}(\\.[a-z0-9_-]{1,63})*");
    private static final String LEARNED_HOSTS_STORAGE = "org.openhab.restauth.learnedHosts";
    private static final int MAX_LEARNED_HOSTS = 20;
    private static final int MAX_REPORTED_VALUES = 10;

    private boolean allowBasicAuth = false;
    private boolean implicitUserRole = true;
    private List<CIDR> trustedNetworks = List.of();
    private volatile List<String> trustedHosts = List.of();
    private volatile @Nullable Set<String> machineHostNames;
    private final Map<String, LocalDate> learnedHostNames = new ConcurrentHashMap<>();
    private volatile boolean learnedHostLimitReported;
    private final Set<String> reportedHostNames = ConcurrentHashMap.newKeySet();
    private final Set<String> reportedCorsOrigins = ConcurrentHashMap.newKeySet();
    private Long cacheExpiration = 6L;

    private ExpiringUserSecurityContextCache authCache = new ExpiringUserSecurityContextCache(
            Duration.ofHours(cacheExpiration).toMillis());

    private static final byte[] RANDOM_BYTES = new byte[32];

    private final JwtHelper jwtHelper;
    private final UserRegistry userRegistry;
    private final LoginLimiter loginLimiter;
    private final CorsConfiguration corsConfiguration;
    private final Storage<LearnedHostNameDTO> learnedHostStorage;

    @Context
    private @NonNullByDefault({}) HttpServletRequest servletRequest;

    private RegistryChangeListener<User> userRegistryListener = new RegistryChangeListener<>() {

        @Override
        public void added(User element) {
        }

        @Override
        public void removed(User element) {
            authCache.clear();
        }

        @Override
        public void updated(User oldElement, User element) {
            authCache.clear();
        }
    };

    @Activate
    public AuthFilter(@Reference JwtHelper jwtHelper, @Reference UserRegistry userRegistry,
            @Reference LoginLimiter loginLimiter, @Reference CorsConfiguration corsConfiguration,
            @Reference StorageService storageService) {
        this.jwtHelper = jwtHelper;
        this.userRegistry = userRegistry;
        this.loginLimiter = loginLimiter;
        this.corsConfiguration = corsConfiguration;
        this.learnedHostStorage = storageService.getStorage(LEARNED_HOSTS_STORAGE,
                LearnedHostNameDTO.class.getClassLoader());
        new Random().nextBytes(RANDOM_BYTES);
    }

    @Activate
    protected void activate(Map<String, Object> config) {
        loadLearnedHostNames();
        modified(config);
        userRegistry.addRegistryChangeListener(userRegistryListener);
    }

    @Modified
    protected void modified(@Nullable Map<String, Object> properties) {
        if (properties != null) {
            allowBasicAuth = ConfigParser.valueAsOrElse(properties.get(CONFIG_ALLOW_BASIC_AUTH), Boolean.class, false);
            implicitUserRole = ConfigParser.valueAsOrElse(properties.get(CONFIG_IMPLICIT_USER_ROLE), Boolean.class,
                    true);
            trustedNetworks = parseTrustedNetworks(
                    ConfigParser.valueAsOrElse(properties.get(CONFIG_TRUSTED_NETWORKS), String.class, ""));
            if (!implicitUserRole) {
                findLoopbackTrustedNetworks().forEach(network -> logger.warn(
                        "Trusted network '{}' contains a loopback address. If a reverse proxy is running on this host, every request it forwards is granted the implicit user role, including requests from remote clients.",
                        network));
            }
            trustedHosts = parseTrustedHosts(
                    ConfigParser.valueAsOrElse(properties.get(CONFIG_TRUSTED_HOSTS), String.class, ""));
            machineHostNames = null;
            learnedHostLimitReported = false;
            reportedHostNames.clear();
            reportedCorsOrigins.clear();
            try {
                cacheExpiration = ConfigParser.valueAsOrElse(properties.get(CONFIG_CACHE_EXPIRATION), Long.class, 6L);
            } catch (NumberFormatException e) {
                logger.warn("Ignoring invalid configuration value '{}' for cacheExpiration parameter.",
                        properties.get(CONFIG_CACHE_EXPIRATION));
            }
            authCache.clear();
        }
    }

    @Deactivate
    protected void deactivate() {
        userRegistry.removeRegistryChangeListener(userRegistryListener);
    }

    private @Nullable String getCacheKey(String credentials) {
        if (cacheExpiration == 0) {
            // caching is disabled
            return null;
        }
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(RANDOM_BYTES);
            return new String(md.digest(credentials.getBytes()));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is available for all java distributions so this code will actually never run
            // If it does we'll just flood the cache with random values
            logger.warn("SHA-256 is not available. Cache for basic auth disabled!");
            return null;
        }
    }

    private SecurityContext authenticateBearerToken(String token) throws AuthenticationException {
        if (token.startsWith(API_TOKEN_PREFIX)) {
            UserApiTokenCredentials credentials = new UserApiTokenCredentials(token);
            Authentication auth = userRegistry.authenticate(credentials);
            User user = userRegistry.get(auth.getUsername());
            if (user == null) {
                throw new AuthenticationException("User not found in registry");
            }
            return new UserSecurityContext(user, auth, "ApiToken");
        } else {
            Authentication auth = jwtHelper.verifyAndParseJwtAccessToken(token);
            User user = userRegistry.get(auth.getUsername());
            if (user == null) {
                throw new AuthenticationException("User not found in registry");
            }
            // A user read from a hand-edited users.json can lack its roles.
            Set<String> userRoles = Optional.ofNullable(user.getRoles())
                    .orElseThrow(() -> new AuthenticationException("User has no roles in registry"));
            // The token lists the roles the user had when it was issued, and some may have been taken away since.
            String[] roles = auth.getRoles().stream().filter(userRoles::contains).toArray(String[]::new);
            String scope = auth.getScope();
            return new JwtSecurityContext(scope != null ? new Authentication(auth.getUsername(), roles, scope)
                    : new Authentication(auth.getUsername(), roles));
        }
    }

    private SecurityContext authenticateBasicAuth(String credentialString, String clientAddress)
            throws AuthenticationException {
        final String cacheKey = getCacheKey(credentialString);
        if (cacheKey != null) {
            final UserSecurityContext cachedValue = authCache.get(cacheKey);
            if (cachedValue != null) {
                return cachedValue;
            }
        }

        String[] decodedCredentials = new String(Base64.getDecoder().decode(credentialString), StandardCharsets.UTF_8)
                .split(":");
        if (decodedCredentials.length != 2) {
            throw new AuthenticationException("Invalid Basic authentication credential format");
        }

        UsernamePasswordCredentials credentials = new UsernamePasswordCredentials(decodedCredentials[0],
                decodedCredentials[1]);
        // Checks with the same user name run one after another, so a request sent at the same time as an accepted one
        // finds it in the cache.
        Authentication auth = loginLimiter.check(clientAddress, credentials.getUsername(), credentials.getPassword(),
                () -> {
                    UserSecurityContext cachedValue = cacheKey != null ? authCache.get(cacheKey) : null;
                    return cachedValue != null ? cachedValue.getAuthentication()
                            : userRegistry.authenticate(credentials);
                });
        User user = userRegistry.get(auth.getUsername());
        if (user == null) {
            throw new AuthenticationException("User not found in registry");
        }

        UserSecurityContext context = new UserSecurityContext(user, auth, "Basic");

        if (cacheKey != null) {
            authCache.put(cacheKey, context);
        }

        return context;
    }

    @Override
    public void filter(@Nullable ContainerRequestContext requestContext) throws IOException {
        if (requestContext != null) {
            try {
                SecurityContext sc = getSecurityContext(servletRequest, false);
                if (sc != null) {
                    requestContext.setSecurityContext(sc);
                }
            } catch (AuthenticationException e) {
                logger.warn("Unauthorized API request from {}: {}", servletRequest.getRemoteAddr(), e.getMessage());
                requestContext.abortWith(JSONResponse.createErrorResponse(Status.UNAUTHORIZED, "Invalid credentials"));
            }
        }
    }

    public @Nullable SecurityContext getSecurityContext(@Nullable String bearerToken) throws AuthenticationException {
        if (bearerToken == null) {
            return null;
        }
        return authenticateBearerToken(bearerToken);
    }

    public @Nullable SecurityContext getSecurityContext(HttpServletRequest request, boolean allowQueryToken)
            throws AuthenticationException, IOException {
        String altTokenHeader = request.getHeader(ALT_AUTH_HEADER);
        if (altTokenHeader != null) {
            return refreshLearnedHostNames(request, authenticateBearerToken(altTokenHeader));
        }
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        String authType = null;
        String authValue = null;
        boolean authFromQuery = false;
        if (authHeader != null) {
            String[] authParts = authHeader.split(" ");
            if (authParts.length == 2) {
                authType = authParts[0];
                authValue = authParts[1];
            }
        } else if (allowQueryToken) {
            Map<String, String[]> parameterMap = request.getParameterMap();
            String[] accessToken = parameterMap.get("accessToken");
            if (accessToken != null && accessToken.length > 0) {
                authValue = accessToken[0];
                authFromQuery = true;
            }
        }
        if (authValue != null) {
            if (authFromQuery) {
                try {
                    return refreshLearnedHostNames(request, authenticateBearerToken(authValue));
                } catch (AuthenticationException e) {
                    if (allowBasicAuth) {
                        return refreshLearnedHostNames(request,
                                authenticateBasicAuth(authValue, request.getRemoteAddr()));
                    }
                }
            } else if ("Bearer".equalsIgnoreCase(authType)) {
                return refreshLearnedHostNames(request, authenticateBearerToken(authValue));
            } else if ("Basic".equalsIgnoreCase(authType)) {
                String[] decodedCredentials = new String(Base64.getDecoder().decode(authValue), StandardCharsets.UTF_8)
                        .split(":");
                if (decodedCredentials.length > 2) {
                    throw new AuthenticationException("Invalid Basic authentication credential format");
                }
                switch (decodedCredentials.length) {
                    case 1:
                        return refreshLearnedHostNames(request, authenticateBearerToken(decodedCredentials[0]));
                    case 2:
                        if (!allowBasicAuth) {
                            throw new AuthenticationException(
                                    "Basic authentication with username/password is not allowed");
                        }
                        return refreshLearnedHostNames(request,
                                authenticateBasicAuth(authValue, request.getRemoteAddr()));
                }
            }
        } else if (isImplicitUserRole(request)) {
            return new AnonymousUserSecurityContext();
        }
        return null;
    }

    /**
     * Decides whether a request without credentials gets the user role.
     *
     * The setting and the client's network decide first. The client can be a browser, though, which sends requests for
     * whatever page it shows. So the request must also be addressed to a name of this server, and a write or a
     * WebSocket handshake must come from a page of this server.
     */
    private boolean isImplicitUserRole(HttpServletRequest request) {
        if (!implicitUserRole && !isInTrustedNetwork(request)) {
            return false;
        }
        List<String> hostNames = getRequestHostNames(request);
        if (!isAddressedByTrustedHostName(hostNames)) {
            return false;
        }
        if (isWriteOrWebSocketHandshake(request) && isCrossOrigin(request, hostNames)) {
            return isAllowedByCors(request);
        }
        return true;
    }

    private boolean isInTrustedNetwork(HttpServletRequest request) {
        try {
            byte[] clientAddress = InetAddress.getByName(request.getRemoteAddr()).getAddress();
            return trustedNetworks.stream().anyMatch(networkCIDR -> networkCIDR.isInRange(clientAddress));
        } catch (IOException e) {
            logger.debug("Error validating trusted networks: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Returns every host name the request was addressed to: the Host header, the server name, which Jetty can be set up
     * to take from forwarded headers, and the names in X-Forwarded-Host.
     */
    private static List<String> getRequestHostNames(HttpServletRequest request) {
        List<String> names = new ArrayList<>();
        addHostName(names, request.getHeader(HttpHeaders.HOST));
        addHostName(names, request.getServerName());
        addForwardedHostNames(names, request);
        return names;
    }

    private static void addForwardedHostNames(List<String> names, HttpServletRequest request) {
        Enumeration<String> forwardedHosts = request.getHeaders(X_FORWARDED_HOST_HEADER);
        if (forwardedHosts != null) {
            for (String value : Collections.list(forwardedHosts)) {
                for (String host : value.split(",")) {
                    addHostName(names, host);
                }
            }
        }
    }

    private static void addHostName(List<String> names, @Nullable String hostAndPort) {
        String name = toHostName(hostAndPort);
        if (name != null && !names.contains(name)) {
            names.add(name);
        }
    }

    /**
     * Returns the host name of a Host header value or of a URI host in lower case, without port and trailing dot.
     * IPv6 addresses keep their brackets.
     */
    private static @Nullable String toHostName(@Nullable String hostAndPort) {
        if (hostAndPort == null) {
            return null;
        }
        String host = hostAndPort.strip().toLowerCase(Locale.ROOT);
        if (!host.startsWith("[") && host.indexOf(':') != host.lastIndexOf(':')) {
            // an IPv6 address without brackets
            host = "[" + host + "]";
        }
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            host = end > 0 ? host.substring(0, end + 1) : "";
        } else if (host.indexOf(':') >= 0) {
            host = host.substring(0, host.indexOf(':'));
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.isEmpty() ? null : host;
    }

    /**
     * Checks that the request is addressed to a name of this server.
     *
     * The owner of a domain can let a name in it resolve to the address of this server (DNS rebinding). Pages under
     * that name then have the same origin as the REST API, so the browser lets them read the answers. Requests for
     * names that can belong to somebody else therefore need credentials. A page can also send X-Forwarded-Host, so
     * the names in it have to pass as well.
     */
    private boolean isAddressedByTrustedHostName(List<String> hostNames) {
        for (String name : hostNames) {
            if (!isTrustedHostName(name)) {
                if (reportedHostNames.size() < MAX_REPORTED_VALUES && reportedHostNames.add(name)) {
                    logger.warn(
                            "Requests without credentials for '{}' do not get the implicit user role, because it is not a local host name. If this is a name of this server, sign in under it as an administrator and confirm the name on the sign-in page, or add it to 'Trusted Host Names' in the API Security settings.",
                            name);
                }
                return false;
            }
        }
        return !hostNames.isEmpty();
    }

    private boolean isTrustedHostName(String name) {
        return isLearnedOrConfiguredHostName(name) || LOCAL_HOST_NAME_PATTERN.matcher(name).matches()
                || TRUSTED_DOMAINS.stream().anyMatch(domain -> name.equals(domain) || name.endsWith("." + domain))
                || getMachineHostNames().contains(name);
    }

    private boolean isLearnedOrConfiguredHostName(String name) {
        return getLastUse(name) != null || trustedHosts.stream()
                .anyMatch(trusted -> trusted.startsWith(".") ? name.endsWith(trusted) : name.equals(trusted));
    }

    /**
     * Tells whether a page's origin is a name of this server. Only remembered names and exact names from the setting
     * count: a wildcard entry, like the automatic rules, also covers other devices of the network.
     */
    private boolean isLearnedOrConfiguredOrigin(String name) {
        return getLastUse(name) != null || trustedHosts.contains(name);
    }

    /**
     * Returns a host name of a request that is not trusted as a name of this server, by the same rules as for the
     * implicit user role. The sign-in page asks the user to confirm such a name. If there are several, the name the
     * browser used comes first, as the user sees it in the address bar: the names in X-Forwarded-Host, then the server
     * name, then the Host header.
     *
     * @param request a request for the sign-in page
     * @return a host name of the request that is not trusted, or null if all of them are trusted
     */
    public @Nullable String getUntrustedHostName(HttpServletRequest request) {
        List<String> names = new ArrayList<>();
        addForwardedHostNames(names, request);
        addHostName(names, request.getServerName());
        addHostName(names, request.getHeader(HttpHeaders.HOST));
        return names.stream().filter(name -> !isTrustedHostName(name)).findFirst().orElse(null);
    }

    /**
     * Remembers a host name that a user confirmed on the sign-in page as a name of this server, so that requests
     * without credentials can get the implicit user role under it. Only the confirmation of an administrator counts,
     * and at most 20 names are remembered. A name is forgotten when no administrator used it for a year.
     *
     * @param name a name returned by {@link #getUntrustedHostName(HttpServletRequest)} that the user typed
     * @param user the user who signed in after confirming the name
     */
    public void learnHostName(String name, User user) {
        // A user read from a hand-edited users.json can lack its roles.
        boolean administrator = Optional.ofNullable(user.getRoles()).filter(roles -> roles.contains(Role.ADMIN))
                .isPresent();
        if (!administrator || !HOST_NAME_PATTERN.matcher(name).matches() || isTrustedHostName(name)) {
            return;
        }
        // Forgets expired names first, so that they do not count against the limit.
        List.copyOf(learnedHostNames.keySet()).forEach(this::getLastUse);
        LocalDate today = today();
        boolean full;
        synchronized (learnedHostNames) {
            if (learnedHostNames.containsKey(name)) {
                return;
            }
            full = learnedHostNames.size() >= MAX_LEARNED_HOSTS;
            if (!full) {
                learnedHostNames.put(name, today);
                learnedHostStorage.put(name, new LearnedHostNameDTO(user.getName(), startOf(today)));
            }
        }
        if (full) {
            if (!learnedHostLimitReported) {
                learnedHostLimitReported = true;
                logger.warn(
                        "Not remembering '{}' as a name of this server, because {} names are remembered already. Add further names to 'Trusted Host Names' in the API Security settings.",
                        name, MAX_LEARNED_HOSTS);
            }
            return;
        }
        logger.info(
                "Remembering '{}' as a name of this server, because administrator '{}' confirmed it on the sign-in page. Requests without credentials for this name can now get the implicit user role.",
                name, user.getName());
    }

    /**
     * Returns the day on which an administrator last used a remembered name, or null if the name is not remembered.
     * A name that no administrator used for a year is forgotten here, also while openHAB is running, as it may have
     * been given up and registered by somebody else since.
     */
    private @Nullable LocalDate getLastUse(String name) {
        LocalDate lastUsed = learnedHostNames.get(name);
        if (lastUsed == null || !isExpired(lastUsed, today())) {
            return lastUsed;
        }
        // Only removes this very entry, so that a name confirmed again in the meantime is kept.
        if (learnedHostNames.remove(name, lastUsed)) {
            synchronized (learnedHostNames) {
                // The stored copy of a name confirmed again in the meantime must stay as well.
                if (!learnedHostNames.containsKey(name)) {
                    learnedHostStorage.remove(name);
                }
            }
            logForgottenHostName(name, lastUsed);
        }
        return null;
    }

    private static boolean isExpired(LocalDate lastUsed, LocalDate today) {
        return lastUsed.isBefore(today.minusYears(1));
    }

    private void logForgottenHostName(String name, LocalDate lastUsed) {
        logger.info("Forgetting '{}' as a name of this server, because no administrator has used it since {}.", name,
                lastUsed);
    }

    /**
     * Notes that an administrator sent a request with credentials under remembered names, so that they are kept. New
     * names are only learned from the sign-in page.
     */
    private SecurityContext refreshLearnedHostNames(HttpServletRequest request, SecurityContext context) {
        if (context.isUserInRole(Role.ADMIN)) {
            for (String name : getRequestHostNames(request)) {
                LocalDate lastUsed = getLastUse(name);
                if (lastUsed != null) {
                    refreshHostName(name, lastUsed, context);
                }
            }
        }
        return context;
    }

    /**
     * Notes that an administrator used a remembered name again, at most once a day.
     */
    private void refreshHostName(String name, LocalDate lastUsed, SecurityContext context) {
        LocalDate today = today();
        if (lastUsed.isBefore(today) && learnedHostNames.replace(name, lastUsed, today)) {
            learnedHostStorage.put(name, new LearnedHostNameDTO(getUserName(context), startOf(today)));
        }
    }

    /**
     * Loads the remembered host names. A name that no administrator used for a year is forgotten. Entries edited by
     * hand are written back in normal form, and an entry without a usable day, or with a day after today, gets today.
     */
    private void loadLearnedHostNames() {
        LocalDate today = today();
        for (String key : List.copyOf(learnedHostStorage.getKeys())) {
            String name = toHostName(key);
            if (name == null || !HOST_NAME_PATTERN.matcher(name).matches()) {
                learnedHostStorage.remove(key);
                logger.warn("Removing '{}' from the remembered host names, because it is not a host name.", key);
                continue;
            }
            // A value of another type, from an edit by hand, must not stop this component from starting.
            Object stored = learnedHostStorage.get(key);
            LearnedHostNameDTO entry = stored instanceof LearnedHostNameDTO learned ? learned : null;
            Instant lastUsedTime = entry != null ? entry.lastUsed : null;
            LocalDate lastUsed = lastUsedTime != null ? toDate(lastUsedTime) : null;
            if (lastUsed != null && isExpired(lastUsed, today)) {
                learnedHostStorage.remove(key);
                logForgottenHostName(name, lastUsed);
                continue;
            }
            if (lastUsed == null || lastUsed.isAfter(today) || !name.equals(key)) {
                lastUsed = lastUsed == null || lastUsed.isAfter(today) ? today : lastUsed;
                String user = entry != null ? entry.user : null;
                learnedHostStorage.remove(key);
                learnedHostStorage.put(name, new LearnedHostNameDTO(user != null ? user : "", startOf(lastUsed)));
            }
            learnedHostNames.put(name, lastUsed);
        }
        if (!learnedHostNames.isEmpty()) {
            logger.info(
                    "Requests without credentials get the implicit user role under these remembered names of this server: {}",
                    String.join(", ", new TreeSet<>(learnedHostNames.keySet())));
        }
    }

    private static Instant startOf(LocalDate day) {
        return day.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    /**
     * Returns the day of a stored time in UTC, or null for a time edited by hand that is outside the range of a date.
     */
    private static @Nullable LocalDate toDate(Instant time) {
        try {
            return LocalDate.ofInstant(time, ZoneOffset.UTC);
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static String getUserName(SecurityContext context) {
        Principal principal = context.getUserPrincipal();
        return principal != null ? principal.getName() : "";
    }

    /**
     * Returns the current day in UTC, which is precise enough for marking a name as used. Tests replace it to move
     * through time.
     */
    LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    private Set<String> getMachineHostNames() {
        Set<String> names = machineHostNames;
        if (names == null) {
            names = lookUpMachineHostNames();
            machineHostNames = names;
        }
        return names;
    }

    /**
     * Returns the host name of this machine. It is only looked up when a request has a name that the other rules do not
     * cover, because the lookup can be slow.
     */
    Set<String> lookUpMachineHostNames() {
        try {
            String name = toHostName(InetAddress.getLocalHost().getHostName());
            return name != null ? Set.of(name) : Set.of();
        } catch (UnknownHostException e) {
            logger.debug("Cannot determine the host name of this machine: {}", e.getMessage());
            return Set.of();
        }
    }

    /**
     * Tells whether the request can change something. A WebSocket handshake counts as well, because the socket accepts
     * commands and the browser lets any page read what it receives.
     */
    private static boolean isWriteOrWebSocketHandshake(HttpServletRequest request) {
        String upgrade = request.getHeader(UPGRADE_HEADER);
        return !SAFE_METHODS.contains(String.valueOf(request.getMethod()))
                || (upgrade != null && upgrade.toLowerCase(Locale.ROOT).contains("websocket"))
                || request.getHeader(SEC_WEBSOCKET_VERSION_HEADER) != null;
    }

    /**
     * Tells whether a browser sent the request for a page of another site.
     *
     * Browsers send Sec-Fetch-Site to HTTPS and localhost addresses, and current browsers send Origin with every write
     * and WebSocket handshake, and a page can change neither. Apps and scripts send neither, so their requests are not
     * cross-origin. Origin is compared by host name only, because myopenHAB forwards requests with a port that the
     * browser did not use. A remembered name or an exact name from the setting counts as well, so a reverse proxy that
     * replaces Host keeps working when the browser's name is in the setting.
     */
    private boolean isCrossOrigin(HttpServletRequest request, List<String> hostNames) {
        String fetchSite = request.getHeader(SEC_FETCH_SITE_HEADER);
        if ("same-origin".equalsIgnoreCase(fetchSite) || "none".equalsIgnoreCase(fetchSite)) {
            return false;
        }
        if ("cross-site".equalsIgnoreCase(fetchSite)) {
            return true;
        }
        String origin = request.getHeader(ORIGIN_HEADER);
        if (origin == null) {
            return fetchSite != null;
        }
        String originHostName = getOriginHostName(origin);
        return originHostName == null
                || !(hostNames.contains(originHostName) || isLearnedOrConfiguredOrigin(originHostName));
    }

    private static @Nullable String getOriginHostName(String origin) {
        Matcher matcher = ORIGIN_PATTERN.matcher(origin.strip().toLowerCase(Locale.ROOT));
        return matcher.matches() ? toHostName(matcher.group(1)) : null;
    }

    /**
     * Keeps the implicit user role for a page of another site only if CORS is enabled, because such installations let
     * other sites use the REST API on purpose.
     */
    private boolean isAllowedByCors(HttpServletRequest request) {
        String origin = String.valueOf(request.getHeader(ORIGIN_HEADER));
        if (!corsConfiguration.isEnabled()) {
            logger.debug("Not granting the implicit user role to a {} request from a page of '{}'", request.getMethod(),
                    origin);
            return false;
        }
        if (reportedCorsOrigins.size() < MAX_REPORTED_VALUES && reportedCorsOrigins.add(origin)) {
            logger.warn(
                    "CORS is enabled, so requests without credentials from pages of '{}' get the implicit user role. Any web site can then send commands through a visitor's browser. Give such pages an API token and disable CORS.",
                    origin);
        }
        return true;
    }

    /**
     * Returns the configured trusted networks that contain a loopback address.
     *
     * Such a network cannot distinguish a local client from a remote one as soon as a reverse proxy forwards requests
     * from the same host, because all of them arrive with the address of the proxy.
     *
     * @return the offending networks, in configuration order
     */
    List<String> findLoopbackTrustedNetworks() {
        return trustedNetworks.stream().filter(CIDR::containsLoopbackAddress).map(CIDR::toString).toList();
    }

    private List<CIDR> parseTrustedNetworks(String value) {
        var cidrList = new ArrayList<CIDR>();
        for (var cidrString : value.split(",")) {
            try {
                if (!cidrString.isBlank()) {
                    cidrList.add(new CIDR(cidrString.trim()));
                }
            } catch (UnknownHostException e) {
                logger.warn("Error parsing trusted network cidr: {}", cidrString);
            }
        }
        return cidrList;
    }

    /**
     * Parses the trusted host names. An entry such as "*.example.org" is kept as ".example.org" and matches every name
     * below example.org. Users often paste a URL, so a scheme and a path are left out.
     */
    private List<String> parseTrustedHosts(String value) {
        List<String> hosts = new ArrayList<>();
        for (String entry : value.split(",")) {
            String trimmed = entry.strip().replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://", "").replaceFirst("/.*", "");
            if (trimmed.isEmpty()) {
                continue;
            }
            boolean wildcard = trimmed.startsWith("*.");
            String name = toHostName(wildcard ? trimmed.substring(2) : trimmed);
            try {
                // Browsers send names such as "bücher.example" in their ASCII form.
                name = name != null ? IDN.toASCII(name) : null;
            } catch (IllegalArgumentException e) {
                name = null;
            }
            if (name == null || !(HOST_NAME_PATTERN.matcher(name).matches()
                    || LOCAL_HOST_NAME_PATTERN.matcher(name).matches())) {
                logger.warn("Ignoring '{}' in 'Trusted Host Names', because it is not a host name.", entry.strip());
                continue;
            }
            hosts.add(wildcard ? "." + name : name);
        }
        return List.copyOf(hosts);
    }

    private static class CIDR {
        private static final Pattern CIDR_PATTERN = Pattern.compile("(?<networkAddress>.*?)/(?<prefixLength>\\d+)");
        private static final byte[] LOOPBACK_V4 = new byte[] { 127, 0, 0, 1 };
        private static final byte[] LOOPBACK_V6 = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1 };
        private final String cidr;
        private final byte[] networkBytes;
        private final int prefix;

        public CIDR(String cidr) throws UnknownHostException {
            Matcher m = CIDR_PATTERN.matcher(cidr);
            if (!m.matches()) {
                throw new UnknownHostException();
            }
            this.cidr = cidr;
            this.prefix = Integer.parseInt(m.group("prefixLength"));
            this.networkBytes = InetAddress.getByName(m.group("networkAddress")).getAddress();
        }

        public boolean containsLoopbackAddress() {
            return isInRange(LOOPBACK_V4) || isInRange(LOOPBACK_V6);
        }

        @Override
        public String toString() {
            return cidr;
        }

        public boolean isInRange(byte[] address) {
            if (networkBytes.length != address.length) {
                return false;
            }
            int p = this.prefix;
            int i = 0;
            while (p > 8) {
                if (networkBytes[i] != address[i]) {
                    return false;
                }
                ++i;
                p -= 8;
            }
            final int m = (65280 >> p) & 255;
            return (networkBytes[i] & m) == (address[i] & m);
        }
    }
}
