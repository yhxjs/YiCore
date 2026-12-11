/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionFinalizationJournalTest {
    @TempDir Path directory;

    @Test
    void sizeUsesCachedInventoryUntilRecoveryReconcilesExternalChanges() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(directory);
        journal.save(command("one"));
        Files.writeString(directory.resolve("external.json"), "invalid");
        assertEquals(1, journal.size(), "admission must not enumerate the directory");
        assertEquals(1, journal.load().size());
        assertEquals(1, journal.size(), "quarantine must release the external entry's capacity");
    }

    @Test
    void restartRebuildsInventoryAndReplacementDoesNotConsumeAnotherSlot() {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(directory);
        journal.save(command("one"));
        journal = new ExecutionFinalizationJournal(directory);
        assertEquals(1, journal.size());
        assertTrue(journal.save(command("one"), 1));
        assertFalse(journal.save(command("two"), 1));
        journal.remove(command("one"));
        assertEquals(0, journal.size());
        assertTrue(journal.save(command("two"), 1));
        journal.quarantineExpired(command("two"));
        assertEquals(0, journal.size());
    }

    @Test
    void saveSyncsTheDirectoryAfterPublishingTheFile() {
        AtomicBoolean saving = new AtomicBoolean();
        AtomicInteger calls = new AtomicInteger();
        var journal = new ExecutionFinalizationJournal(directory, path -> {
            if (saving.get()) {
                calls.incrementAndGet();
                try (var entries = Files.list(path)) {
                    assertTrue(entries.anyMatch(entry -> entry.toString().endsWith(".json")));
                }
            }
        });
        saving.set(true);
        journal.save(command("one"));
        assertEquals(1, calls.get());
    }

    @Test
    void failedSaveSyncIsReportedAndRetryDoesNotDoubleCount() {
        AtomicBoolean fail = new AtomicBoolean();
        var journal = new ExecutionFinalizationJournal(directory, path -> {
            if (fail.get()) throw new IOException("injected directory sync failure");
        });
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> journal.save(command("one")));
        assertEquals(1, journal.size());
        fail.set(false);
        assertTrue(journal.save(command("one"), 1));
        assertEquals(1, journal.size());
    }

    @Test
    void failedDeleteSyncIsRetriedEvenWhenFileIsAlreadyGone() {
        AtomicBoolean fail = new AtomicBoolean();
        List<Path> synced = new ArrayList<>();
        var journal = new ExecutionFinalizationJournal(directory, path -> {
            synced.add(path);
            if (fail.get()) throw new IOException("injected directory sync failure");
        });
        journal.save(command("one"));
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> journal.remove(command("one")));
        assertEquals(0, journal.size());
        synced.clear();
        fail.set(false);
        journal.remove(command("one"));
        assertEquals(List.of(directory.toAbsolutePath()), synced);
    }

    @Test
    void quarantineSyncsBothDirectoriesAfterMovingTheEntry() {
        List<Path> synced = new ArrayList<>();
        var journal = new ExecutionFinalizationJournal(directory, synced::add);
        journal.save(command("one"));
        synced.clear();
        journal.quarantineExpired(command("one"));
        assertTrue(synced.contains(directory.resolve("quarantine")));
        assertEquals(directory, synced.getLast());
        assertEquals(0, journal.size());
    }

    @Test
    void retriesBothDirectorySyncsAfterQuarantineMoveAlreadySucceeded() throws Exception {
        AtomicBoolean fail = new AtomicBoolean();
        List<Path> synced = new ArrayList<>();
        var journal = new ExecutionFinalizationJournal(directory, path -> {
            synced.add(path);
            if (fail.get() && path.equals(directory.resolve("quarantine"))) {
                throw new IOException("injected sync failure");
            }
        });
        journal.save(command("one"));
        // Create the target first so the failure occurs after the move, not at mkdir.
        Files.createDirectory(directory.resolve("quarantine"));
        fail.set(true);
        assertThrows(IllegalStateException.class, () -> journal.quarantineExpired(command("one")));
        assertEquals(0, journal.size());
        synced.clear();
        fail.set(false);
        journal.quarantineExpired(command("one"));
        assertEquals(List.of(directory.resolve("quarantine"), directory), synced);
    }

    @Test
    void retryingConstructionSyncsTheParentOfAnAlreadyCreatedDirectory() throws Exception {
        Path nested = directory.resolve("new-journal");
        assertThrows(IllegalStateException.class, () -> new ExecutionFinalizationJournal(nested, path -> {
            if (path.equals(directory)) throw new IOException("parent sync failed after mkdir");
        }));
        assertTrue(Files.isDirectory(nested));
        List<Path> synced = new ArrayList<>();
        var journal = new ExecutionFinalizationJournal(nested, synced::add);
        assertTrue(synced.contains(directory), "retry must persist the directory's parent link");
        journal.save(command("one"));
        assertEquals(1, journal.size());
    }

    @Test
    void trailingJsonIsQuarantinedWithAllOriginalBytesPreserved() throws Exception {
        var journal = new ExecutionFinalizationJournal(directory);
        journal.save(command("one"));
        Path entry;
        try (var files = Files.list(directory)) {
            entry = files.filter(path -> path.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        String malformed = Files.readString(entry) + " {}";
        Files.writeString(entry, malformed);

        assertTrue(journal.load().isEmpty());

        assertFalse(Files.exists(entry));
        assertEquals(0, journal.size());
        try (var quarantined = Files.list(directory.resolve("quarantine"))) {
            var files = quarantined.toList();
            assertEquals(1, files.size());
            assertEquals(malformed, Files.readString(files.getFirst()));
        }
    }

    @Test
    void removalDoesNotDiscardAnEntryWithTrailingData() throws Exception {
        var journal = new ExecutionFinalizationJournal(directory);
        journal.save(command("one"));
        Path entry;
        try (var files = Files.list(directory)) {
            entry = files.filter(path -> path.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        String malformed = Files.readString(entry) + " {}";
        Files.writeString(entry, malformed);

        assertThrows(IllegalStateException.class, () -> journal.remove(command("one")));

        assertThrows(IllegalStateException.class, () -> journal.quarantineExpired(command("one")));
        assertEquals(malformed, Files.readString(entry));
        assertEquals(1, journal.size());
        assertFalse(Files.exists(directory.resolve("quarantine")));
    }

    private static ExecutionFinalizationCommand command(String trace) {
        return new ExecutionFinalizationCommand(trace, true, null, "{}", 0,
                TraceStatus.COMPLETE, Instant.EPOCH, null);
    }
}
