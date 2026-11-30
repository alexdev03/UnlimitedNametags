package org.alexdev.unlimitednametags.nametags;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefreshCoalescerTest {

    private static final class FakeExecutor implements Executor {
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private int submitted;

        @Override
        public void execute(Runnable command) {
            submitted++;
            tasks.add(command);
        }

        int queued() {
            return tasks.size();
        }

        int submitted() {
            return submitted;
        }

        void runAll() {
            Runnable task;
            while ((task = tasks.poll()) != null) {
                task.run();
            }
        }
    }

    private final FakeExecutor executor = new FakeExecutor();
    private final List<Object[]> calls = new ArrayList<>();
    private final BiConsumer<UUID, Boolean> recorder = (id, force) -> calls.add(new Object[]{id, force});

    @Test
    void manyUrgentRequestsScheduleOneDrain() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID id = UUID.randomUUID();
        for (int i = 0; i < 100; i++) {
            coalescer.request(id, false, true);
        }
        assertEquals(1, executor.submitted());
        executor.runAll();
        assertEquals(1, calls.size());
        assertEquals(id, calls.get(0)[0]);
        assertEquals(Boolean.FALSE, calls.get(0)[1]);
        assertEquals(0, coalescer.pendingCount());
    }

    @Test
    void requestDuringActionSchedulesOneMoreDrain() {
        final UUID id = UUID.randomUUID();
        final AtomicInteger count = new AtomicInteger();
        final RefreshCoalescer[] holder = new RefreshCoalescer[1];
        holder[0] = new RefreshCoalescer(executor, (u, force) -> {
            if (count.incrementAndGet() == 1) {
                holder[0].request(u, true, true);
                holder[0].request(u, false, true);
            }
        });
        holder[0].request(id, false, true);
        assertEquals(1, executor.queued());
        executor.runAll();
        assertEquals(2, count.get());
        assertEquals(2, executor.submitted());
        assertEquals(0, holder[0].pendingCount());
        assertFalse(holder[0].isPending(id));
    }

    @Test
    void nonUrgentRequestOnlyRecords() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID id = UUID.randomUUID();
        coalescer.request(id, false, false);
        assertEquals(0, executor.submitted());
        assertTrue(coalescer.isPending(id));
        assertEquals(1, coalescer.pendingCount());
        assertEquals(Boolean.FALSE, coalescer.consume(id));
        assertNull(coalescer.consume(id));
        assertFalse(coalescer.isPending(id));
        assertTrue(calls.isEmpty());
    }

    @Test
    void consumeBeforeDrainMakesDrainNoop() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID id = UUID.randomUUID();
        coalescer.request(id, true, true);
        assertEquals(Boolean.TRUE, coalescer.consume(id));
        executor.runAll();
        assertTrue(calls.isEmpty());
        assertEquals(0, coalescer.pendingCount());
    }

    @Test
    void forceIsOrMerged() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID id = UUID.randomUUID();
        coalescer.request(id, false, false);
        coalescer.request(id, true, false);
        coalescer.request(id, false, false);
        assertEquals(Boolean.TRUE, coalescer.consume(id));
        assertNull(coalescer.consume(id));
    }

    @Test
    void forceIsPassedToAction() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID id = UUID.randomUUID();
        coalescer.request(id, true, true);
        coalescer.request(id, false, true);
        executor.runAll();
        assertEquals(1, calls.size());
        assertEquals(Boolean.TRUE, calls.get(0)[1]);
    }

    @Test
    void pruneRemovesOnlyRejectedIds() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID keep = UUID.randomUUID();
        final UUID drop = UUID.randomUUID();
        coalescer.request(keep, false, false);
        coalescer.request(drop, true, false);
        coalescer.prune(keep::equals);
        assertTrue(coalescer.isPending(keep));
        assertFalse(coalescer.isPending(drop));
        assertEquals(1, coalescer.pendingCount());
        assertNull(coalescer.consume(drop));
        assertEquals(Boolean.FALSE, coalescer.consume(keep));
    }

    @Test
    void idsAreIndependent() {
        final RefreshCoalescer coalescer = new RefreshCoalescer(executor, recorder);
        final UUID a = UUID.randomUUID();
        final UUID b = UUID.randomUUID();
        coalescer.request(a, true, true);
        coalescer.request(b, false, true);
        coalescer.request(a, false, true);
        assertEquals(2, executor.submitted());
        assertEquals(Boolean.FALSE, coalescer.consume(b));
        assertTrue(coalescer.isPending(a));
        executor.runAll();
        assertEquals(1, calls.size());
        assertEquals(a, calls.get(0)[0]);
        assertEquals(Boolean.TRUE, calls.get(0)[1]);
        assertEquals(0, coalescer.pendingCount());
    }

    @Test
    void concurrentUrgentRequestsAreNeverLost() throws Exception {
        final int threads = 8;
        final int perThread = 10_000;
        final UUID[] ids = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        final AtomicInteger[] requested = new AtomicInteger[ids.length];
        final AtomicInteger[] actions = new AtomicInteger[ids.length];
        for (int i = 0; i < ids.length; i++) {
            requested[i] = new AtomicInteger();
            actions[i] = new AtomicInteger();
        }

        final ExecutorService single = Executors.newSingleThreadExecutor();
        final ExecutorService producers = Executors.newFixedThreadPool(threads);
        try {
            final RefreshCoalescer coalescer = new RefreshCoalescer(single, (id, force) -> {
                for (int i = 0; i < ids.length; i++) {
                    if (ids[i].equals(id)) {
                        actions[i].incrementAndGet();
                    }
                }
            });
            final CountDownLatch start = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(threads);
            for (int t = 0; t < threads; t++) {
                final int seed = t;
                producers.execute(() -> {
                    try {
                        start.await();
                        for (int n = 0; n < perThread; n++) {
                            final int index = (n + seed) % ids.length;
                            requested[index].incrementAndGet();
                            coalescer.request(ids[index], (n & 1023) == 0, true);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(4, TimeUnit.SECONDS));
            single.submit(() -> { }).get(4, TimeUnit.SECONDS);

            assertEquals(0, coalescer.pendingCount());
            for (int i = 0; i < ids.length; i++) {
                assertEquals(threads * perThread / ids.length, requested[i].get());
                assertTrue(actions[i].get() >= 1, "no action for id " + i);
                assertFalse(coalescer.isPending(ids[i]));
            }
        } finally {
            producers.shutdownNow();
            single.shutdownNow();
        }
    }
}
