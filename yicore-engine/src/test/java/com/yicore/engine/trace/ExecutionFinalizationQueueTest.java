/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.trace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionFinalizationQueueTest {
    @TempDir
    Path journalDirectory;

    @Test
    void persistedFinalizationSurvivesRestartAndReplaysOnce() {
        ExecutionFinalizationCommand pending = command("trace-restart", Instant.EPOCH);
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        ExecutionFinalizationQueue original = new ExecutionFinalizationQueue(
                1, 1, command -> false, clock, journal);
        assertTrue(original.enqueue(pending));
        assertEquals(0, original.retryPending());

        List<ExecutionFinalizationCommand> recovered = new ArrayList<>();
        ExecutionFinalizationQueue restarted = new ExecutionFinalizationQueue(
                1, 1, command -> {
                    recovered.add(command);
                    return true;
                }, clock, new ExecutionFinalizationJournal(journalDirectory));
        assertEquals(1, restarted.retryPending());
        assertEquals(List.of(pending), recovered);
        assertTrue(new ExecutionFinalizationJournal(journalDirectory).load().isEmpty());
    }

    @Test
    void expiredJournalEntryIsFinalizedAfterRestartWhenDatabaseRecovers() {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        journal.save(command("expired-across-restarts", Instant.EPOCH));
        MutableClock clock = new MutableClock(Instant.EPOCH.plus(Duration.ofDays(6)));
        AtomicInteger attempts = new AtomicInteger();
        ExecutionFinalizationQueue beforeExpiry = new ExecutionFinalizationQueue(
                1, 1, command -> { attempts.incrementAndGet(); return false; },
                clock, journal);
        assertEquals(0, beforeExpiry.retryPending());
        assertEquals(1, attempts.get());

        clock.set(Instant.EPOCH.plus(ExecutionFinalizationQueue.DEFAULT_JOURNAL_MAX_AGE));
        ExecutionFinalizationQueue afterExpiry = new ExecutionFinalizationQueue(
                1, 1, command -> { attempts.incrementAndGet(); return true; },
                clock, new ExecutionFinalizationJournal(journalDirectory));

        assertEquals(1, afterExpiry.size());
        assertEquals(1, afterExpiry.retryPending());
        assertEquals(2, attempts.get());
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void expiredOverflowJournalEntriesAreStillFinalized() {
        MutableClock clock = new MutableClock(Instant.EPOCH);
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        List<String> finalized = new ArrayList<>();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> { finalized.add(command.traceId()); return true; },
                clock, journal);
        assertTrue(queue.enqueue(command("initial", Instant.EPOCH)));
        assertTrue(queue.enqueue(command("overflow", Instant.EPOCH)));
        clock.set(Instant.EPOCH.plus(Duration.ofDays(8)));
        assertEquals(1, queue.retryPending());
        assertEquals(1, queue.retryPending());
        assertEquals(List.of("initial", "overflow"), finalized);
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void expiredEntryIsQuarantinedOnlyAfterFinalizationFails() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        journal.save(command("almost-expired", Instant.EPOCH));
        MutableClock clock = new MutableClock(Instant.EPOCH.plus(Duration.ofDays(6)));
        AtomicInteger attempts = new AtomicInteger();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> { attempts.incrementAndGet(); return false; },
                clock, journal);
        clock.set(Instant.EPOCH.plus(Duration.ofDays(7)));
        assertEquals(0, queue.retryPending());
        assertEquals(1, attempts.get());
        assertTrue(journal.load().isEmpty());
        assertEquals(0, queue.size());
        try (var entries = Files.list(journalDirectory.resolve("quarantine"))) {
            List<Path> quarantined = entries.toList();
            assertEquals(1, quarantined.size());
            assertTrue(quarantined.getFirst().getFileName().toString().endsWith(".expired"));
            assertEquals(command("almost-expired", Instant.EPOCH),
                    new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()
                            .readValue(Files.readAllBytes(quarantined.getFirst()), ExecutionFinalizationCommand.class));
        }
    }

    @Test
    void failedExpiryQuarantinePreservesResultAndRetriesWithBackoff() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationCommand pending = command("expired-quarantine-blocked", Instant.EPOCH);
        journal.save(pending);
        Files.writeString(journalDirectory.resolve("quarantine"), "blocked");
        MutableClock clock = new MutableClock(Instant.EPOCH.plus(Duration.ofDays(8)));
        AtomicBoolean recovered = new AtomicBoolean();
        AtomicInteger attempts = new AtomicInteger();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> {
                    attempts.incrementAndGet();
                    return recovered.get();
                }, clock, journal);

        assertEquals(0, queue.retryPending());
        assertEquals(List.of(pending), journal.load());
        assertEquals(1, queue.size());
        assertEquals(0, queue.retryPending());
        assertEquals(1, attempts.get());
        recovered.set(true);
        clock.set(clock.instant().plusSeconds(60));
        assertEquals(1, queue.retryPending());
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void journalReplacementUsesItsOwnCompletionTimeWhileQueued() {
        MutableClock clock = new MutableClock(Instant.EPOCH);
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> false, clock, journal);
        assertTrue(queue.enqueue(command("replacement", Instant.EPOCH)));
        clock.set(Instant.EPOCH.plus(Duration.ofDays(8)));
        ExecutionFinalizationCommand replacement = command("replacement", clock.instant());
        assertTrue(queue.enqueue(replacement));

        assertEquals(0, queue.retryPending());
        assertEquals(List.of(replacement), journal.load());
        assertEquals(1, queue.size());
    }

    @Test
    void inFlightJournalReplacementKeepsItsOwnDeadlineAfterFailedAttempt() {
        MutableClock clock = new MutableClock(Instant.EPOCH.plus(Duration.ofDays(8)));
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationCommand original = command("inflight-replacement", Instant.EPOCH);
        ExecutionFinalizationCommand replacement = command("inflight-replacement", clock.instant());
        AtomicReference<ExecutionFinalizationQueue> queue = new AtomicReference<>();
        AtomicInteger attempts = new AtomicInteger();
        journal.save(original);
        queue.set(new ExecutionFinalizationQueue(
                1, 1, command -> {
                    if (attempts.getAndIncrement() == 0) assertTrue(queue.get().enqueue(replacement));
                    return false;
                }, clock, journal));

        assertEquals(0, queue.get().retryPending());
        clock.set(clock.instant().plusSeconds(60));
        assertEquals(0, queue.get().retryPending());
        assertEquals(List.of(replacement), journal.load());
        assertEquals(1, queue.get().size());
    }

    @Test
    void replacementDuringDeferredRequeueNeverRestoresTheOlderResult() throws Exception {
        MutableClock time = new MutableClock(Instant.EPOCH);
        CountDownLatch taken = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean();
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() {
                if (block.compareAndSet(true, false)) {
                    taken.countDown();
                    try {
                        assertTrue(resume.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                }
                return time.instant();
            }
        };
        List<ExecutionFinalizationCommand> finalized = new ArrayList<>();
        AtomicBoolean recovered = new AtomicBoolean();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> {
                    if (!recovered.get()) return false;
                    finalized.add(command);
                    return true;
                }, clock, new ExecutionFinalizationJournal(journalDirectory));
        assertTrue(queue.enqueue(command("deferred-replacement", Instant.EPOCH)));
        assertEquals(0, queue.retryPending());
        ExecutionFinalizationCommand replacement = command("deferred-replacement", Instant.EPOCH.plusSeconds(1));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            block.set(true);
            Future<Integer> deferred = executor.submit(queue::retryPending);
            assertTrue(taken.await(5, TimeUnit.SECONDS));
            assertTrue(queue.enqueue(replacement));
            resume.countDown();
            assertEquals(0, deferred.get(5, TimeUnit.SECONDS));
            recovered.set(true);
            time.set(Instant.EPOCH.plusSeconds(60));
            queue.retryPending();
            assertEquals(List.of(replacement), finalized);
            assertEquals(0, queue.size());
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void persistedFinalizationIsNotLostWhenQueueIsFull() {
        Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        List<String> recovered = new ArrayList<>();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> {
                    recovered.add(command.traceId());
                    return true;
                }, clock, new ExecutionFinalizationJournal(journalDirectory));
        assertTrue(queue.enqueue(command("first", Instant.EPOCH)));
        assertTrue(queue.enqueue(command("second", Instant.EPOCH)));
        assertEquals(1, queue.retryPending());
        assertEquals(1, queue.retryPending());
        assertEquals(List.of("first", "second"), recovered);
    }

    @Test
    void fullQueueDoesNotReadOtherJournalFiles() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> false,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);
        assertTrue(queue.enqueue(command("queued", Instant.EPOCH)));
        Files.writeString(journalDirectory.resolve("invalid.json"), "not json");

        assertEquals(0, queue.retryPending());
        assertEquals(1, queue.size());
    }

    @Test
    void corruptJournalEntryIsQuarantinedWithoutBlockingValidRecovery() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationCommand valid = command("valid-after-corruption", Instant.EPOCH);
        journal.save(valid);
        Files.writeString(journalDirectory.resolve("invalid.json"), "not json");
        List<ExecutionFinalizationCommand> recovered = new ArrayList<>();

        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                2, 1, command -> {
                    recovered.add(command);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);

        assertEquals(1, queue.retryPending());
        assertEquals(List.of(valid), recovered);
        assertTrue(journal.load().isEmpty());
        try (var entries = Files.list(journalDirectory.resolve("quarantine"))) {
            List<Path> quarantined = entries.toList();
            assertEquals(1, quarantined.size());
            assertEquals("not json", Files.readString(quarantined.getFirst()));
        }
    }

    @Test
    void failedQuarantineKeepsCorruptFileAndRestoresValidEntry() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationCommand valid = command("valid-with-quarantine-blocked", Instant.EPOCH);
        journal.save(valid);
        Path corrupt = journalDirectory.resolve("invalid.json");
        Files.writeString(corrupt, "not json");
        Files.writeString(journalDirectory.resolve("quarantine"), "blocked");
        List<ExecutionFinalizationCommand> recovered = new ArrayList<>();

        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                2, 1, command -> {
                    recovered.add(command);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);

        assertEquals(1, queue.retryPending());
        assertEquals(List.of(valid), recovered);
        assertEquals("not json", Files.readString(corrupt));
    }

    @Test
    void unreadableJournalEntryDoesNotBlockValidRecoveryAndIsRetained() throws Exception {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationCommand valid = command("valid-after-unreadable", Instant.EPOCH);
        journal.save(valid);
        Files.createDirectory(journalDirectory.resolve("unreadable.json"));
        List<ExecutionFinalizationCommand> recovered = new ArrayList<>();

        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                2, 1, command -> {
                    recovered.add(command);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);

        assertEquals(1, queue.retryPending());
        assertEquals(List.of(valid), recovered);
        try (var entries = Files.list(journalDirectory.resolve("quarantine"))) {
            List<Path> quarantined = entries.toList();
            assertEquals(1, quarantined.size());
            assertTrue(Files.isDirectory(quarantined.getFirst()));
        }
    }

    @Test
    void restartDrainsBacklogLargerThanQueueCapacity() {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        for (int index = 0; index < 7; index++) {
            journal.save(command("backlog-" + index, Instant.EPOCH));
        }
        List<String> recovered = new ArrayList<>();
        ExecutionFinalizationQueue restarted = new ExecutionFinalizationQueue(
                2, 1, command -> {
                    recovered.add(command.traceId());
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);

        for (int index = 0; index < 4; index++) {
            restarted.retryPending();
        }

        assertEquals(7, recovered.size());
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void persistedFinalizationContinuesRetryingAfterDeadlineAndAttemptLimit() {
        MutableClock clock = new MutableClock(Instant.EPOCH);
        AtomicBoolean databaseAvailable = new AtomicBoolean(false);
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 2, command -> databaseAvailable.get(), clock, journal);
        ExecutionFinalizationCommand pending = command("trace-outage", Instant.EPOCH);
        assertTrue(queue.enqueue(pending));
        clock.set(Instant.EPOCH.plus(Duration.ofMinutes(10)));

        assertEquals(0, queue.retryPending());
        assertEquals(0, queue.retryPending());
        assertEquals(List.of(pending), journal.load());

        databaseAvailable.set(true);
        // journal 模式超过 maxRetries 后按指数退避重试；推进时钟越过退避窗口
        clock.set(Instant.EPOCH.plus(Duration.ofMinutes(11)));
        assertEquals(1, queue.retryPending());
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void blockingFinalizerDoesNotBlockConcurrentEnqueue() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                2, 1, command -> {
                    entered.countDown();
                    await(release);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), new ExecutionFinalizationJournal(journalDirectory));
        assertTrue(queue.enqueue(command("trace-blocked", Instant.EPOCH)));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Integer> retry = executor.submit(queue::retryPending);

        assertTrue(entered.await(2, TimeUnit.SECONDS));
        try {
            assertTimeoutPreemptively(Duration.ofMillis(500), () ->
                    assertTrue(queue.enqueue(command("trace-concurrent", Instant.EPOCH))));
        } finally {
            release.countDown();
            assertEquals(1, retry.get(2, TimeUnit.SECONDS));
            executor.shutdownNow();
        }
        assertEquals(1, queue.size());
    }

    @Test
    void concurrentRetryRunReturnsWithoutCallingFinalizerTwice() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    await(release);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), new ExecutionFinalizationJournal(journalDirectory));
        assertTrue(queue.enqueue(command("trace-single-run", Instant.EPOCH)));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Integer> retry = executor.submit(queue::retryPending);

        assertTrue(entered.await(2, TimeUnit.SECONDS));
        try {
            assertTimeoutPreemptively(Duration.ofMillis(500), () ->
                    assertEquals(0, queue.retryPending()));
        } finally {
            release.countDown();
            assertEquals(1, retry.get(2, TimeUnit.SECONDS));
            executor.shutdownNow();
        }
        assertEquals(1, calls.get());
    }

    @Test
    void inFlightReplacementKeepsRetryBackoff() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<ExecutionFinalizationCommand> finalized = new ArrayList<>();
        MutableClock clock = new MutableClock(Instant.EPOCH);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 2, command -> {
                    finalized.add(command);
                    entered.countDown();
                    await(release);
                    return false;
                }, clock, new ExecutionFinalizationJournal(journalDirectory));
        ExecutionFinalizationCommand first = command("trace-replaced-live", Instant.EPOCH);
        ExecutionFinalizationCommand replacement = new ExecutionFinalizationCommand(
                "trace-replaced-live", false, "YC-LATEST", "{}", 7,
                TraceStatus.INCOMPLETE, Instant.EPOCH.plusSeconds(1), null);
        assertTrue(queue.enqueue(first));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Integer> retry = executor.submit(queue::retryPending);

        assertTrue(entered.await(2, TimeUnit.SECONDS));
        try {
            clock.set(Instant.EPOCH.plusSeconds(1));
            assertTimeoutPreemptively(Duration.ofMillis(500), () ->
                    assertTrue(queue.enqueue(replacement)));
        } finally {
            release.countDown();
            assertEquals(0, retry.get(2, TimeUnit.SECONDS));
            executor.shutdownNow();
        }

        assertEquals(0, queue.retryPending());
        assertEquals(List.of(first), finalized);
        clock.set(Instant.EPOCH.plusSeconds(2));
        assertEquals(0, queue.retryPending());
        assertEquals(List.of(first, replacement), finalized);
        assertEquals(1, queue.size());
        assertEquals(List.of(replacement), new ExecutionFinalizationJournal(journalDirectory).load());
    }

    @Test
    void successfulInFlightCommandLeavesReplacementForNextRetryRun() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<ExecutionFinalizationCommand> finalized = new ArrayList<>();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 2, command -> {
                    finalized.add(command);
                    entered.countDown();
                    await(release);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), new ExecutionFinalizationJournal(journalDirectory));
        ExecutionFinalizationCommand first = command("trace-success-live", Instant.EPOCH);
        ExecutionFinalizationCommand replacement = new ExecutionFinalizationCommand(
                "trace-success-live", false, "YC-LATEST", "{}", 7,
                TraceStatus.INCOMPLETE, Instant.EPOCH.plusSeconds(1), null);
        assertTrue(queue.enqueue(first));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Integer> retry = executor.submit(queue::retryPending);

        assertTrue(entered.await(2, TimeUnit.SECONDS));
        try {
            assertTrue(queue.enqueue(replacement));
        } finally {
            release.countDown();
            assertEquals(1, retry.get(2, TimeUnit.SECONDS));
            executor.shutdownNow();
        }

        assertEquals(1, queue.size());
        assertEquals(1, queue.retryPending());
        assertEquals(List.of(first, replacement), finalized);
        assertEquals(0, queue.size());
    }

    @Test
    void duplicateTraceReplacesPendingCommandEvenWhenQueueIsAtCapacity() {
        AtomicReference<ExecutionFinalizationCommand> finalized = new AtomicReference<>();
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> {
                    finalized.set(command);
                    return true;
                }, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), new ExecutionFinalizationJournal(journalDirectory));
        ExecutionFinalizationCommand first = new ExecutionFinalizationCommand(
                "trace-1", false, "YC-OLD", "{}", 1, TraceStatus.INCOMPLETE,
                Instant.EPOCH, null);
        ExecutionFinalizationCommand replacement = new ExecutionFinalizationCommand(
                "trace-1", true, null, "{}", 4, TraceStatus.COMPLETE,
                Instant.EPOCH.plusSeconds(1), null);

        assertTrue(queue.enqueue(first));
        assertTrue(queue.enqueue(replacement));
        assertEquals(1, queue.size());
        assertEquals(1, queue.retryPending());
        assertEquals(replacement, finalized.get());
    }

    @Test
    void duplicateTraceReplacementRetainsFailedResult() {
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<ExecutionFinalizationCommand> finalized = new AtomicReference<>();
        MutableClock clock = new MutableClock(Instant.EPOCH);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 2, command -> {
                    attempts.incrementAndGet();
                    finalized.set(command);
                    return false;
                }, clock, new ExecutionFinalizationJournal(journalDirectory));
        ExecutionFinalizationCommand replacement = new ExecutionFinalizationCommand(
                "trace-replaced", false, "YC-LATEST", "{}", 7,
                TraceStatus.INCOMPLETE, Instant.EPOCH.plusSeconds(1), null);

        assertTrue(queue.enqueue(command("trace-replaced", Instant.EPOCH)));
        assertEquals(0, queue.retryPending());
        clock.set(Instant.EPOCH.plusSeconds(20));
        assertTrue(queue.enqueue(replacement));
        assertEquals(0, queue.retryPending());

        assertEquals(2, attempts.get());
        assertEquals(replacement, finalized.get());
        assertEquals(1, queue.size());
        assertEquals(List.of(replacement), new ExecutionFinalizationJournal(journalDirectory).load());
    }

    @Test
    void fullJournalRejectsNewResultsWithoutDeletingAcceptedEntries() {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> false, clock, journal);
        List<String> accepted = new ArrayList<>();
        for (int index = 0; index < ExecutionFinalizationQueue.JOURNAL_MAX_FILES_FACTOR; index++) {
            String traceId = "accepted-" + index;
            assertTrue(queue.enqueue(command(traceId, Instant.EPOCH)));
            accepted.add(traceId);
        }

        assertFalse(queue.enqueue(command("rejected", Instant.EPOCH)));
        assertEquals(accepted.stream().sorted().toList(), journal.load().stream()
                .map(ExecutionFinalizationCommand::traceId).sorted().toList());

        List<String> recovered = new ArrayList<>();
        ExecutionFinalizationQueue restarted = new ExecutionFinalizationQueue(
                1, 1, result -> {
                    recovered.add(result.traceId());
                    return true;
                }, clock, new ExecutionFinalizationJournal(journalDirectory));
        for (int index = 0; index < accepted.size(); index++) {
            assertEquals(1, restarted.retryPending());
        }
        assertEquals(accepted.stream().sorted().toList(), recovered.stream().sorted().toList());
        assertTrue(journal.load().isEmpty());
    }

    @Test
    void reservationsProtectCapacityAndReleaseItAfterDirectPersistence() {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> true,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);
        for (int index = 0; index < ExecutionFinalizationQueue.JOURNAL_MAX_FILES_FACTOR - 1; index++) {
            assertTrue(queue.enqueue(command("stored-" + index, Instant.EPOCH)));
        }
        ExecutionFinalizationQueue.Reservation reservation = queue.reserve("active");
        assertNotNull(reservation);
        assertNull(queue.reserve("over-capacity"));
        assertFalse(queue.enqueue(command("unreserved", Instant.EPOCH)));
        reservation.close();
        reservation.close();
        assertTrue(queue.enqueue(command("unreserved", Instant.EPOCH)));
        assertNull(queue.reserve("still-full"));
        assertEquals(1, queue.retryPending());
        assertNotNull(queue.reserve("capacity-recovered"));
    }

    @Test
    void reservedResultConsumesItsSlotWithoutDoubleCounting() {
        ExecutionFinalizationJournal journal = new ExecutionFinalizationJournal(journalDirectory);
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> false,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), journal);
        List<ExecutionFinalizationQueue.Reservation> reservations = new ArrayList<>();
        for (int index = 0; index < ExecutionFinalizationQueue.JOURNAL_MAX_FILES_FACTOR; index++) {
            reservations.add(queue.reserve("active-" + index));
            assertNotNull(reservations.getLast());
        }
        for (int index = 0; index < reservations.size(); index++) {
            assertTrue(queue.enqueue(command("active-" + index, Instant.EPOCH)));
            reservations.get(index).close();
        }
        assertEquals(ExecutionFinalizationQueue.JOURNAL_MAX_FILES_FACTOR, journal.load().size());
        assertNull(queue.reserve("over-capacity"));
        assertFalse(queue.enqueue(command("extra", Instant.EPOCH)));
        assertTrue(queue.enqueue(command("active-0", Instant.EPOCH.plusSeconds(1))));
        assertEquals(ExecutionFinalizationQueue.JOURNAL_MAX_FILES_FACTOR, journal.load().size());
    }

    @Test
    void concurrentReservationsCannotExceedCapacity() throws Exception {
        ExecutionFinalizationQueue queue = new ExecutionFinalizationQueue(
                1, 1, command -> false,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), new ExecutionFinalizationJournal(journalDirectory));
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            List<Future<ExecutionFinalizationQueue.Reservation>> requests = new ArrayList<>();
            for (int index = 0; index < 32; index++) {
                String traceId = "concurrent-" + index;
                requests.add(executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return queue.reserve(traceId);
                }));
            }
            start.countDown();
            List<ExecutionFinalizationQueue.Reservation> accepted = new ArrayList<>();
            for (Future<ExecutionFinalizationQueue.Reservation> request : requests) {
                ExecutionFinalizationQueue.Reservation reservation = request.get(5, TimeUnit.SECONDS);
                if (reservation != null) accepted.add(reservation);
            }
            assertEquals(ExecutionFinalizationQueue.JOURNAL_MAX_FILES_FACTOR, accepted.size());
            accepted.forEach(ExecutionFinalizationQueue.Reservation::close);
            assertNotNull(queue.reserve("released"));
        }
    }

    private static ExecutionFinalizationCommand command(String traceId, Instant completedAt) {
        return new ExecutionFinalizationCommand(
                traceId, true, null, "{}", 1, TraceStatus.COMPLETE, completedAt, null);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
