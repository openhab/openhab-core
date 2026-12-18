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
package org.openhab.core.storage.json.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.test.java.JavaTest;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * This test makes sure that the JsonStorage loads all stored numbers as BigDecimal
 *
 * @author Stefan Triller - Initial contribution
 * @author Samie Salonen - test for ensuring ordering of keys in json
 * @author Dan Cunningham - tests for safe writes and for reading stored data back
 * @author Kai Kreuzer - tests for the permissions of the database files
 */
@NonNullByDefault
public class JsonStorageTest extends JavaTest {

    private static final int NO_AUTO_FLUSH = 1_000_000;

    private @NonNullByDefault({}) JsonStorage<DummyObject> objectStorage;
    private @NonNullByDefault({}) File tmpFile;
    private @NonNullByDefault({}) Path tmpDir;
    private @NonNullByDefault({}) Path backupDir;

    @BeforeEach
    public void setUp(@TempDir Path tmpDir) throws IOException {
        this.tmpDir = tmpDir;
        // JsonStorage writes a backup copy into a "backup" folder next to the database file and stays dirty (and
        // thus rewrites the database file on every scheduled flush) if that fails
        backupDir = Files.createDirectory(tmpDir.resolve("backup"));
        tmpFile = tmpDir.resolve("storage-debug.json").toFile();
        objectStorage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of());
    }

    @AfterEach
    public void tearDown() {
        // put() schedules an asynchronous commit, which must not write into the temporary directory while JUnit
        // deletes it
        objectStorage.flush();
    }

    private void persistAndReadAgain() {
        objectStorage.flush();
        waitForAssert(() -> {
            objectStorage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of());
            DummyObject dummy = objectStorage.get("DummyObject");
            assertNotNull(dummy);
            assertNotNull(dummy.configuration);
        });
    }

    @Test
    public void allInsertedNumbersAreLoadedAsBigDecimalFromCache() {
        objectStorage.put("DummyObject", new DummyObject());
        DummyObject dummy = objectStorage.get("DummyObject");

        assertNotNull(dummy);
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testShort"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testInt"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testLong"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testDouble"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testFloat"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testBigDecimal"));
        assertInstanceOf(Boolean.class, dummy.configuration.get("testBoolean"));
        assertInstanceOf(String.class, dummy.configuration.get("testString"));
    }

    @Test
    public void allInsertedNumbersAreLoadedAsBigDecimalFromDisk() {
        objectStorage.put("DummyObject", new DummyObject());
        persistAndReadAgain();
        DummyObject dummy = objectStorage.get("DummyObject");

        assertNotNull(dummy);
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testShort"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testInt"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testLong"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testDouble"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testFloat"));
        assertInstanceOf(BigDecimal.class, dummy.configuration.get("testBigDecimal"));
        assertInstanceOf(Boolean.class, dummy.configuration.get("testBoolean"));
        assertInstanceOf(String.class, dummy.configuration.get("testString"));
    }

    @Test
    public void testIntegerScaleFromCache() {
        objectStorage.put("DummyObject", new DummyObject());
        DummyObject dummy = objectStorage.get("DummyObject");

        assertNotNull(dummy);
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testShort")).scale());
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testInt")).scale());
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testLong")).scale());
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testBigDecimal")).scale());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testIntegerScaleFromDisk() {
        objectStorage.put("DummyObject", new DummyObject());
        persistAndReadAgain();
        DummyObject dummy = objectStorage.get("DummyObject");

        assertNotNull(dummy);
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testShort")).scale());
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testInt")).scale());
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testLong")).scale());
        assertEquals(0, ((BigDecimal) dummy.configuration.get("testBigDecimal")).scale());
        assertEquals(0, ((List<BigDecimal>) dummy.configuration.get("multiInt")).getFirst().scale());
        assertEquals(0, ((List<BigDecimal>) dummy.configuration.get("multiInt")).get(1).scale());
        assertEquals(0, ((List<BigDecimal>) dummy.configuration.get("multiInt")).get(2).scale());
        assertEquals(0, ((BigDecimal) dummy.channels.getFirst().configuration.get("testChildLong")).scale());
    }

    @Test
    public void testStableOutput() throws IOException {
        objectStorage.put("DummyObject", new DummyObject());
        persistAndReadAgain();
        String storageString1 = Files.readString(tmpFile.toPath());

        objectStorage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of());
        objectStorage.flush();
        String storageString2 = Files.readString(tmpFile.toPath());

        assertEquals(storageString1, storageString2);
    }

    @Test
    public void flushReplacesTheFileInsteadOfRewritingIt() throws IOException {
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        Object fileKey = fileKey(tmpFile);

        objectStorage.put("Another", new DummyObject());
        objectStorage.flush();

        assertNotEquals(fileKey, fileKey(tmpFile));
        assertNoTempFiles();
        persistAndReadAgain();
        assertNotNull(objectStorage.get("Another"));
    }

    @Test
    public void flushWritesInPlaceWhenTheFileCannotBeReplaced() throws IOException {
        objectStorage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                // Renaming over a file that is bind mounted on its own fails like this.
                throw new FileSystemException(source.toString(), target.toString(), "Device or resource busy");
            }
        };
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        Object fileKey = fileKey(tmpFile);

        objectStorage.put("Another", new DummyObject());
        objectStorage.flush();

        assertEquals(fileKey, fileKey(tmpFile));
        assertNoTempFiles();
        persistAndReadAgain();
        assertNotNull(objectStorage.get("Another"));
    }

    @Test
    public void flushWritesInPlaceWhenTheFolderDoesNotAllowNewFiles() throws IOException {
        objectStorage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of()) {
            @Override
            void createFile(Path path) throws IOException {
                if (isTempFile(path)) {
                    throw new AccessDeniedException(path.toString());
                }
                super.createFile(path);
            }
        };
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        Object fileKey = fileKey(tmpFile);

        objectStorage.put("Another", new DummyObject());
        objectStorage.flush();

        assertEquals(fileKey, fileKey(tmpFile));
        persistAndReadAgain();
        assertNotNull(objectStorage.get("Another"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "create", "write" })
    public void errorWritingTheNewFileLeavesTheFileUnchanged(String failingStep) throws IOException {
        Path path = tmpDir.resolve("users.json");
        AtomicBoolean failing = new AtomicBoolean();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void createFile(Path file) throws IOException {
                if (failing.get() && "create".equals(failingStep) && isTempFile(file)) {
                    throw new FileSystemException(file.toString(), null, "Input/output error");
                }
                super.createFile(file);
            }

            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (failing.get() && "write".equals(failingStep) && isTempFile(file)) {
                    throw new IOException("Input/output error");
                }
                super.writeFile(file, data, sync);
            }
        };
        storage.put("a", "old");
        storage.flush();
        String content = Files.readString(path);
        Object fileKey = fileKey(path.toFile());
        List<String> backups = listBackups();

        failing.set(true);
        storage.put("b", "new");
        storage.flush();

        assertEquals(content, Files.readString(path));
        assertEquals(fileKey, fileKey(path.toFile()));
        assertEquals(backups, listBackups());
        assertNoTempFiles();

        failing.set(false);
        storage.flush();
        assertEquals("new",
                new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of()).get("b"));
    }

    @Test
    public void failedInPlaceWriteLeavesTheDataInTheBackups() throws IOException {
        Path path = tmpDir.resolve("users.json");
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                throw new FileSystemException(source.toString(), target.toString(), "Device or resource busy");
            }

            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (file.equals(path) && new String(data, StandardCharsets.UTF_8).contains("new")) {
                    Files.writeString(path, "{");
                    throw new IOException("No space left on device");
                }
                super.writeFile(file, data, sync);
            }
        };
        storage.put("a", "old");
        storage.flush();
        storage.put("b", "new");
        storage.flush();

        assertEquals("{", Files.readString(path));
        storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of());
        assertEquals("old", storage.get("a"));
        assertEquals("new", storage.get("b"));
    }

    @ParameterizedTest
    @ValueSource(ints = { 2, 0 })
    public void failingInPlaceWritesKeepTheNumberOfBackups(int backupFiles) throws IOException {
        Path path = tmpDir.resolve("users.json");
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, backupFiles, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                throw new FileSystemException(source.toString(), target.toString(), "Device or resource busy");
            }

            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (file.equals(path)) {
                    throw new FileSystemException(file.toString(), null, "Read-only file system");
                }
                super.writeFile(file, data, sync);
            }
        };
        for (int i = 0; i < 5; i++) {
            storage.put("a", "value " + i);
            storage.flush();
        }

        List<String> backups = listBackups();
        assertEquals(Math.max(backupFiles, 1), backups.size());
        assertTrue(Files.readString(backupDir.resolve(backups.getLast())).contains("value 4"));
    }

    @Test
    public void failedBackupBeforeAnInPlaceWriteIsDeleted() throws IOException {
        Path path = tmpDir.resolve("users.json");
        AtomicBoolean failing = new AtomicBoolean();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                throw new FileSystemException(source.toString(), target.toString(), "Device or resource busy");
            }

            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (failing.get() && backupDir.equals(file.getParent())) {
                    throw new IOException("No space left on device");
                }
                super.writeFile(file, data, sync);
            }
        };
        storage.put("a", "old");
        storage.flush();
        String content = Files.readString(path);
        List<String> backups = listBackups();

        failing.set(true);
        for (int i = 0; i < 3; i++) {
            storage.put("a", "new " + i);
            storage.flush();
        }

        assertEquals(content, Files.readString(path));
        assertEquals(backups, listBackups());
    }

    @Test
    public void failedBackupAfterAReplaceIsDeleted() throws IOException {
        Path path = tmpDir.resolve("users.json");
        AtomicBoolean failing = new AtomicBoolean();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (failing.get() && backupDir.equals(file.getParent())) {
                    throw new IOException("No space left on device");
                }
                super.writeFile(file, data, sync);
            }
        };
        storage.put("a", "old");
        storage.flush();
        List<String> backups = listBackups();

        failing.set(true);
        for (int i = 0; i < 3; i++) {
            storage.put("a", "new " + i);
            storage.flush();
        }

        assertTrue(Files.readString(path).contains("new 2"));
        assertEquals(backups, listBackups());
    }

    @Test
    public void inPlaceWriteIsRestoredEvenIfTheClockIsBehindTheNewestBackup() throws IOException {
        Path path = tmpDir.resolve("users.json");
        // Written while the clock was set to the year 2100.
        Files.writeString(backupDir.resolve("4102444800000--users.json"),
                "{ \"a\": { \"class\": \"java.lang.String\", \"value\": \"old\" } }");
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                throw new FileSystemException(source.toString(), target.toString(), "Device or resource busy");
            }

            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (file.equals(path)) {
                    throw new IOException("No space left on device");
                }
                super.writeFile(file, data, sync);
            }
        };
        assertEquals("old", storage.get("a"));
        storage.put("a", "new");
        storage.flush();

        storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of());
        assertEquals("new", storage.get("a"));
    }

    @Test
    public void filesInTheBackupFolderThatAreNotBackupsAreLeftAlone() throws IOException {
        Path path = tmpDir.resolve("users.json");
        // A file that macOS leaves on network shares, one that someone copied there, and one whose number does not
        // fit in a long.
        Path appleDouble = Files.writeString(backupDir.resolve("._4102444800000--users.json"), "not a backup");
        Path copied = Files.writeString(backupDir.resolve("x--users.json"), "not a backup");
        Path tooLong = Files.writeString(backupDir.resolve("99999999999999999999--users.json"), "not a backup");
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 2, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of());
        for (int i = 0; i < 4; i++) {
            storage.put("a", "value " + i);
            storage.flush();
        }

        assertTrue(Files.readString(path).contains("value 3"));
        List<String> backups = listBackups().stream().filter(name -> name.matches("[0-9]{13}--users\\.json")).toList();
        assertEquals(2, backups.size());
        // The time in the name of the macOS file must not count as the newest backup.
        assertTrue(backups.stream().allMatch(name -> Long.parseLong(name.split("--")[0]) < 4102444800000L));
        assertEquals("not a backup", Files.readString(appleDouble));
        assertEquals("not a backup", Files.readString(copied));
        assertEquals("not a backup", Files.readString(tooLong));
        Files.writeString(path, "{");
        storage = new JsonStorage<>(path.toFile(), null, 2, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of());
        assertEquals("value 3", storage.get("a"));
    }

    @Test
    public void flushWritesThroughASymbolicLink() throws IOException {
        Path target = Files.createDirectory(tmpDir.resolve("real")).resolve("users.json");
        Files.writeString(target, "{}");
        Path link = tmpDir.resolve("users.json");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "Symbolic links cannot be created here");
        }
        JsonStorage<String> storage = new JsonStorage<>(link.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of());

        storage.put("a", "new");
        storage.flush();

        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.readString(target).contains("new"));
    }

    @Test
    public void flushKeepsOwnerGroupAndPermissionsOfTheFile() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path path = tmpFile.toPath();
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        assertEquals(newFilePermissions(), Files.getPosixFilePermissions(path));

        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rw-r-----");
        Files.setPosixFilePermissions(path, permissions);
        PosixFileAttributes before = Files.readAttributes(path, PosixFileAttributes.class);
        Object fileKey = fileKey(tmpFile);

        objectStorage.put("Another", new DummyObject());
        objectStorage.flush();

        PosixFileAttributes after = Files.readAttributes(path, PosixFileAttributes.class);
        assertNotEquals(fileKey, fileKey(tmpFile));
        assertEquals(permissions, after.permissions());
        assertEquals(before.owner(), after.owner());
        assertEquals(before.group(), after.group());
    }

    @Test
    public void newFileHasThePermissionsOfTheFileBeforeTheDataIsWritten() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path path = tmpDir.resolve("users.json");
        List<Set<PosixFilePermission>> seen = new ArrayList<>();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (isTempFile(file)) {
                    seen.add(Files.getPosixFilePermissions(file));
                }
                super.writeFile(file, data, sync);
            }
        };
        storage.put("a", "old");
        storage.flush();
        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rwx------");
        Files.setPosixFilePermissions(path, permissions);

        storage.put("b", "new");
        storage.flush();

        assertEquals(permissions, seen.getLast());
    }

    @Test
    public void newFilesGiveOtherUsersNoPermissions() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path path = tmpDir.resolve("users.json");
        List<Set<PosixFilePermission>> seen = new ArrayList<>();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                seen.add(Files.getPosixFilePermissions(file));
                super.writeFile(file, data, sync);
            }
        };

        storage.put("a", "new");
        storage.flush();

        Set<PosixFilePermission> expected = newFilePermissions();
        // the new file that is moved over the database file, and the backup
        assertEquals(List.of(expected, expected), seen);
        assertEquals(expected, Files.getPosixFilePermissions(path));
        assertEquals(expected, Files.getPosixFilePermissions(backupDir.resolve(listBackups().getFirst())));
    }

    @Test
    public void removingThePermissionsOfOtherUsersKeepsSetgidAndStickyBits() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("unix"));
        Path folder = Files.createDirectory(tmpDir.resolve("shared"));
        Files.setAttribute(folder, "unix:mode", 03775);
        assumeTrue(((int) Files.getAttribute(folder, "unix:mode") & 07777) == 03775,
                "The setgid and sticky bits cannot be set here");

        JsonStorage.removePermissionsOfOthers(folder);

        assertEquals(03770, (int) Files.getAttribute(folder, "unix:mode") & 07777);
    }

    @Test
    public void flushRemovesThePermissionsOfOtherUsersFromTheFile() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path path = tmpDir.resolve("users.json");
        List<Set<PosixFilePermission>> seen = new ArrayList<>();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                seen.add(Files.getPosixFilePermissions(file));
                super.writeFile(file, data, sync);
            }
        };
        storage.put("a", "old");
        storage.flush();
        // as an earlier version left it with the umask 002
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-rw-r--"));
        seen.clear();

        storage.put("b", "new");
        storage.flush();

        assertEquals(PosixFilePermissions.fromString("rw-rw----"), Files.getPosixFilePermissions(path));
        assertEquals(List.of(PosixFilePermissions.fromString("rw-rw----"), newFilePermissions()), seen);
    }

    @Test
    public void writingInPlaceGivesOtherUsersNoPermissions() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path path = tmpDir.resolve("users.json");
        List<Set<PosixFilePermission>> seen = new ArrayList<>();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                throw new FileSystemException(source.toString(), target.toString(), "Device or resource busy");
            }

            @Override
            void writeFile(Path file, byte[] data, boolean sync) throws IOException {
                if (file.equals(path) && Files.exists(file)) {
                    seen.add(Files.getPosixFilePermissions(file));
                }
                super.writeFile(file, data, sync);
            }
        };

        // the file does not exist yet
        storage.put("a", "old");
        storage.flush();
        assertEquals(newFilePermissions(), Files.getPosixFilePermissions(path));

        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-rw-r--"));
        storage.put("b", "new");
        storage.flush();

        assertEquals(PosixFilePermissions.fromString("rw-rw----"), Files.getPosixFilePermissions(path));
        assertEquals(List.of(newFilePermissions(), PosixFilePermissions.fromString("rw-rw----")), seen);
        assertEquals("new",
                new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of()).get("b"));
    }

    @Test
    public void fileCreatedThroughASymbolicLinkGivesOtherUsersNoPermissions() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path target = Files.createDirectory(tmpDir.resolve("real")).resolve("users.json");
        Path link = tmpDir.resolve("users.json");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "Symbolic links cannot be created here");
        }
        JsonStorage<String> storage = new JsonStorage<>(link.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of());

        storage.put("a", "new");
        storage.flush();

        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.readString(target).contains("new"));
        assertEquals(newFilePermissions(), Files.getPosixFilePermissions(target));
    }

    @Test
    public void failedEncodingLeavesTheFileAndBackupsUnchanged() throws IOException {
        Path path = tmpDir.resolve("users.json");
        JsonStorage<Object> storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0,
                List.of());
        storage.put("DummyObject", new DummyObject());
        storage.flush();
        String content = Files.readString(path);
        List<String> backups = listBackups();

        FailingNumber failingNumber = new FailingNumber();
        storage.put("Failing", new NumberHolder(failingNumber));
        assertThrows(OutOfMemoryError.class, storage::flush);

        assertEquals(content, Files.readString(path));
        assertEquals(backups, listBackups());
        assertNoTempFiles();

        failingNumber.failing = false;
        storage.flush();
    }

    @ParameterizedTest
    @ValueSource(strings = { "", " \n", "null", "{\n  \"DummyObject\": {" })
    public void unreadableFileWithUnreadableBackupsIsNotOpened(String content) throws IOException {
        Path path = tmpDir.resolve("users.json");
        Files.writeString(path, content);
        for (int i = 1; i <= 5; i++) {
            Files.createFile(backupDir.resolve(i + "--users.json"));
        }

        assertThrows(IllegalStateException.class,
                () -> new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0, List.of()));

        assertEquals(content, Files.readString(path));
        try (Stream<Path> backups = Files.list(backupDir)) {
            assertTrue(backups.allMatch(backup -> backup.toFile().length() == 0));
        }
    }

    @Test
    public void unreadableFileIsRestoredFromNewestReadableBackup() throws IOException {
        Path path = tmpDir.resolve("users.json");
        JsonStorage<DummyObject> storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0,
                List.of());
        storage.put("Old", new DummyObject());
        storage.flush();
        String content = Files.readString(path);
        Files.writeString(path, content.substring(0, content.length() / 2));
        Files.createFile(backupDir.resolve("4102444800000--users.json"));

        storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0, List.of());
        assertNotNull(storage.get("Old"));
        storage.put("New", new DummyObject());
        storage.flush();

        storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0, List.of());
        assertNotNull(storage.get("Old"));
        assertNotNull(storage.get("New"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{ \"admin\": { \"password\": \"secret-value\" } }",
            "{ \"k\": { \"class\": null, \"value\": \"secret-value\" } }", "[ \"secret-value\" ]" })
    public void fileOfTheWrongShapeIsRestoredFromBackupWithoutLoggingItsContent(String content) throws IOException {
        Path path = tmpDir.resolve("users.json");
        JsonStorage<DummyObject> storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0,
                List.of());
        storage.put("Old", new DummyObject());
        storage.flush();
        Files.writeString(path, content);

        ListAppender<ILoggingEvent> log = captureLog();
        try {
            storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 5, 0, 0, List.of());
        } finally {
            stopCapturingLog(log);
        }

        assertNotNull(storage.get("Old"));
        assertTrue(log.list.stream()
                .anyMatch(event -> event.getFormattedMessage().startsWith("Error reading JsonDB from")));
        assertTrue(log.list.stream().noneMatch(event -> event.getFormattedMessage().contains("secret-value")));
        Gson gson = new GsonBuilder().registerTypeHierarchyAdapter(Map.class, new StorageEntryMapDeserializer())
                .create();
        RuntimeException e = assertThrows(RuntimeException.class, () -> gson.fromJson(content, Map.class));
        assertFalse(String.valueOf(e.getMessage()).contains("secret-value"));
    }

    @Test
    public void valueOfTheWrongTypeIsNotLoggedWithItsContent() throws IOException {
        Path path = tmpDir.resolve("users.json");
        Files.writeString(path, "{ \"k\": { \"class\": \"" + DummyObject.class.getName()
                + "\", \"value\": { \"innerSetWithComparableElements\": [ \"secret-value\" ] } } }");
        JsonStorage<DummyObject> storage = new JsonStorage<>(path.toFile(), this.getClass().getClassLoader(), 0,
                NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of());

        ListAppender<ILoggingEvent> log = captureLog();
        try {
            assertNull(storage.get("k"));
        } finally {
            stopCapturingLog(log);
        }

        assertTrue(log.list.stream().anyMatch(event -> event.getFormattedMessage().startsWith("Couldn't deserialize")));
        assertTrue(log.list.stream().noneMatch(event -> event.getFormattedMessage().contains("secret-value")));
    }

    @Test
    public void leftoverTempFilesAreDeletedOnOpen() throws IOException {
        Path leftover = Files.writeString(tmpDir.resolve("users.json.3fa9c1d2e4b5a6f7.tmp"), "{}");
        Path otherStorage = Files.writeString(tmpDir.resolve("users.json.other.json.3fa9c1d2e4b5a6f7.tmp"), "{}");

        new JsonStorage<>(tmpDir.resolve("users.json").toFile(), this.getClass().getClassLoader(), 5, 0, 0, List.of());

        assertFalse(Files.exists(leftover));
        assertTrue(Files.exists(otherStorage));
    }

    @Test
    public void backupsAreWrittenWithoutReplacingAFile() throws IOException {
        List<Path> replaced = new ArrayList<>();
        JsonStorage<DummyObject> storage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 5, 0, 0,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                replaced.add(target);
                super.replaceFile(source, target);
            }
        };

        storage.put("DummyObject", new DummyObject());
        storage.flush();

        assertEquals(List.of(tmpFile.toPath()), replaced);
        assertEquals(1, listBackups().size());
        assertNoTempFiles();
    }

    @Test
    public void backupDoesNotOverwriteABackupWithTheSameName() throws IOException {
        Path path = tmpDir.resolve("users.json");
        List<Path> taken = new ArrayList<>();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void createFile(Path file) throws IOException {
                // Another save took this name first.
                if (backupDir.equals(file.getParent()) && taken.isEmpty()) {
                    taken.add(Files.writeString(file, "taken"));
                }
                super.createFile(file);
            }
        };
        storage.put("a", "new");
        storage.flush();

        assertEquals(1, taken.size());
        assertEquals("taken", Files.readString(taken.getFirst()));
        List<String> backups = listBackups();
        assertEquals(2, backups.size());
        assertTrue(Files.readString(backupDir.resolve(backups.get(1))).contains("new"));
    }

    @Test
    public void openingAStoreWaitsForTheSaveOfAnotherStoreOfTheSameFile() throws Exception {
        Path path = tmpDir.resolve("users.json");
        CountDownLatch moving = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<IOException> moveErrors = new CopyOnWriteArrayList<>();
        JsonStorage<String> storage = new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH,
                List.of()) {
            @Override
            void replaceFile(Path source, Path target) throws IOException {
                moving.countDown();
                try {
                    release.await(DFL_TIMEOUT, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                try {
                    super.replaceFile(source, target);
                } catch (IOException e) {
                    moveErrors.add(e);
                    throw e;
                }
            }
        };
        storage.put("a", "new");
        Thread save = new Thread(storage::flush);
        save.setDaemon(true);
        Thread open = new Thread(
                () -> new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of()));
        open.setDaemon(true);
        try {
            save.start();
            assertTrue(moving.await(DFL_TIMEOUT, TimeUnit.MILLISECONDS));
            open.start();
            // Without the shared lock, the new store deletes the file that is about to be moved and finishes.
            waitForAssert(() -> assertTrue(
                    open.getState() == Thread.State.BLOCKED || open.getState() == Thread.State.TERMINATED));
        } finally {
            release.countDown();
        }
        save.join(DFL_TIMEOUT);
        open.join(DFL_TIMEOUT);

        assertFalse(save.isAlive());
        assertFalse(open.isAlive());
        assertEquals(List.of(), moveErrors);
        assertNoTempFiles();
        assertEquals("new",
                new JsonStorage<>(path.toFile(), null, 5, NO_AUTO_FLUSH, NO_AUTO_FLUSH, List.of()).get("a"));
    }

    @Test
    public void numbersTooLargeForADoubleAreLoadedAsStored() throws IOException {
        BigDecimal huge = new BigDecimal("1E400");
        BigDecimal hugeInteger = new BigDecimal(BigInteger.TEN.pow(400));
        DummyObject dummyObject = new DummyObject();
        dummyObject.innerMapWithComparableKeys.put(100, huge);
        dummyObject.innerMapWithComparableKeys.put(101, huge.negate());
        dummyObject.innerMapWithComparableKeys.put(102, BigInteger.TEN.pow(400));
        dummyObject.innerMapWithComparableKeys.put(103, 2.5);
        objectStorage.put("DummyObject", dummyObject);

        DummyObject dummy = objectStorage.get("DummyObject");
        assertNotNull(dummy);
        assertEquals(huge, dummy.innerMapWithComparableKeys.get(100));
        assertEquals(huge.negate(), dummy.innerMapWithComparableKeys.get(101));
        assertEquals(hugeInteger, dummy.innerMapWithComparableKeys.get(102));

        persistAndReadAgain();
        dummy = objectStorage.get("DummyObject");
        assertNotNull(dummy);
        assertEquals(huge, dummy.innerMapWithComparableKeys.get(100));
        assertEquals(huge.negate(), dummy.innerMapWithComparableKeys.get(101));
        assertEquals(hugeInteger, dummy.innerMapWithComparableKeys.get(102));
        // numbers that fit into a double are still read as Double
        assertEquals(1.0, dummy.innerMapWithComparableKeys.get(3));
        assertEquals(2.5, dummy.innerMapWithComparableKeys.get(103));

        objectStorage.put("DummyObject", dummy);
        persistAndReadAgain();
        dummy = objectStorage.get("DummyObject");
        assertNotNull(dummy);
        assertEquals(huge, dummy.innerMapWithComparableKeys.get(100));
        assertEquals(hugeInteger, dummy.innerMapWithComparableKeys.get(102));
        assertTrue(Files.readString(tmpFile.toPath()).contains("1E+400"));
    }

    @Test
    public void listWithNumberTooLargeForADoubleIsAValidConfiguration() {
        DummyObject dummyObject = new DummyObject();
        dummyObject.innerMapWithComparableKeys.put(100, List.of(BigInteger.TEN.pow(400), BigInteger.TEN.pow(30)));
        objectStorage.put("DummyObject", dummyObject);
        persistAndReadAgain();
        DummyObject dummy = objectStorage.get("DummyObject");
        assertNotNull(dummy);

        Configuration configuration = new Configuration(
                Map.of("command", Objects.requireNonNull(dummy.innerMapWithComparableKeys.get(100))));

        List<?> command = assertInstanceOf(List.class, configuration.get("command"));
        assertEquals(0, new BigDecimal(BigInteger.TEN.pow(400))
                .compareTo(assertInstanceOf(BigDecimal.class, command.getFirst())));
        assertEquals(0,
                new BigDecimal(BigInteger.TEN.pow(30)).compareTo(assertInstanceOf(BigDecimal.class, command.get(1))));
    }

    @Test
    public void deeplyNestedValueIsLoadedFromDisk() {
        // deeper than the default nesting limit of Gson's JsonReader, which is 255
        int depth = 300;
        Object nested = "leaf";
        for (int i = 0; i < depth; i++) {
            nested = List.of(nested);
        }
        DummyObject dummyObject = new DummyObject();
        dummyObject.innerMapWithComparableKeys.put(100, nested);

        objectStorage.put("DummyObject", dummyObject);
        persistAndReadAgain();
        DummyObject dummy = objectStorage.get("DummyObject");

        assertNotNull(dummy);
        Object loaded = dummy.innerMapWithComparableKeys.get(100);
        for (int i = 0; i < depth; i++) {
            loaded = assertInstanceOf(List.class, loaded).getFirst();
        }
        assertEquals("leaf", loaded);
    }

    @Test
    public void fileWithTrailingContentIsNotOpened() throws IOException {
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        Files.writeString(tmpFile.toPath(), "\n{}", StandardOpenOption.APPEND);

        assertThrows(IllegalStateException.class,
                () -> new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of()));
    }

    private static Object fileKey(File file) throws IOException {
        Object fileKey = Files.readAttributes(file.toPath(), BasicFileAttributes.class).fileKey();
        assumeTrue(fileKey != null, "The file system does not identify files");
        return Objects.requireNonNull(fileKey);
    }

    private List<String> listBackups() throws IOException {
        try (Stream<Path> backups = Files.list(backupDir)) {
            return backups.map(backup -> String.valueOf(backup.getFileName())).sorted().toList();
        }
    }

    private static ListAppender<ILoggingEvent> captureLog() {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(JsonStorage.class).addAppender(appender);
        return appender;
    }

    private static void stopCapturingLog(ListAppender<ILoggingEvent> appender) {
        ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(JsonStorage.class).detachAppender(appender);
    }

    private static boolean isTempFile(Path path) {
        return String.valueOf(path.getFileName()).endsWith(".tmp");
    }

    private void assertNoTempFiles() throws IOException {
        try (Stream<Path> files = Files.walk(tmpDir)) {
            assertEquals(List.of(), files.filter(file -> file.toString().endsWith(".tmp")).toList());
        }
    }

    /**
     * Returns the permissions that the umask gives a new file, without those of other users.
     */
    private Set<PosixFilePermission> newFilePermissions() throws IOException {
        Path probe = Files.createFile(tmpDir.resolve("umask-probe"));
        Set<PosixFilePermission> permissions = new HashSet<>(Files.getPosixFilePermissions(probe));
        Files.delete(probe);
        permissions.removeAll(Set.of(PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE,
                PosixFilePermission.OTHERS_EXECUTE));
        return permissions;
    }

    @Test
    public void changedBackupLimitAppliesToTheNextWrite() {
        // the storage from setUp keeps no backups, so the one written with each flush is deleted right away
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        assertEquals(0, backupFileCount());

        objectStorage.updateConfiguration(5, 0, 0);
        objectStorage.put("DummyObject", new DummyObject());
        objectStorage.flush();
        assertEquals(1, backupFileCount());
    }

    private int backupFileCount() {
        File[] backups = new File(tmpFile.getParentFile(), "backup").listFiles();
        return backups == null ? 0 : backups.length;
    }

    @SuppressWarnings({ "null", "unchecked" })
    @Test
    public void testOrdering() throws IOException {
        Gson gson = new GsonBuilder().setDateFormat(DateTimeType.DATE_PATTERN_JSON_COMPAT).create();
        objectStorage.put("DummyObject", new DummyObject());
        {
            objectStorage.put("a", new DummyObject());
            objectStorage.put("b", new DummyObject());
            persistAndReadAgain();
        }
        String storageStringAB = Files.readString(tmpFile.toPath());

        {
            objectStorage.remove("a");
            objectStorage.remove("b");
            objectStorage.put("b", new DummyObject());
            objectStorage.put("a", new DummyObject());
            persistAndReadAgain();
        }
        String storageStringBA = Files.readString(tmpFile.toPath());
        assertEquals(gson.fromJson(storageStringAB, JsonObject.class),
                gson.fromJson(storageStringBA, JsonObject.class));

        {
            objectStorage = new JsonStorage<>(tmpFile, this.getClass().getClassLoader(), 0, 0, 0, List.of());
            objectStorage.flush();
        }
        String storageStringReserialized = Files.readString(tmpFile.toPath());
        assertEquals(gson.fromJson(storageStringAB, JsonObject.class),
                gson.fromJson(storageStringReserialized, JsonObject.class));

        // Parse json. Gson preserves json object key ordering when we parse only JsonObject
        JsonObject orderedMap = gson.fromJson(storageStringAB, JsonObject.class);
        // Assert ordering of top level keys (uppercase first in alphabetical order, then lowercase items in
        // alphabetical order)
        assertArrayEquals(new String[] { "DummyObject", "a", "b" }, orderedMap.keySet().toArray());
        // Ordering is ensured also for sub-keys of Configuration object
        assertArrayEquals(
                new String[] { "multiInt", "testBigDecimal", "testBoolean", "testDouble", "testFloat", "testInt",
                        "testLong", "testShort", "testString" },
                orderedMap.getAsJsonObject("DummyObject").getAsJsonObject("value").getAsJsonObject("configuration")
                        .getAsJsonObject("properties").keySet().toArray());
        // Set having non-comparable items remains unordered
        assertArrayEquals(
                new String[] { "http://www.example.com/key2", "http://www.example.com/key1",
                        "http://www.example.com/key3" },
                gson.fromJson(orderedMap.getAsJsonObject("DummyObject").getAsJsonObject("value")
                        .getAsJsonArray("innerSetWithNonComparableElements"), LinkedList.class).toArray());
        // ...while Set having all Comparable keys is ordered:
        assertArrayEquals(new Object[] { -5, 0, 3, 50 },
                ((LinkedList<Integer>) gson.fromJson(
                        orderedMap.getAsJsonObject("DummyObject").getAsJsonObject("value")
                                .getAsJsonArray("innerSetWithComparableElements"),
                        TypeToken.getParameterized(LinkedList.class, Integer.class).getType())).toArray());

        // Map having non-comparable items remains unordered
        assertArrayEquals(
                new String[] { "http://www.example.com/key2", "http://www.example.com/key1",
                        "http://www.example.com/key3" },
                gson.fromJson(orderedMap.getAsJsonObject("DummyObject").getAsJsonObject("value")
                        .getAsJsonObject("innerMapWithNonComparableKeys"), LinkedHashMap.class).keySet().toArray());
        // ...while Map with Comparable keys is ordered
        assertArrayEquals(new Integer[] { -5, 0, 3, 50 },
                ((LinkedHashMap<Integer, Object>) gson.fromJson(
                        orderedMap.getAsJsonObject("DummyObject").getAsJsonObject("value")
                                .getAsJsonObject("innerMapWithComparableKeys"),
                        TypeToken.getParameterized(LinkedHashMap.class, Integer.class, Object.class).getType()))
                        .keySet().toArray());
    }

    @Test
    @EnabledForJreRange(max = JRE.JAVA_19)
    public void testDateSerialization17() {
        // do NOT set format, setDateFormat(DateTimeType.DATE_PATTERN_JSON_COMPAT)!
        Gson gson = new GsonBuilder().create();

        // generate a Date instance for 1-Jan-1980 0:00, compensating local time zone
        ZonedDateTime zdt = ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, ZoneId.systemDefault());
        Date date = Date.from(Instant.ofEpochSecond(zdt.toEpochSecond()));
        // \u20af will encode to 3 bytes, 0xe280af
        assertEquals("\"Jan 1, 1980, 12:00:00 AM\"", gson.toJson(date));
    }

    // CLDR 42 introduced in Java 20 changes serialization of Date, adding a narrow non-breakable space
    @Test
    @EnabledForJreRange(min = JRE.JAVA_20)
    public void testDateSerialization21() {
        // do NOT set format, setDateFormat(DateTimeType.DATE_PATTERN_JSON_COMPAT)!
        Gson gson = new GsonBuilder().create();

        // generate a Date instance for 1-Jan-1980 0:00, compensating local time zone
        ZonedDateTime zdt = ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, ZoneId.systemDefault());
        Date date = Date.from(Instant.ofEpochSecond(zdt.toEpochSecond()));

        // \u20af will encode to 3 bytes, 0xe280af
        assertEquals("\"Jan 1, 1980, 12:00:00\u202fAM\"", gson.toJson(date));
    }

    // workaround, should work with Java 17 and 21
    @Test
    public void testDateSerialization() {
        Gson gson = new GsonBuilder().setDateFormat(DateTimeType.DATE_PATTERN_JSON_COMPAT).create();

        // generate a Date instance for 1-Jan-1980 0:00, compensating local time zone
        ZonedDateTime zdt = ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, ZoneId.systemDefault());
        Date date = Date.from(Instant.ofEpochSecond(zdt.toEpochSecond()));

        assertEquals("\"Jan 1, 1980, 12:00:00 AM\"", gson.toJson(date));
    }

    private static class DummyObject {

        // For the test here we use Linked variants of Map and Set which preserve the insertion order
        // In tests we verify that collections having Comparable items (keys) are ordered on serialization
        private final Map<URL, Object> innerMapWithNonComparableKeys = new LinkedHashMap<>();
        private final Map<Integer, Object> innerMapWithComparableKeys = new LinkedHashMap<>();
        private final Set<URL> innerSetWithNonComparableElements = new LinkedHashSet<>();
        private final Set<Integer> innerSetWithComparableElements = new LinkedHashSet<>();
        private final Configuration configuration = new Configuration();
        public List<InnerObject> channels = new ArrayList<>();

        public DummyObject() {
            configuration.put("testShort", Short.valueOf("12"));
            configuration.put("testInt", Integer.valueOf("12"));
            configuration.put("testLong", Long.valueOf("12"));
            configuration.put("testDouble", Double.valueOf("12.12"));
            configuration.put("testFloat", Float.valueOf("12.12"));
            configuration.put("testBigDecimal", new BigDecimal(12));
            configuration.put("testBoolean", true);
            configuration.put("testString", "hello world");
            configuration.put("multiInt", List.of(1, 2, 3));

            InnerObject inner = new InnerObject();
            inner.configuration.put("testChildLong", Long.valueOf("12"));
            channels.add(inner);
            innerMapWithComparableKeys.put(3, 1);
            innerMapWithComparableKeys.put(0, 2);
            innerMapWithComparableKeys.put(50, 3);
            innerMapWithComparableKeys.put(-5, 4);

            innerSetWithComparableElements.add(3);
            innerSetWithComparableElements.add(0);
            innerSetWithComparableElements.add(50);
            innerSetWithComparableElements.add(-5);

            innerMapWithNonComparableKeys.put(newURL("http://www.example.com/key2"), 1);
            innerMapWithNonComparableKeys.put(newURL("http://www.example.com/key1"), 2);
            innerMapWithNonComparableKeys.put(newURL("http://www.example.com/key3"), 3);

            innerSetWithNonComparableElements.add(newURL("http://www.example.com/key2"));
            innerSetWithNonComparableElements.add(newURL("http://www.example.com/key1"));
            innerSetWithNonComparableElements.add(newURL("http://www.example.com/key3"));
        }
    }

    private static URL newURL(String url) {
        try {
            return (new URI(url)).toURL();
        } catch (MalformedURLException | URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static class InnerObject {
        private final Configuration configuration = new Configuration();
    }

    private record NumberHolder(Number number) {
    }

    // Throws the error that encoding a very large storage can run into.
    private static class FailingNumber extends Number {
        private static final long serialVersionUID = 1L;

        private volatile boolean failing = true;

        @Override
        public int intValue() {
            return 1;
        }

        @Override
        public long longValue() {
            return 1;
        }

        @Override
        public float floatValue() {
            return 1;
        }

        @Override
        public double doubleValue() {
            return 1;
        }

        @Override
        public String toString() {
            if (failing) {
                throw new OutOfMemoryError("Simulated");
            }
            return "1";
        }
    }
}
