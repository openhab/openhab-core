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

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Hashtable;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleException;
import org.osgi.framework.Constants;
import org.osgi.framework.startlevel.BundleStartLevel;

/**
 * Tests {@link AddonsFolderBundleStarter}.
 *
 * @author Michael Loercher - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class AddonsFolderBundleStarterTest {

    private @TempDir @NonNullByDefault({}) Path tempDir;
    private @NonNullByDefault({}) Path addonsDirectory;
    private @Mock @NonNullByDefault({}) BundleContext bundleContext;
    private @NonNullByDefault({}) AddonsFolderBundleStarter starter;

    private boolean cancelled = false;

    @BeforeEach
    public void setUp() throws IOException {
        addonsDirectory = Files.createDirectory(tempDir.resolve("addons")).toAbsolutePath().normalize();
        starter = new AddonsFolderBundleStarter(bundleContext, () -> cancelled);
    }

    @Test
    public void startsInstalledBundleWithActivationPolicy() throws Exception {
        Bundle bundle = bundle(createJar(addonsDirectory, "a.jar"), Bundle.INSTALLED, true, true);
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle).start(Bundle.START_ACTIVATION_POLICY);
    }

    @Test
    public void startsResolvedBundleWithoutActivationPolicy() throws Exception {
        Bundle bundle = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, true, false);
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle).start(0);
    }

    @Test
    public void doesNotStartActiveBundle() throws Exception {
        Bundle bundle = bundle(createJar(addonsDirectory, "a.jar"), Bundle.ACTIVE, true, true);
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle, never()).start(anyInt());
    }

    @Test
    public void doesNotStartBundleThatIsNotMarkedAsStarted() throws Exception {
        Bundle bundle = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, false, true);
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle, never()).start(anyInt());
    }

    @Test
    public void doesNotStartFragmentBundle() throws Exception {
        Bundle bundle = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, true, true);
        when(bundle.getHeaders()).thenReturn(new Hashtable<>(Map.of(Constants.FRAGMENT_HOST, "host.bundle")));
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle, never()).start(anyInt());
    }

    @Test
    public void doesNotStartBundleOutsideOfAddonsDirectory() throws Exception {
        Path other = Files.createDirectory(tempDir.resolve("addons-backup"));
        Bundle bundle = bundle(createJar(other, "a.jar"), Bundle.RESOLVED, true, true);
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle, never()).start(anyInt());
    }

    @Test
    public void doesNotStartBundleWhoseJarWasRemoved() throws Exception {
        Path jar = createJar(addonsDirectory, "a.jar");
        Bundle bundle = bundle(jar, Bundle.RESOLVED, true, true);
        Files.delete(jar);
        bundles(bundle);

        starter.startBundles(addonsDirectory);

        verify(bundle, never()).start(anyInt());
    }

    @Test
    public void continuesWithNextBundleIfStartFails() throws Exception {
        Bundle first = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, true, true);
        Bundle second = bundle(createJar(addonsDirectory, "b.jar"), Bundle.RESOLVED, true, true);
        doThrow(new BundleException("failed")).when(first).start(anyInt());
        bundles(first, second);

        starter.startBundles(addonsDirectory);

        verify(first).start(Bundle.START_ACTIVATION_POLICY);
        verify(second).start(Bundle.START_ACTIVATION_POLICY);
    }

    @Test
    public void doesNotStartAnyBundleIfCancelledBeforeScan() throws Exception {
        Bundle bundle = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, true, true);
        bundles(bundle);
        cancelled = true;

        starter.startBundles(addonsDirectory);

        verify(bundle, never()).start(anyInt());
    }

    @Test
    public void doesNotStartNextBundleIfCancelledDuringScan() throws Exception {
        Bundle first = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, true, true);
        Bundle second = bundle(createJar(addonsDirectory, "b.jar"), Bundle.RESOLVED, true, true);
        doAnswer(invocation -> {
            cancelled = true;
            return null;
        }).when(first).start(anyInt());
        bundles(first, second);

        starter.startBundles(addonsDirectory);

        verify(first).start(Bundle.START_ACTIVATION_POLICY);
        verify(second, never()).start(anyInt());
    }

    @Test
    public void continuesWithNextBundleIfBundleWasUninstalledDuringScan() throws Exception {
        Bundle first = bundle(createJar(addonsDirectory, "a.jar"), Bundle.RESOLVED, true, true);
        Bundle second = bundle(createJar(addonsDirectory, "b.jar"), Bundle.RESOLVED, true, true);
        when(first.adapt(BundleStartLevel.class)).thenThrow(new IllegalStateException("uninstalled"));
        bundles(first, second);

        starter.startBundles(addonsDirectory);

        verify(first, never()).start(anyInt());
        verify(second).start(Bundle.START_ACTIVATION_POLICY);
    }

    private Path createJar(Path directory, String name) throws IOException {
        return Files.createFile(directory.resolve(name));
    }

    private Bundle bundle(Path jar, int state, boolean persistentlyStarted, boolean activationPolicyUsed) {
        Bundle bundle = mock(Bundle.class);
        BundleStartLevel startLevel = mock(BundleStartLevel.class);
        when(startLevel.isPersistentlyStarted()).thenReturn(persistentlyStarted);
        when(startLevel.isActivationPolicyUsed()).thenReturn(activationPolicyUsed);
        when(bundle.adapt(BundleStartLevel.class)).thenReturn(startLevel);
        when(bundle.getLocation()).thenReturn(jar.toUri().toString());
        when(bundle.getState()).thenReturn(state);
        when(bundle.getSymbolicName()).thenReturn(jar.getFileName().toString());
        when(bundle.getHeaders()).thenReturn(new Hashtable<>());
        return bundle;
    }

    private void bundles(Bundle... bundles) {
        when(bundleContext.getBundles()).thenReturn(bundles);
    }
}
