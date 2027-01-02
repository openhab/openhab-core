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
package org.openhab.core.io.rest.core.internal.backup;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.common.ThreadPoolManager;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Creates and manages backups of the configuration and user data folders. The archives have the layout of those created
 * by the backup scripts of the distribution, so that its restore scripts accept them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = BackupService.class)
public class BackupService {

    enum State {
        RUNNING,
        COMPLETED,
        FAILED
    }

    record Backup(String name, Instant created, long size, String version) {
    }

    record Job(State state, @Nullable String name, @Nullable String error, List<String> skippedFiles) {
    }

    private record Source(Path path, BasicFileAttributes attributes) {
    }

    private static final String BACKUPS_DIR_ENV = "OPENHAB_BACKUPS";
    private static final String DEFAULT_BACKUPS_FOLDER = "backups";
    private static final String PROPERTIES_ENTRY = "backup.properties";
    private static final String TEMP_FILE_PREFIX = ".openhab-backup-";
    private static final String TEMP_FILE_SUFFIX = ".part";
    private static final String ZIP_FILE_SYSTEM_TEMP_FILES = "zipfstmp*.tmp";
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yy_MM_dd-HH_mm_ss");

    private static final Set<String> EXCLUDED_USERDATA = Set.of("tmp", "cache", DEFAULT_BACKUPS_FOLDER, "piper", "vosk",
            "whisper");

    private final Logger logger = LoggerFactory.getLogger(BackupService.class);

    private final Path confFolder;
    private final Path userdataFolder;
    private final Path runtimeFolder;
    private final @Nullable String configuredBackupsFolder;
    private final String version;
    private final ExecutorService executor;

    private @Nullable Job job;
    private @Nullable Future<?> future;

    @Activate
    public BackupService() {
        this(Path.of(OpenHAB.getConfigFolder()), Path.of(OpenHAB.getUserDataFolder()),
                Path.of(OpenHAB.getRuntimeFolder()), System.getenv(BACKUPS_DIR_ENV), OpenHAB.getVersion(),
                ThreadPoolManager.getPool("backup"));
    }

    BackupService(Path confFolder, Path userdataFolder, Path runtimeFolder, @Nullable String configuredBackupsFolder,
            String version, ExecutorService executor) {
        this.confFolder = confFolder;
        this.userdataFolder = userdataFolder;
        this.runtimeFolder = runtimeFolder;
        this.configuredBackupsFolder = configuredBackupsFolder;
        this.version = version;
        this.executor = executor;
    }

    @Deactivate
    synchronized void deactivate() {
        Future<?> future = this.future;
        if (future != null) {
            future.cancel(true);
        }
    }

    /**
     * Starts creating a backup in the background.
     *
     * @return {@code false} if a backup is already being created
     */
    synchronized boolean start() {
        Job job = this.job;
        if (job != null && job.state() == State.RUNNING) {
            return false;
        }
        future = executor.submit(this::run);
        this.job = new Job(State.RUNNING, null, null, List.of());
        return true;
    }

    synchronized @Nullable Job getJob() {
        return job;
    }

    private void run() {
        Job result = null;
        try {
            result = create();
            logger.info("Created backup '{}'", result.name());
            if (!result.skippedFiles().isEmpty()) {
                logger.warn("Backup '{}' does not contain these unreadable files: {}", result.name(),
                        result.skippedFiles());
            }
        } catch (NoSuchFileException e) {
            result = failed("File not found: " + e.getMessage());
        } catch (IOException | RuntimeException e) {
            logger.debug("Backup failed", e);
            result = failed(Objects.requireNonNullElse(e.getMessage(), e.toString()));
        } finally {
            // An error, such as running out of memory, must not leave the job running forever.
            Job finishedJob = result != null ? result : failed("Unexpected error");
            synchronized (this) {
                job = finishedJob;
            }
        }
    }

    private Job failed(String error) {
        logger.warn("Failed to create a backup: {}", error);
        return new Job(State.FAILED, null, error, List.of());
    }

    /**
     * Returns the folder the backups are stored in, which is created if necessary.
     */
    Path getBackupsFolder() throws IOException {
        String configuredBackupsFolder = this.configuredBackupsFolder;
        if (configuredBackupsFolder != null && !configuredBackupsFolder.isBlank()) {
            // Package installations pass a folder below /usr/share/openhab by default, which openHAB cannot create.
            try {
                Path folder = Files.createDirectories(Path.of(configuredBackupsFolder)).toRealPath();
                // Backups directly in one of the folders that are backed up would become part of the next backup.
                if (Files.isWritable(folder) && !isSameFolder(folder, confFolder)
                        && !isSameFolder(folder, userdataFolder)) {
                    return folder;
                }
            } catch (IOException | InvalidPathException e) {
                logger.debug("Cannot use backup folder '{}': {}", configuredBackupsFolder, e.toString());
            }
        }
        return Files.createDirectories(userdataFolder.resolve(DEFAULT_BACKUPS_FOLDER)).toRealPath();
    }

    private static boolean isSameFolder(Path folder, Path other) throws IOException {
        // Existing backups have to stay available if the other folder is missing.
        return Files.exists(other) && Files.isSameFile(folder, other);
    }

    /**
     * Returns the available backups, newest first.
     */
    List<Backup> getBackups() throws IOException {
        List<Backup> backups = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(getBackupsFolder(), "*.zip")) {
            for (Path file : files) {
                if (Files.isSymbolicLink(file)) {
                    // A link such as latest.zip would list the same backup twice.
                    continue;
                }
                Backup backup = readBackup(file);
                if (backup != null) {
                    backups.add(backup);
                }
            }
        }
        backups.sort(Comparator.comparing(Backup::created).thenComparing(Backup::name).reversed());
        return backups;
    }

    /**
     * Returns the file of the backup with the given name.
     */
    Optional<Path> getBackupFile(String name) throws IOException {
        // Only names that are in the list are resolved, so that a name cannot point outside the backup folder.
        Path folder = getBackupsFolder();
        return getBackups().stream().map(Backup::name).filter(name::equals).findFirst().map(folder::resolve);
    }

    private @Nullable Backup readBackup(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry(PROPERTIES_ENTRY);
            if (entry == null) {
                return null;
            }
            Properties properties = new Properties();
            try (InputStream in = zip.getInputStream(entry)) {
                properties.load(in);
            }
            return new Backup(file.getFileName().toString(), Files.getLastModifiedTime(file).toInstant(),
                    Files.size(file), properties.getProperty("version", ""));
        } catch (IOException | IllegalArgumentException e) {
            logger.debug("Ignoring '{}', which is not a readable backup: {}", file, e.toString());
            return null;
        }
    }

    private Job create() throws IOException {
        Path folder = getBackupsFolder();
        deleteLeftovers(folder);

        SequencedMap<String, Source> sources = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        collect(confFolder, "conf/", folder, Set.of(), sources, skipped);
        collect(userdataFolder, "userdata/", folder, readSystemFiles(), sources, skipped);

        long required = sources.values().stream().mapToLong(source -> source.attributes().size()).sum();
        if (supportsPosix()) {
            // The zip file system writes a second copy of the archive when the permissions are added.
            required *= 2;
        }
        long usable = Files.getFileStore(folder).getUsableSpace();
        if (usable < required) {
            throw new IOException("Not enough free space in " + folder + ": up to " + (required >> 20)
                    + " MB required, " + (usable >> 20) + " MB available");
        }

        String timestamp = LocalDateTime.now(ZoneId.systemDefault()).format(TIMESTAMP_FORMAT);
        // The archive contains credentials. Temporary files can only be accessed by their owner.
        Path tempFile = Files.createTempFile(folder, TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX);
        try {
            writePermissions(tempFile, writeArchive(tempFile, timestamp, sources, skipped));
            checkNotInterrupted();
            Path archive = getUnusedFile(folder, "openhab-backup-" + timestamp);
            Files.move(tempFile, archive);
            return new Job(State.COMPLETED, archive.getFileName().toString(), null, List.copyOf(skipped));
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static Path getUnusedFile(Path folder, String baseName) {
        Path file = folder.resolve(baseName + ".zip");
        for (int i = 2; Files.exists(file); i++) {
            file = folder.resolve(baseName + "-" + i + ".zip");
        }
        return file;
    }

    private static void checkNotInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("Interrupted");
        }
    }

    private void deleteLeftovers(Path folder) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder,
                "{" + TEMP_FILE_PREFIX + "*" + TEMP_FILE_SUFFIX + "," + ZIP_FILE_SYSTEM_TEMP_FILES + "}")) {
            for (Path file : files) {
                Files.delete(file);
            }
        }
    }

    /**
     * Returns the files in the user data folder that belong to the installed version and must not be restored.
     */
    private Set<String> readSystemFiles() throws IOException {
        Set<String> systemFiles = new HashSet<>();
        try (BufferedReader reader = Files
                .newBufferedReader(runtimeFolder.resolve("bin").resolve("userdata_sysfiles.lst"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    systemFiles.add("userdata/etc/" + line.trim());
                }
            }
        }
        return systemFiles;
    }

    private void collect(Path root, String prefix, Path backupsFolder, Set<String> excludedEntries,
            Map<String, Source> sources, List<String> skipped) throws IOException {
        boolean userdata = root.equals(userdataFolder);
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {
                    private String entryName(Path path) {
                        return prefix + root.relativize(path).toString().replace('\\', '/');
                    }

                    private boolean isExcluded(Path path) {
                        if (excludedEntries.contains(entryName(path))) {
                            return true;
                        }
                        if (!root.equals(path.getParent())) {
                            return false;
                        }
                        String name = path.getFileName().toString();
                        // The restore scripts neither remove nor restore hidden files at the top level.
                        return name.startsWith(".") || (userdata && (EXCLUDED_USERDATA.contains(name)
                                || name.endsWith(".hprof") || name.startsWith("hs_err_pid")));
                    }

                    @Override
                    public FileVisitResult preVisitDirectory(@NonNullByDefault({}) Path dir,
                            @NonNullByDefault({}) BasicFileAttributes attrs) throws IOException {
                        if (dir.equals(root)) {
                            sources.put(prefix, new Source(dir, attrs));
                            return FileVisitResult.CONTINUE;
                        }
                        try {
                            if (isExcluded(dir) || dir.toRealPath().equals(backupsFolder)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        } catch (NoSuchFileException e) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        sources.put(entryName(dir) + "/", new Source(dir, attrs));
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(@NonNullByDefault({}) Path file,
                            @NonNullByDefault({}) BasicFileAttributes attrs) {
                        if (attrs.isRegularFile() && !isExcluded(file)) {
                            sources.put(entryName(file), new Source(file, attrs));
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(@NonNullByDefault({}) Path file,
                            @NonNullByDefault({}) IOException e) throws IOException {
                        if (file.equals(root)) {
                            throw e;
                        }
                        if (!(e instanceof NoSuchFileException) && !isExcluded(file)) {
                            skipped.add(entryName(file));
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
    }

    /**
     * Writes the archive and returns the permissions of the files and folders in it, in the order they were written.
     */
    private SequencedMap<String, Set<PosixFilePermission>> writeArchive(Path archive, String timestamp,
            Map<String, Source> sources, List<String> skipped) throws IOException {
        SequencedMap<String, Set<PosixFilePermission>> written = new LinkedHashMap<>();
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(archive)))) {
            zip.putNextEntry(new ZipEntry(PROPERTIES_ENTRY));
            zip.write(createProperties(timestamp).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            byte[] buffer = new byte[64 * 1024];
            for (Entry<String, Source> source : sources.entrySet()) {
                checkNotInterrupted();
                String name = source.getKey();
                Set<PosixFilePermission> permissions = Set.of();
                try {
                    // They are read before the content, as the file may be deleted at any time.
                    if (supportsPosix()) {
                        permissions = Files.getPosixFilePermissions(source.getValue().path());
                    }
                } catch (NoSuchFileException e) {
                    continue;
                } catch (IOException e) {
                    skipped.add(name);
                    continue;
                }
                if (writeEntry(zip, name, source.getValue(), buffer, skipped)) {
                    written.put(name, permissions);
                }
            }
        }
        return written;
    }

    private boolean writeEntry(ZipOutputStream zip, String name, Source source, byte[] buffer, List<String> skipped)
            throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setLastModifiedTime(source.attributes().lastModifiedTime());
        if (source.attributes().isDirectory()) {
            zip.putNextEntry(entry);
            zip.closeEntry();
            return true;
        }

        InputStream in;
        int length;
        try {
            in = Files.newInputStream(source.path());
        } catch (NoSuchFileException e) {
            // deleted since the files have been collected
            return false;
        } catch (IOException e) {
            skipped.add(name);
            return false;
        }
        try (in) {
            try {
                length = in.read(buffer);
            } catch (IOException e) {
                // On Windows, a file that is locked can be opened, but not read.
                skipped.add(name);
                return false;
            }
            zip.putNextEntry(entry);
            while (length > 0) {
                checkNotInterrupted();
                zip.write(buffer, 0, length);
                try {
                    length = in.read(buffer);
                } catch (IOException e) {
                    throw new IOException("Failed to read " + source.path() + ": " + e.getMessage(), e);
                }
            }
            zip.closeEntry();
        }
        return true;
    }

    private String createProperties(String timestamp) throws IOException {
        String user = "openhab";
        String group = "openhab";
        if (supportsPosix()) {
            PosixFileAttributes attributes = Files.readAttributes(userdataFolder, PosixFileAttributes.class);
            user = attributes.owner().getName();
            group = attributes.group().getName();
        }
        return "version=" + version + "\ntimestamp=" + timestamp + "\nuser=" + user + "\ngroup=" + group + "\n";
    }

    /**
     * Adds the file permissions, which {@link ZipOutputStream} cannot store. Without them, scripts would not be
     * executable and private files would be accessible by other users after a restore.
     */
    private void writePermissions(Path archive, SequencedMap<String, Set<PosixFilePermission>> permissions)
            throws IOException {
        if (!supportsPosix()) {
            return;
        }
        try (FileSystem zip = FileSystems.newFileSystem(archive, Map.of("enablePosixFileAttributes", true))) {
            // The zip file system fails to update an entry after its parent folder, so parents have to come last.
            for (Entry<String, Set<PosixFilePermission>> entry : permissions.reversed().entrySet()) {
                Files.setPosixFilePermissions(zip.getPath(entry.getKey()), entry.getValue());
            }
        }
    }

    private boolean supportsPosix() {
        return userdataFolder.getFileSystem().supportedFileAttributeViews().contains("posix");
    }
}
