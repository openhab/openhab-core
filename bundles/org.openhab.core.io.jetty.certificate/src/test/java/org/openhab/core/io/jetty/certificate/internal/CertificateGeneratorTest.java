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
package org.openhab.core.io.jetty.certificate.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.osgi.framework.BundleContext;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link CertificateGenerator}.
 *
 * @author Kai Kreuzer - Initial contribution
 */
@NonNullByDefault
public class CertificateGeneratorTest {

    private static final String KEYSTORE_PATH_PROPERTY = "jetty.keystore.path";

    private @Nullable String previousKeystorePath;
    private @NonNullByDefault({}) Path keystore;

    @BeforeEach
    public void setUp(@TempDir Path tempDir) {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        keystore = tempDir.resolve("keystore");
        previousKeystorePath = System.setProperty(KEYSTORE_PATH_PROPERTY, keystore.toString());
    }

    @AfterEach
    public void tearDown() {
        String previous = previousKeystorePath;
        if (previous == null) {
            System.clearProperty(KEYSTORE_PATH_PROPERTY);
        } else {
            System.setProperty(KEYSTORE_PATH_PROPERTY, previous);
        }
    }

    @Test
    public void newKeystoreIsOnlyAccessibleToItsOwner() throws Exception {
        new CertificateGenerator().start(mock(BundleContext.class));

        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(keystore));
        assertNotNull(loadKeystore().getCertificate("mykey"));
    }

    @Test
    public void existingKeystoreLosesThePermissionsOfOtherUsersAndKeepsTheCertificate() throws Exception {
        new CertificateGenerator().start(mock(BundleContext.class));
        Certificate certificate = loadKeystore().getCertificate("mykey");
        // as an earlier version created it with the umask 022
        Files.setPosixFilePermissions(keystore, PosixFilePermissions.fromString("rw-r--r--"));

        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        loggerContext.getLogger(CertificateGenerator.class).addAppender(log);
        try {
            new CertificateGenerator().start(mock(BundleContext.class));
            // the permissions are fixed now, so there is no second warning
            new CertificateGenerator().start(mock(BundleContext.class));
        } finally {
            loggerContext.getLogger(CertificateGenerator.class).detachAppender(log);
        }

        assertEquals(PosixFilePermissions.fromString("rw-r-----"), Files.getPosixFilePermissions(keystore));
        assertEquals(certificate, loadKeystore().getCertificate("mykey"));
        List<ILoggingEvent> warnings = log.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().getFormattedMessage().contains("was accessible to other users"));
    }

    private KeyStore loadKeystore() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("JKS");
        try (InputStream stream = Files.newInputStream(keystore)) {
            keyStore.load(stream, "openhab".toCharArray());
        }
        return keyStore;
    }
}
