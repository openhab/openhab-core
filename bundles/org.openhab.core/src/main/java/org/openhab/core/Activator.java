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
package org.openhab.core;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.osgi.annotation.bundle.Header;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Extension of the default OSGi bundle activator
 *
 * @author Jan N. Klug - Initial contribution
 * @author Kai Kreuzer - Deny other users access to the configuration folder
 */
@Header(name = Constants.BUNDLE_ACTIVATOR, value = "${@class}")
@NonNullByDefault
public final class Activator implements BundleActivator {

    private static final String CONFIGURATION_FOLDER_PROPERTY = "felix.cm.dir";
    private static final String DEFAULT_CONFIGURATION_FOLDER = "config";
    private static final Set<PosixFilePermission> OTHERS_PERMISSIONS = Set.of(PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE);
    // the permission bits including setuid, setgid and sticky, and those of other users, in the "unix:mode" attribute
    private static final int MODE_BITS = 07777;
    private static final int OTHERS_MODE_BITS = 07;

    private final Logger logger = LoggerFactory.getLogger(Activator.class);

    @Override
    public void start(@Nullable BundleContext bc) throws Exception {
        logger.info("Starting openHAB {} ({})", OpenHAB.getVersion(), OpenHAB.buildString());
        ServiceReference<ConfigurationAdmin> ref;
        if (bc != null && (ref = bc.getServiceReference(ConfigurationAdmin.class)) != null) {
            removePermissionsOfOthersFromConfigurationFolder(bc, ref);
            ConfigurationAdmin ca = bc.getService(ref);
            Configuration conf = ca.getConfiguration(OpenHAB.ADDONS_SERVICE_PID);
            conf.setBundleLocation("?openhab");
            bc.ungetService(ref);
        } else {
            logger.warn("Could not acquire ConfigurationAdmin instance, configuration \"{}\" might not work correctly",
                    OpenHAB.ADDONS_SERVICE_PID);
        }
    }

    /**
     * Removes the permissions of other users from the folder in which Felix Configuration Admin stores the
     * configurations, and keeps those of its owner and group. The configurations can hold passwords, and Configuration
     * Admin creates its files and folders with the permissions of the umask. Without access to the folder, other users
     * can open none of them. A failure is logged and does not prevent the start.
     * <p>
     * Package-private so that tests can call it without a running framework.
     *
     * @param bc the context of this bundle
     * @param ref the reference to Configuration Admin
     */
    void removePermissionsOfOthersFromConfigurationFolder(BundleContext bc, ServiceReference<ConfigurationAdmin> ref) {
        // Like Configuration Admin, use the data area of its bundle for a relative folder and for the default one.
        String location = bc.getProperty(CONFIGURATION_FOLDER_PROPERTY);
        File folder = new File(location != null ? location : DEFAULT_CONFIGURATION_FOLDER);
        if (!folder.isAbsolute()) {
            Bundle configurationAdminBundle = ref.getBundle();
            folder = configurationAdminBundle != null ? configurationAdminBundle.getDataFile(folder.getPath()) : null;
        }
        if (folder == null || !folder.isDirectory()) {
            return;
        }
        Path path = folder.toPath();
        try {
            if (path.getFileSystem().supportedFileAttributeViews().contains("unix")) {
                // Files.setPosixFilePermissions would also clear the setgid and sticky bits, the mode keeps them
                int mode = (int) Files.getAttribute(path, "unix:mode") & MODE_BITS;
                if ((mode & OTHERS_MODE_BITS) != 0) {
                    Files.setAttribute(path, "unix:mode", mode & ~OTHERS_MODE_BITS);
                }
            } else if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Set<PosixFilePermission> permissions = new HashSet<>(Files.getPosixFilePermissions(path));
                if (permissions.removeAll(OTHERS_PERMISSIONS)) {
                    Files.setPosixFilePermissions(path, permissions);
                }
            }
        } catch (IOException e) {
            logger.warn("Could not remove the permissions of other users from '{}': {}", path, e.getMessage());
        }
    }

    @Override
    public void stop(@Nullable BundleContext context) throws Exception {
        // do nothing
    }
}
