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
package org.openhab.core.karaf.internal;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.startlevel.BundleStartLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts bundles installed from JAR files in the add-ons folder that are not active yet.
 *
 * Felix FileInstall installs and starts these JARs immediately, i.e. before the add-ons configured in addons.cfg are
 * installed. A JAR importing packages of such an add-on stays unresolved and is not retried by FileInstall.
 *
 * @author Michael Loercher - Initial contribution
 */
@NonNullByDefault
class AddonsFolderBundleStarter {

    private final Logger logger = LoggerFactory.getLogger(AddonsFolderBundleStarter.class);

    private final BundleContext bundleContext;
    private final BooleanSupplier cancelled;

    /**
     * @param bundleContext the context used to find the bundles
     * @param cancelled returns {@code true} if no further bundle must be started
     */
    AddonsFolderBundleStarter(BundleContext bundleContext, BooleanSupplier cancelled) {
        this.bundleContext = bundleContext;
        this.cancelled = cancelled;
    }

    /**
     * Starts the bundles of JAR files in the given folder that are marked as started but are not active.
     *
     * Fragments, bundles which are not marked as started (e.g. stopped by the user) and bundles whose JAR file does not
     * exist anymore are ignored. The activation policy of a bundle is preserved. A bundle which cannot be handled, e.g.
     * because it was uninstalled in the meantime, does not prevent the remaining bundles from being started.
     *
     * @param addonsDirectory the absolute and normalized add-ons folder
     */
    void startBundles(Path addonsDirectory) {
        logger.debug("Checking JAR bundles of the add-ons folder '{}'", addonsDirectory);
        for (Bundle bundle : bundleContext.getBundles()) {
            if (cancelled.getAsBoolean()) {
                logger.debug("Stopping the check of add-ons folder bundles, the add-on installer was deactivated.");
                return;
            }
            try {
                startBundle(bundle, addonsDirectory);
            } catch (IllegalStateException e) {
                logger.debug("Skipping a bundle of the add-ons folder, it was uninstalled in the meantime: {}",
                        e.getMessage());
            } catch (Exception e) {
                logger.warn("Failed to start bundle '{}' from the add-ons folder: {}", bundle.getSymbolicName(),
                        e.getMessage(), debugException(e));
            }
        }
    }

    private void startBundle(Bundle bundle, Path addonsDirectory) throws Exception {
        if (!isJarInDirectory(bundle.getLocation(), addonsDirectory)
                || bundle.getHeaders().get(Constants.FRAGMENT_HOST) != null) {
            return;
        }
        @Nullable
        BundleStartLevel startLevel = bundle.adapt(BundleStartLevel.class);
        if (startLevel == null || !startLevel.isPersistentlyStarted()) {
            // never started or explicitly stopped, respect that
            logger.debug("Bundle '{}' from the add-ons folder is not marked as started, nothing to do.",
                    bundle.getSymbolicName());
            return;
        }
        int state = bundle.getState();
        if (state != Bundle.INSTALLED && state != Bundle.RESOLVED) {
            logger.debug("Bundle '{}' from the add-ons folder is in state {}, nothing to do.", bundle.getSymbolicName(),
                    state);
            return;
        }
        logger.info("Starting bundle '{}' ({}) from the add-ons folder, it was not active after add-on "
                + "installation (state {}).", bundle.getSymbolicName(), bundle.getVersion(), state);
        bundle.start(startLevel.isActivationPolicyUsed() ? Bundle.START_ACTIVATION_POLICY : 0);
    }

    private @Nullable Exception debugException(Exception e) {
        return logger.isDebugEnabled() ? e : null;
    }

    private static boolean isJarInDirectory(String location, Path directory) {
        try {
            URI uri = URI.create(location);
            if (!"file".equals(uri.getScheme()) || !location.endsWith(".jar")) {
                return false;
            }
            Path jar = Path.of(uri).toAbsolutePath().normalize();
            return directory.equals(jar.getParent()) && Files.isRegularFile(jar);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
