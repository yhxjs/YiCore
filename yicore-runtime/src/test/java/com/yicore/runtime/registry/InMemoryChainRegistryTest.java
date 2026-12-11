/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.registry;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.ir.ExecutionLimits;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryChainRegistryTest {

    @Test
    void publishStoresExactVersionAndMovesPublishedPointer() {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        CompiledChain v1 = compiledChain("orders", "1.0.0");
        CompiledChain v2 = compiledChain("orders", "2.0.0");

        registry.publish(v1);
        assertSame(v1, registry.get("orders", "1.0.0"));
        assertSame(v1, registry.getPublished("orders"));

        registry.publish(v2);
        assertSame(v1, registry.get("orders", "1.0.0"));
        assertSame(v2, registry.get("orders", "2.0.0"));
        assertSame(v2, registry.getPublished("orders"));
        assertEquals("orders", v1.code());
        assertEquals("1.0.0", v1.version());
    }

    @Test
    void unloadRemovesPublishedPointerAndEveryVersionForOnlyThatCode() {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        registry.publish(compiledChain("order", "1"));
        registry.publish(compiledChain("order", "2"));
        CompiledChain other = compiledChain("order-detail", "1");
        registry.publish(other);

        registry.unload("order");

        assertNull(registry.get("order", "1"));
        assertNull(registry.get("order", "2"));
        assertNull(registry.getPublished("order"));
        assertSame(other, registry.get("order-detail", "1"));
        assertSame(other, registry.getPublished("order-detail"));
    }

    @Test
    void missingLookupsReturnNullWithoutChangingState() {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();

        assertNull(registry.get("missing", "1"));
        assertNull(registry.getPublished("missing"));
        registry.unload("missing");
        assertNull(registry.getPublished("missing"));
    }

    @Test
    void validatesChainIdentityAndLookupKeyParts() {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();

        assertThrows(IllegalArgumentException.class, () -> compiledChain(" ", "1"));
        assertThrows(IllegalArgumentException.class, () -> compiledChain("orders", " "));
        assertThrows(IllegalArgumentException.class, () -> compiledChain("orders@archive", "1"));
        assertThrows(IllegalArgumentException.class, () -> compiledChain("orders", "1@draft"));
        assertThrows(IllegalArgumentException.class, () -> registry.get("orders@archive", "1"));
        assertThrows(IllegalArgumentException.class, () -> registry.get("orders", "1@draft"));
        assertThrows(IllegalArgumentException.class, () -> registry.get(" ", "1"));
        assertThrows(IllegalArgumentException.class, () -> registry.getPublished(" "));
        assertThrows(IllegalArgumentException.class, () -> registry.unload(" "));
    }

    @Test
    void concurrentReadersObserveOnlyCompletePublishedSnapshots() throws Exception {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        CompiledChain v1 = compiledChain("orders", "1");
        CompiledChain v2 = compiledChain("orders", "2");
        registry.publish(v1);
        registry.publish(v2);
        registry.publish(v1);

        ExecutorService executor = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean writing = new AtomicBoolean(true);
        try {
            Future<?> writer = executor.submit(() -> {
                await(start);
                for (int index = 0; index < 5_000; index++) {
                    registry.publish((index & 1) == 0 ? v2 : v1);
                }
                writing.set(false);
            });
            List<Future<?>> readers = new ArrayList<>();
            for (int readerIndex = 0; readerIndex < 10; readerIndex++) {
                readers.add(executor.submit(() -> {
                    await(start);
                    do {
                        CompiledChain published = registry.getPublished("orders");
                        assertTrue(published == v1 || published == v2);
                        assertSame(v1, registry.get("orders", "1"));
                        assertSame(v2, registry.get("orders", "2"));
                    } while (writing.get());
                }));
            }

            start.countDown();
            writer.get();
            for (Future<?> reader : readers) {
                reader.get();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void readersObserveSelfConsistentFirstPublicationOfUniqueVersions() throws Exception {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        int versionCount = 1_000;
        registry.publish(compiledChain("orders", "seed"));

        ExecutorService executor = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean writing = new AtomicBoolean(true);
        try {
            Future<?> writer = executor.submit(() -> {
                await(start);
                try {
                    for (int index = 0; index < versionCount; index++) {
                        registry.publish(compiledChain("orders", "unique-%04d".formatted(index)));
                    }
                } finally {
                    writing.set(false);
                }
            });
            List<Future<?>> readers = new ArrayList<>();
            for (int readerIndex = 0; readerIndex < 8; readerIndex++) {
                readers.add(executor.submit(() -> {
                    await(start);
                    do {
                        CompiledChain published = registry.getPublished("orders");
                        assertTrue(published != null);
                        assertEquals("orders", published.code());
                        assertSame(published, registry.get(published.code(), published.version()));
                    } while (writing.get());
                }));
            }

            start.countDown();
            writer.get();
            for (Future<?> reader : readers) {
                reader.get();
            }
            for (int index = 0; index < versionCount; index++) {
                CompiledChain chain = registry.get("orders", "unique-%04d".formatted(index));
                assertTrue(chain != null);
                assertEquals("orders", chain.code());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void multipleWritersDoNotLoseUniqueVersions() throws Exception {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        int writerCount = 8;
        int versionsPerWriter = 128;
        ExecutorService executor = Executors.newFixedThreadPool(writerCount);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int writerIndex = 0; writerIndex < writerCount; writerIndex++) {
                int owner = writerIndex;
                writers.add(executor.submit(() -> {
                    await(start);
                    for (int index = 0; index < versionsPerWriter; index++) {
                        registry.publish(compiledChain(
                                "orders",
                                "writer-%02d-version-%03d".formatted(owner, index)
                        ));
                    }
                }));
            }

            start.countDown();
            for (Future<?> writer : writers) {
                writer.get();
            }

            for (int writerIndex = 0; writerIndex < writerCount; writerIndex++) {
                for (int index = 0; index < versionsPerWriter; index++) {
                    String version = "writer-%02d-version-%03d".formatted(writerIndex, index);
                    CompiledChain chain = registry.get("orders", version);
                    assertTrue(chain != null, version);
                    assertEquals(version, chain.version());
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void publishAndUnloadLinearizeWithoutCrossCodeCorruption() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 256; round++) {
                InMemoryChainRegistry registry = new InMemoryChainRegistry();
                CompiledChain old = compiledChain("order", "old");
                CompiledChain publishedByWriter = compiledChain("order", "final");
                CompiledChain other = compiledChain("order-detail", "stable");
                registry.publish(old);
                registry.publish(other);
                CyclicBarrier start = new CyclicBarrier(3);

                Future<?> unloader = executor.submit(() -> {
                    await(start);
                    registry.unload("order");
                });
                Future<?> publisher = executor.submit(() -> {
                    await(start);
                    registry.publish(publishedByWriter);
                });

                await(start);
                unloader.get();
                publisher.get();

                assertNull(registry.get("order", "old"));
                CompiledChain published = registry.getPublished("order");
                if (published == null) {
                    assertNull(registry.get("order", "final"));
                } else {
                    assertSame(publishedByWriter, published);
                    assertSame(publishedByWriter, registry.get("order", "final"));
                }
                assertSame(other, registry.getPublished("order-detail"));
                assertSame(other, registry.get("order-detail", "stable"));
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for registry operation");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private static CompiledChain compiledChain(String code, String version) {
        return new CompiledChain(code, code, version, null, List.of(),
                ExecutionLimits.defaults(), "");
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        } catch (BrokenBarrierException | TimeoutException exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    void replacesPublishedPointersAndExactVersionIndexAsOneCompleteSnapshot() {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        CompiledChain oldA = compiledChain("a", "1");
        CompiledChain removed = compiledChain("removed", "1");
        CompiledChain newA = compiledChain("a", "2");
        CompiledChain newB = compiledChain("b", "1");
        registry.publish(oldA);
        registry.publish(removed);

        registry.replaceAllPublished(List.of(newA, newB));

        assertSame(newA, registry.getPublished("a"));
        assertSame(newB, registry.getPublished("b"));
        assertNull(registry.getPublished("removed"));
        assertNull(registry.get("a", "1"));
        assertNull(registry.get("removed", "1"));
        assertSame(newA, registry.get("a", "2"));
        assertSame(newB, registry.get("b", "1"));
    }

    @Test
    void validatesAndBuildsFromOneCallerCollectionSnapshot() throws Exception {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        CompiledChain retained = compiledChain("retained", "1");
        registry.publish(retained);

        assertThrows(NullPointerException.class, () -> registry.replaceAllPublished(null));
        assertThrows(NullPointerException.class,
                () -> registry.replaceAllPublished(Arrays.asList(compiledChain("a", "1"), null)));
        assertThrows(IllegalArgumentException.class, () -> registry.replaceAllPublished(List.of(
                compiledChain("a", "1"), compiledChain("a", "2"))));
        assertThrows(IllegalArgumentException.class, () -> registry.replaceAllPublished(List.of(
                compiledChain("a", "1"), compiledChain("a", "1"))));

        assertSame(retained, registry.getPublished("retained"));

        CompiledChain newA = compiledChain("a", "1");
        CompiledChain newB = compiledChain("b", "1");
        BlockingCollection<CompiledChain> replacements = new BlockingCollection<>(List.of(newA, newB));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = executor.submit(() -> registry.replaceAllPublished(replacements));

            replacements.awaitTraversalStarted();
            replacements.replaceWith(List.of(
                    compiledChain("late", "1"),
                    compiledChain("late", "2")
            ));
            replacements.continueTraversal();

            assertDoesNotThrow(() -> writer.get(10, TimeUnit.SECONDS));
            assertSame(newA, registry.getPublished("a"));
            assertSame(newB, registry.getPublished("b"));
            assertNull(registry.getPublished("late"));
        } finally {
            replacements.continueTraversal();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void readerObservesCompleteOldAndNewStatesAcrossOneControlledReplacement() throws Exception {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        CompiledChain oldMarker = compiledChain("marker", "old");
        CompiledChain removed = compiledChain("removed", "old");
        CompiledChain newMarker = compiledChain("marker", "new");
        CompiledChain added = compiledChain("added", "new");
        registry.publish(oldMarker);
        registry.publish(removed);

        BlockingCollection<CompiledChain> replacements = new BlockingCollection<>(List.of(newMarker, added));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch oldStateObserved = new CountDownLatch(1);
        CountDownLatch replacementFinished = new CountDownLatch(1);
        try {
            Future<?> writer = executor.submit(() -> {
                try {
                    registry.replaceAllPublished(replacements);
                } finally {
                    replacementFinished.countDown();
                }
            });
            Future<?> reader = executor.submit(() -> {
                replacements.awaitTraversalStarted();
                assertOldState(registry, oldMarker, removed);
                oldStateObserved.countDown();
                await(replacementFinished);
                assertNewState(registry, newMarker, added);
            });

            await(oldStateObserved);
            replacements.continueTraversal();
            writer.get(10, TimeUnit.SECONDS);
            reader.get(10, TimeUnit.SECONDS);
        } finally {
            replacements.continueTraversal();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void concurrentReadersOnlyObserveCompleteRevisionSnapshots() throws Exception {
        InMemoryChainRegistry registry = new InMemoryChainRegistry();
        registry.replaceAllPublished(registryState(0));

        int readerCount = 4;
        int replacementRounds = 128;
        ExecutorService executor = Executors.newFixedThreadPool(readerCount);
        CountDownLatch ready = new CountDownLatch(readerCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch firstSamples = new CountDownLatch(readerCount);
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger observedRevision = new AtomicInteger(-1);
        List<Future<?>> readers = new CopyOnWriteArrayList<>();
        try {
            for (int readerIndex = 0; readerIndex < readerCount; readerIndex++) {
                readers.add(executor.submit(() -> {
                    ready.countDown();
                    await(start);
                    assertStableSnapshot(registry, observedRevision);
                    firstSamples.countDown();
                    while (running.get()) {
                        assertStableSnapshot(registry, observedRevision);
                    }
                }));
            }

            await(ready);
            start.countDown();
            await(firstSamples);
            for (int round = 1; round <= replacementRounds; round++) {
                registry.replaceAllPublished(registryState(round));
                awaitRevision(observedRevision, round);
            }
            running.set(false);

            for (Future<?> reader : readers) {
                reader.get(10, TimeUnit.SECONDS);
            }
            assertEquals(Integer.toString(replacementRounds), registry.getPublished("marker").version());
            assertEquals(Integer.toString(replacementRounds), registry.getPublished("alpha").version());
            assertEquals(Integer.toString(replacementRounds), registry.getPublished("beta").version());
        } finally {
            running.set(false);
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private static void assertStableSnapshot(InMemoryChainRegistry registry, AtomicInteger observedRevision) {
        CompiledChain markerBefore = registry.getPublished("marker");
        String version = markerBefore.version();
        CompiledChain alphaPublished = registry.getPublished("alpha");
        CompiledChain betaPublished = registry.getPublished("beta");
        CompiledChain markerExact = registry.get("marker", version);
        CompiledChain alphaExact = registry.get("alpha", version);
        CompiledChain betaExact = registry.get("beta", version);
        CompiledChain absentExact = registry.get("absent", version);
        CompiledChain markerAfter = registry.getPublished("marker");
        if (markerBefore != markerAfter) {
            return;
        }
        assertSame(markerBefore, markerExact);
        assertSame(alphaPublished, alphaExact);
        assertSame(betaPublished, betaExact);
        assertEquals(version, alphaPublished.version());
        assertEquals(version, betaPublished.version());
        assertNull(absentExact);
        observedRevision.accumulateAndGet(Integer.parseInt(version), Math::max);
    }

    private static List<CompiledChain> registryState(int revision) {
        String version = Integer.toString(revision);
        return List.of(
                compiledChain("marker", version),
                compiledChain("alpha", version),
                compiledChain("beta", version)
        );
    }

    private static void awaitRevision(AtomicInteger observedRevision, int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (observedRevision.get() < expected && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(observedRevision.get() >= expected, "Readers did not observe registry revision " + expected);
    }

    private static void assertOldState(
            InMemoryChainRegistry registry,
            CompiledChain oldMarker,
            CompiledChain removed
    ) {
        assertSame(oldMarker, registry.getPublished("marker"));
        assertSame(removed, registry.getPublished("removed"));
        assertNull(registry.getPublished("added"));
        assertSame(oldMarker, registry.get("marker", "old"));
        assertSame(removed, registry.get("removed", "old"));
        assertNull(registry.get("marker", "new"));
        assertNull(registry.get("added", "new"));
    }

    private static void assertNewState(
            InMemoryChainRegistry registry,
            CompiledChain newMarker,
            CompiledChain added
    ) {
        assertSame(newMarker, registry.getPublished("marker"));
        assertNull(registry.getPublished("removed"));
        assertSame(added, registry.getPublished("added"));
        assertNull(registry.get("marker", "old"));
        assertNull(registry.get("removed", "old"));
        assertSame(newMarker, registry.get("marker", "new"));
        assertSame(added, registry.get("added", "new"));
    }

    private static final class BlockingCollection<E> extends AbstractCollection<E> {
        private final CopyOnWriteArrayList<E> values;
        private final CountDownLatch traversalStarted = new CountDownLatch(1);
        private final CountDownLatch continueTraversal = new CountDownLatch(1);

        private BlockingCollection(Collection<? extends E> values) {
            this.values = new CopyOnWriteArrayList<>(values);
        }

        private void awaitTraversalStarted() {
            await(traversalStarted);
        }

        private void replaceWith(Collection<? extends E> replacements) {
            values.clear();
            values.addAll(replacements);
        }

        private void continueTraversal() {
            continueTraversal.countDown();
        }

        @Override
        public Iterator<E> iterator() {
            traversalStarted.countDown();
            await(continueTraversal);
            return values.iterator();
        }

        @Override
        public Object[] toArray() {
            Object[] snapshot = values.toArray();
            traversalStarted.countDown();
            await(continueTraversal);
            return snapshot;
        }

        @Override
        public int size() {
            return values.size();
        }
    }
}
