/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Local recovery journal; power-loss durability requires directory-sync support and a durable volume. */
public final class ExecutionFinalizationJournal {
    private static final Logger log = LoggerFactory.getLogger(ExecutionFinalizationJournal.class);
    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE);
    private static final Set<PosixFilePermission> FILE_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private final Path directory;
    private final DirectorySync directorySync;
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private int entryCount;

    @FunctionalInterface
    interface DirectorySync {
        void force(Path path) throws IOException;
    }

    public ExecutionFinalizationJournal(Path directory) {
        this(directory, platformDirectorySync());
    }

    ExecutionFinalizationJournal(Path directory, DirectorySync directorySync) {
        this.directory = directory.toAbsolutePath().normalize();
        this.directorySync = Objects.requireNonNull(directorySync, "directorySync");
        try {
            createDirectories(this.directory);
            if (Files.isSymbolicLink(this.directory)) {
                throw new IllegalStateException("Finalization journal must not be a symbolic link");
            }
            restrictPermissions(this.directory, DIRECTORY_PERMISSIONS);
            directorySync.force(this.directory);
            reconcileSize();
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to open finalization journal", exception);
        }
    }

    public synchronized void save(ExecutionFinalizationCommand command) {
        Path temporary = null;
        try {
            byte[] data = mapper.writeValueAsBytes(command);
            temporary = Files.createTempFile(directory, "finalization-", ".tmp");
            restrictPermissions(temporary, FILE_PERMISSIONS);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Path destination = pathFor(command.traceId());
            boolean replacing = Files.exists(destination, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            Files.move(temporary, destination,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!replacing) {
                entryCount++;
            }
            directorySync.force(directory);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to save finalization " + command.traceId(), exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    log.warn("Unable to remove temporary finalization journal file {}", temporary,
                            exception);
                }
            }
        }
    }

    synchronized boolean save(ExecutionFinalizationCommand command, int maxFiles) {
        if (!Files.exists(pathFor(command.traceId())) && size() >= maxFiles) {
            return false;
        }
        save(command);
        return true;
    }

    synchronized int size() {
        return entryCount;
    }

    private void reconcileSize() {
        int count = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.json")) {
            for (Path ignored : entries) {
                count++;
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to count finalization journal entries", exception);
        }
        entryCount = count;
    }

    public synchronized List<ExecutionFinalizationCommand> load() {
        return load(Integer.MAX_VALUE, Set.of());
    }

    synchronized List<ExecutionFinalizationCommand> load(int limit, Set<String> excludedTraceIds) {
        List<ExecutionFinalizationCommand> commands = new ArrayList<>();
        if (limit <= 0) {
            return commands;
        }
        // Recovery already runs off the admission path. Reconcile external changes here;
        // reserve()/save(maxFiles) must only read the cached count.
        reconcileSize();
        Set<Path> excludedPaths = new java.util.HashSet<>();
        for (String traceId : excludedTraceIds) {
            excludedPaths.add(pathFor(traceId));
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.json")) {
            for (Path entry : entries) {
                if (excludedPaths.contains(entry)) {
                    continue;
                }
                if (Files.isSymbolicLink(entry)) {
                    quarantine(entry, new IOException("Symbolic link in finalization journal"));
                    continue;
                }
                try {
                    byte[] data = Files.readAllBytes(entry);
                    ExecutionFinalizationCommand command = mapper.readValue(
                            data, ExecutionFinalizationCommand.class);
                    if (command == null || !entry.equals(pathFor(command.traceId()))) {
                        throw new IOException("Unexpected finalization journal entry name");
                    }
                    commands.add(command);
                    if (commands.size() == limit) {
                        break;
                    }
                } catch (IOException | RuntimeException exception) {
                    quarantine(entry, exception);
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to restore finalization journal", exception);
        }
        return commands;
    }

    private void quarantine(Path entry, Exception failure) {
        Path quarantine = directory.resolve("quarantine");
        try {
            createDirectories(quarantine);
            if (Files.isSymbolicLink(quarantine)) {
                throw new IOException("Finalization quarantine must not be a symbolic link");
            }
            restrictPermissions(quarantine, DIRECTORY_PERMISSIONS);
            Path destination = quarantine.resolve(entry.getFileName() + "."
                    + UUID.randomUUID() + ".corrupt");
            Files.move(entry, destination);
            entryCount--;
            directorySync.force(quarantine);
            directorySync.force(directory);
            log.error("Corrupt finalization journal entry quarantined source={} destination={} cause={}; manual review required",
                    entry, destination, failure.getClass().getSimpleName());
        } catch (IOException | RuntimeException exception) {
            log.error("Unable to quarantine corrupt finalization journal entry source={} cause={}; manual review required",
                    entry, exception.getClass().getSimpleName());
        }
    }

    public synchronized void remove(ExecutionFinalizationCommand command) {
        Path entry = pathFor(command.traceId());
        try {
            if (Files.exists(entry) && command.equals(mapper.readValue(
                    Files.readAllBytes(entry), ExecutionFinalizationCommand.class))) {
                Files.delete(entry);
                entryCount--;
            }
            // Also retry a directory sync if an earlier deletion succeeded but its sync failed.
            directorySync.force(directory);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to clear finalization " + command.traceId(), exception);
        }
    }

    /** Preserve an expired result after its final database write attempt failed. */
    synchronized void quarantineExpired(ExecutionFinalizationCommand command) {
        Path entry = pathFor(command.traceId());
        try {
            // A newer result for the same trace must remain eligible for recovery.
            if (!Files.exists(entry) || !command.equals(mapper.readValue(
                    Files.readAllBytes(entry), ExecutionFinalizationCommand.class))) {
                // A previous move may have succeeded before directory fsync failed.
                Path quarantine = directory.resolve("quarantine");
                if (Files.isDirectory(quarantine, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    directorySync.force(quarantine);
                }
                directorySync.force(directory);
                return;
            }
            Path quarantine = directory.resolve("quarantine");
            createDirectories(quarantine);
            if (Files.isSymbolicLink(quarantine)) {
                throw new IOException("Finalization quarantine must not be a symbolic link");
            }
            restrictPermissions(quarantine, DIRECTORY_PERMISSIONS);
            Path destination = quarantine.resolve(entry.getFileName() + "."
                    + UUID.randomUUID() + ".expired");
            Files.move(entry, destination, StandardCopyOption.ATOMIC_MOVE);
            entryCount--;
            directorySync.force(quarantine);
            directorySync.force(directory);
            log.error("Expired finalization journal entry quarantined traceId={} destination={}; manual recovery required",
                    command.traceId(), destination);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to quarantine finalization " + command.traceId(), exception);
        }
    }

    private Path pathFor(String traceId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    traceId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return directory.resolve(HexFormat.of().formatHex(digest) + ".json");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void createDirectories(Path path) throws IOException {
        Path parent = path.getParent();
        if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (parent != null) {
                createDirectories(parent);
            }
            Files.createDirectory(path);
            restrictPermissions(path, DIRECTORY_PERMISSIONS);
        }
        // Retry this even when mkdir previously succeeded but syncing its parent failed.
        if (parent != null) {
            directorySync.force(parent);
        }
    }

    private static DirectorySync platformDirectorySync() {
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            log.warn("Finalization journal directory fsync is unavailable on Windows; "
                    + "only process-restart recovery is supported, not power-loss durability");
            return path -> { };
        }
        return path -> {
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                channel.force(true);
            }
        };
    }

    private static void restrictPermissions(Path path, Set<PosixFilePermission> permissions)
            throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(path, permissions);
        }
    }
}
