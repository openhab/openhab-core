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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jose4j.jwa.AlgorithmConstraints.ConstraintType;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKey.OutputControlLevel;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.lang.JoseException;
import org.openhab.core.OpenHAB;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.User;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This class helps with JWT tokens' building, signing, verifying and parsing.
 *
 * @author Yannick Schaus - initial contribution
 * @author Kai Kreuzer - Deny other users access to the key file and its folder
 */
@NonNullByDefault
@Component(immediate = true, service = JwtHelper.class)
public class JwtHelper {
    private final Logger logger = LoggerFactory.getLogger(JwtHelper.class);

    private static final String KEY_FILE_PATH = OpenHAB.getUserDataFolder() + File.separator + "secrets"
            + File.separator + "rsa_json_web_key.json";

    // The key file holds the private key, with which tokens for any user and role can be signed. Its folder is
    // restricted as well, as whoever can write to the folder can replace the file.
    private static final Set<PosixFilePermission> KEY_FILE_PERMISSIONS = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> KEY_FOLDER_PERMISSIONS = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> GROUP_AND_OTHERS_PERMISSIONS = Set.of(PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE);

    private static final String ISSUER_NAME = "openhab";
    private static final String AUDIENCE = "openhab";

    private RsaJsonWebKey jwtWebKey;

    public JwtHelper() {
        try {
            jwtWebKey = loadOrGenerateKey();
        } catch (Exception e) {
            logger.error("Error while initializing the JWT helper", e);
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private RsaJsonWebKey generateNewKey(Path path) throws JoseException, IOException {
        RsaJsonWebKey newKey = RsaJwkGenerator.generateJwk(2048);

        String keyJson = newKey.toJson(OutputControlLevel.INCLUDE_PRIVATE);

        // The file is created for its owner only before the key is written, whatever the umask is.
        Files.deleteIfExists(path);
        if (supportsPosixPermissions(path)) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(KEY_FILE_PERMISSIONS));
        }
        Files.writeString(path, keyJson, StandardCharsets.UTF_8);
        return newKey;
    }

    private RsaJsonWebKey loadOrGenerateKey() throws JoseException, IOException {
        Path path = Path.of(KEY_FILE_PATH);
        boolean folderRestricted = createOrRestrictFolder(path.getParent());
        if (Files.exists(path)) {
            if (!isOwnedByOwnerOfFolder(path)) {
                logger.warn(
                        "The JWT signature key '{}' does not belong to the owner of its folder. It is replaced by a new key, so all users have to log in again.",
                        path);
            } else {
                RsaJsonWebKey key = readKey(path);
                if (key != null) {
                    if (restrictToOwner(path) || folderRestricted) {
                        logger.warn(
                                "The JWT signature key '{}' was accessible to other users. It is now restricted to its owner; if the key may have been read or replaced, delete the file and restart openHAB to create a new one.",
                                path);
                    }
                    return key;
                }
            }
        }
        RsaJsonWebKey key = generateNewKey(path);
        logger.debug("Created JWT signature key in {}", KEY_FILE_PATH);
        return key;
    }

    private @Nullable RsaJsonWebKey readKey(Path path) {
        try (final BufferedReader reader = Files.newBufferedReader(path)) {
            return (RsaJsonWebKey) JsonWebKey.Factory.newJwk(reader.readLine());
        } catch (IOException | JoseException e) {
            logger.debug("Could not read the JWT signature key '{}', a new one is created: {}", path, e.getMessage());
            return null;
        }
    }

    /**
     * Creates the folder of the key file for its owner only, or removes the permissions of the group and of other users
     * from a folder that an earlier version created with the permissions of the umask.
     *
     * @return {@code true} if the permissions of an existing folder were restricted
     */
    private boolean createOrRestrictFolder(Path folder) throws IOException {
        if (!supportsPosixPermissions(folder)) {
            Files.createDirectories(folder);
            return false;
        } else if (Files.isDirectory(folder)) {
            return restrictToOwner(folder);
        } else {
            Files.createDirectories(folder, PosixFilePermissions.asFileAttribute(KEY_FOLDER_PERMISSIONS));
            return false;
        }
    }

    /**
     * Removes the permissions of the group and of other users from the key file or its folder. Only openHAB needs the
     * key: whoever can read it can sign tokens for any user and role, and whoever can write it or its folder can
     * replace it with a key of their own. A failure is logged and does not prevent using the key.
     *
     * @return {@code true} if permissions were removed
     */
    private boolean restrictToOwner(Path path) {
        if (!supportsPosixPermissions(path)) {
            return false;
        }
        try {
            Set<PosixFilePermission> permissions = new HashSet<>(Files.getPosixFilePermissions(path));
            if (permissions.removeAll(GROUP_AND_OTHERS_PERMISSIONS)) {
                Files.setPosixFilePermissions(path, permissions);
                return true;
            }
        } catch (IOException e) {
            logger.warn("Could not restrict the access to '{}' to its owner: {}", path, e.getMessage());
        }
        return false;
    }

    /**
     * Checks whether the key file belongs to the owner of its folder, so that a key file that another account put into
     * the folder of openHAB is not used. The owner of the folder is compared rather than the account that openHAB runs
     * as: on mounts that report a fixed owner for all files, or where folder and file consistently belong to another
     * account such as root, the key has to keep working. Only checked where the file system supports POSIX
     * permissions: on Windows, files created by an administrator can belong to the Administrators group instead of the
     * account.
     *
     * @return {@code false} if the file belongs to another account than its folder, {@code true} otherwise or if the
     *         owners cannot be determined
     */
    private boolean isOwnedByOwnerOfFolder(Path path) {
        Path folder = path.getParent();
        if (folder == null || !supportsPosixPermissions(path)) {
            return true;
        }
        try {
            return Files.getOwner(path).equals(Files.getOwner(folder));
        } catch (IOException | UnsupportedOperationException e) {
            return true;
        }
    }

    private static boolean supportsPosixPermissions(Path path) {
        return path.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    /**
     * Builds a new access token.
     *
     * @param user the user (subject) to build the token, it will also add the roles as claims
     * @param clientId the client ID the token is for
     * @param scope the scope the token is valid for
     * @param tokenLifetime the lifetime of the token in minutes before it expires
     *
     * @return a base64-encoded signed JWT token to be passed as a bearer token in API requests
     */
    public String getJwtAccessToken(User user, String clientId, String scope, int tokenLifetime) {
        try {
            JwtClaims jwtClaims = new JwtClaims();
            jwtClaims.setIssuer(ISSUER_NAME);
            jwtClaims.setAudience(AUDIENCE);
            jwtClaims.setExpirationTimeMinutesInTheFuture(tokenLifetime);
            jwtClaims.setGeneratedJwtId();
            jwtClaims.setIssuedAtToNow();
            jwtClaims.setNotBeforeMinutesInThePast(2);
            jwtClaims.setSubject(user.getName());
            jwtClaims.setClaim("client_id", clientId);
            jwtClaims.setClaim("scope", scope);
            jwtClaims.setStringListClaim("role", new ArrayList<>(user.getRoles() != null ? user.getRoles() : Set.of()));

            JsonWebSignature jws = new JsonWebSignature();
            jws.setPayload(jwtClaims.toJson());
            jws.setKey(jwtWebKey.getPrivateKey());
            jws.setKeyIdHeaderValue(jwtWebKey.getKeyId());
            jws.setAlgorithmHeaderValue(AlgorithmIdentifiers.RSA_USING_SHA256);

            return jws.getCompactSerialization();
        } catch (JoseException e) {
            throw new IllegalStateException("Error while writing JWT token", e);
        }
    }

    /**
     * Performs verifications on a JWT token, then parses it into an {@link AuthenticationException} instance
     *
     * @param jwt the base64-encoded JWT token from the request
     * @return the {@link Authentication} derived from the information in the token
     * @throws AuthenticationException
     */
    public Authentication verifyAndParseJwtAccessToken(String jwt) throws AuthenticationException {
        JwtConsumer jwtConsumer = new JwtConsumerBuilder().setRequireExpirationTime().setAllowedClockSkewInSeconds(30)
                .setRequireSubject().setExpectedIssuer(ISSUER_NAME).setExpectedAudience(AUDIENCE)
                .setVerificationKey(jwtWebKey.getKey())
                .setJwsAlgorithmConstraints(ConstraintType.PERMIT, AlgorithmIdentifiers.RSA_USING_SHA256).build();

        try {
            JwtClaims jwtClaims = jwtConsumer.processToClaims(jwt);
            String username = jwtClaims.getSubject();
            List<String> roles = jwtClaims.getStringListClaimValue("role");
            String scope = jwtClaims.getStringClaimValue("scope");
            return new Authentication(username, roles.toArray(new String[roles.size()]), scope);
        } catch (InvalidJwtException | MalformedClaimException e) {
            throw new AuthenticationException("Error while processing JWT token", e);
        }
    }
}
