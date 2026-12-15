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
package org.openhab.core.ui.icon.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.ui.icon.AbstractResourceIconProvider;
import org.openhab.core.ui.icon.IconProvider;
import org.openhab.core.ui.icon.IconSet;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The custom icon provider supports custom icons in the configurations/icons
 * folder. If a custom icon is found, it will be used over the standard system icon.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Dan Cunningham - Keep icon lookups inside the icons folder
 */
@Component(immediate = true, service = { IconProvider.class })
@NonNullByDefault
public class CustomIconProvider extends AbstractResourceIconProvider {

    @Activate
    public CustomIconProvider(final @Reference TranslationProvider i18nProvider) {
        super(i18nProvider);
    }

    private @Nullable Path getIconFile(String filename, String iconSetId) {
        Path iconsFolder = Path.of(OpenHAB.getConfigFolder(), "icons").toAbsolutePath().normalize();
        Path folder;
        try {
            folder = iconsFolder.resolve(iconSetId).normalize();
        } catch (InvalidPathException e) {
            return null;
        }
        // The icon set id comes from the request, so it must not lead out of the icons folder.
        if (!folder.startsWith(iconsFolder)) {
            return null;
        }
        try {
            IconFileFinder finder = new IconFileFinder(filename, iconsFolder.toRealPath());
            Files.walkFileTree(folder, Set.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, finder);
            return finder.iconFile;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Finds an icon file below an icon set folder. Symbolic links are followed only as long as they lead to a place
     * inside the icons folder, because icon packs are unpacked there and a link in a pack must not give access to other
     * files.
     */
    private static class IconFileFinder extends SimpleFileVisitor<Path> {

        private final String filename;
        private final Path realIconsFolder;
        private @Nullable Path iconFile;

        IconFileFinder(String filename, Path realIconsFolder) {
            this.filename = filename;
            this.realIconsFolder = realIconsFolder;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path dir, @Nullable BasicFileAttributes attrs) {
            return realPathInIconsFolder(dir) != null ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
        }

        @Override
        public FileVisitResult visitFile(Path file, @Nullable BasicFileAttributes attrs) {
            if (filename.equals(file.getFileName().toString())) {
                iconFile = realPathInIconsFolder(file);
                if (iconFile != null) {
                    return FileVisitResult.TERMINATE;
                }
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, @Nullable IOException e) {
            return FileVisitResult.CONTINUE;
        }

        private @Nullable Path realPathInIconsFolder(Path path) {
            try {
                Path realPath = path.toRealPath();
                return realPath.startsWith(realIconsFolder) ? realPath : null;
            } catch (IOException e) {
                return null;
            }
        }
    }

    @Override
    protected @Nullable InputStream getResource(String iconSetId, String resourceName) {
        Path file = getIconFile(resourceName, iconSetId);
        if (file != null) {
            try {
                return Files.newInputStream(file);
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    @Override
    protected boolean hasResource(String iconSetId, String resourceName) {
        return getIconFile(resourceName, iconSetId) != null;
    }

    @Override
    public Set<IconSet> getIconSets(@Nullable Locale locale) {
        return Set.of();
    }

    @Override
    protected Integer getPriority() {
        return 5;
    }
}
