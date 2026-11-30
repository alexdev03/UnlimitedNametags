package org.alexdev.unlimitednametags.nametags;

import org.alexdev.unlimitednametags.UnlimitedNameTags;
import org.alexdev.unlimitednametags.config.Settings;
import org.alexdev.unlimitednametags.packet.PacketNameTag;
import org.alexdev.unlimitednametags.packet.PaperTextPacketNameTag;
import org.alexdev.unlimitednametags.placeholders.PlaceholderManager;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Slice 1 of the lock-contention fix: tick-thread callers show rows and leave a coalesced, non-blocking
 * refresh request instead of entering the manager monitor.
 */
class NameTagManagerRefreshRequestTest {

    @Test
    void t1_6_showTrackedDisplayDoesNotBlockOnLifecycleLock() throws Exception {
        final Fixture f = new Fixture();
        f.rowsFor(f.target);
        final Thread holder = f.holdManagerLock();
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> f.manager.showTrackedDisplay(f.viewer, f.target));
        } finally {
            f.release.countDown();
            holder.join(5000);
        }
    }

    @Test
    void t1_7_plainOwnerLeavesAPendingFlagAndSchedulesNothing() throws Exception {
        final Fixture f = new Fixture();
        f.rowsFor(f.target);

        f.manager.showTrackedDisplay(f.viewer, f.target);
        f.manager.showTrackedDisplay(f.viewer, f.target);

        assertEquals(0, f.executor.queue.size(), "no async drain for a non viewer-specific owner");
        assertTrue(f.coalescer.isPending(f.targetId));
        assertEquals(1, f.coalescer.pendingCount());
    }

    @Test
    void t1_7_relationalGroupSchedulesExactlyOneDrain() throws Exception {
        final Fixture f = new Fixture();
        f.rowsFor(f.target);
        f.nameTagOverrides.put(f.targetId, new Settings.NameTag(List.of(relationalGroup())));

        f.manager.showTrackedDisplay(f.viewer, f.target);
        f.manager.showTrackedDisplay(f.viewer, f.target);

        assertEquals(1, f.executor.queue.size());
        assertTrue(f.coalescer.isPending(f.targetId));
    }

    @Test
    void t1_7_relationalGroupInTheOwnersOverrideIsDetected() throws Exception {
        final Fixture f = new Fixture();
        f.rowsFor(f.target);
        f.nameTagOverrides.put(f.targetId, new Settings.NameTag(List.of(
                Settings.DisplayGroup.builder().build(), relationalGroup())));

        f.manager.showTrackedDisplay(f.viewer, f.target);

        assertEquals(1, f.executor.queue.size());
    }

    @Test
    void t1_7_compactStackSchedulesExactlyOneDrain() throws Exception {
        final Fixture f = new Fixture();
        f.rowsFor(f.target);
        when(f.plugin.getConfigManager().getSettings().getBehavior().isCompactDisplayGroupStack()).thenReturn(true);

        f.manager.showTrackedDisplay(f.viewer, f.target);
        f.manager.showTrackedDisplay(f.viewer, f.target);

        assertEquals(1, f.executor.queue.size());
    }

    @Test
    void t1_7_requestOfAStaleSessionLeavesNothing() throws Exception {
        final Fixture f = new Fixture();
        final Player stale = mock(Player.class);
        when(stale.getUniqueId()).thenReturn(f.targetId);

        f.manager.requestRefresh(stale, true);

        assertEquals(0, f.coalescer.pendingCount());
        assertEquals(0, f.executor.queue.size());
    }

    @Test
    void t1_7_showWithoutRowsLeavesNoRequest() throws Exception {
        final Fixture f = new Fixture();

        f.manager.showTrackedDisplay(f.viewer, f.target);

        assertEquals(0, f.coalescer.pendingCount());
    }

    @Test
    void t1_8_drainedRequestForOwnerWithoutRowsCreatesNoRows() throws Exception {
        final Fixture f = new Fixture();
        f.coalescer.request(f.targetId, true, true); // queued before the rows were removed (spectator, /unt hide, world change)

        f.executor.runAll(); // a real refresh here would NPE on PacketEvents and create rows

        assertFalse(f.nameTags.containsKey(f.targetId));
        verify(f.target, never()).hasPermission(anyString());
        assertFalse(f.coalescer.isPending(f.targetId));
    }

    @Test
    void t1_8_refreshExistingSkipsOwnersWithEmptyRowListsAndStaleSessions() throws Exception {
        final Fixture f = new Fixture();
        final NameTagManager spy = spy(f.manager);
        doNothing().when(spy).refresh(any(Player.class), anyBoolean());

        spy.refreshExisting(f.target, false); // no entry
        f.nameTags.put(f.targetId, new CopyOnWriteArrayList<>());
        spy.refreshExisting(f.target, false); // empty list
        f.rowsFor(f.target);
        final Player stale = mock(Player.class);
        when(stale.getUniqueId()).thenReturn(f.targetId);
        spy.refreshExisting(stale, false); // stale session

        verify(spy, never()).refresh(any(Player.class), anyBoolean());

        spy.refreshExisting(f.target, true); // current session with rows
        verify(spy).refresh(f.target, true);
    }

    @Test
    void t1_9_refreshOfStalePlayerDoesNothing() throws Exception {
        final Fixture f = new Fixture();
        final Player stale = mock(Player.class);
        when(stale.getUniqueId()).thenReturn(f.targetId);
        // the registered session is a different Player object (quit + rejoin)

        f.manager.refresh(stale, false);

        assertFalse(f.nameTags.containsKey(f.targetId), "stale session must not re-create rows");
        verify(stale, never()).hasPermission(anyString());
    }

    @Test
    void t1_10_publicUpdateDisplayStillRefreshesSynchronously() throws Exception {
        final Fixture f = new Fixture();
        f.rowsFor(f.target);
        final NameTagManager spy = spy(f.manager);
        doNothing().when(spy).refresh(any(Player.class), anyBoolean());

        spy.updateDisplay(f.viewer, f.target);

        verify(spy).refresh(f.target, false);
    }

    @Test
    void t4_1_effectiveNametagWithOverrideMakesNoPermissionChecks() throws Exception {
        final Fixture f = new Fixture();
        final Settings.NameTag override = new Settings.NameTag(List.of(Settings.DisplayGroup.builder().build()));
        f.nameTagOverrides.put(f.targetId, override);

        final Settings.NameTag effective = f.manager.getEffectiveNametag(f.target);

        assertSame(override, effective);
        verify(f.target, never()).hasPermission(anyString());
    }

    private static Settings.DisplayGroup relationalGroup() {
        return Settings.DisplayGroup.builder().when("%rel_test%").build();
    }

    private static final class FakeExecutor implements Executor {
        final Queue<Runnable> queue = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            queue.add(command);
        }

        void runAll() {
            Runnable r;
            while ((r = queue.poll()) != null) {
                r.run();
            }
        }
    }

    private static final class Fixture {
        final NameTagManager manager;
        final UnlimitedNameTags plugin = mock(UnlimitedNameTags.class, RETURNS_DEEP_STUBS);
        final Player viewer = mock(Player.class);
        final Player target = mock(Player.class);
        final UUID viewerId = UUID.randomUUID();
        final UUID targetId = UUID.randomUUID();
        final ConcurrentHashMap<UUID, CopyOnWriteArrayList<PacketNameTag>> nameTags = new ConcurrentHashMap<>();
        final Map<UUID, Settings.NameTag> nameTagOverrides = new ConcurrentHashMap<>();
        final CountDownLatch release = new CountDownLatch(1);
        final FakeExecutor executor = new FakeExecutor();
        final RefreshCoalescer coalescer;

        Fixture() throws Exception {
            final Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            final Unsafe unsafe = (Unsafe) unsafeField.get(null);
            manager = (NameTagManager) unsafe.allocateInstance(NameTagManager.class);
            when(viewer.getUniqueId()).thenReturn(viewerId);
            when(target.getUniqueId()).thenReturn(targetId);
            when(plugin.getPlayerListener().getPlayer(viewerId)).thenReturn(viewer);
            when(plugin.getPlayerListener().getPlayer(targetId)).thenReturn(target);
            // a real resolveNametag asks the predicate (permission checks); model that so hasPermission calls are observable
            final Settings.NameTag configured = new Settings.NameTag(List.of(Settings.DisplayGroup.builder().build()));
            when(plugin.getConfigManager().getSettings().resolveNametag(any())).thenAnswer(inv -> {
                inv.<Predicate<String>>getArgument(0).test("unt.nametag.any");
                return configured;
            });
            // PlaceholderManager cannot be mocked (its optional ExpiringMap dependency is not on the test classpath);
            // requiresRelationalEvaluation is stateless, so an unconstructed instance is enough.
            doReturn(unsafe.allocateInstance(PlaceholderManager.class)).when(plugin).getPlaceholderManager();
            set("plugin", plugin);
            set("nameTags", nameTags);
            set("nameTagOverrides", nameTagOverrides);
            when(plugin.getConfigManager().getSettings().getNameTags()).thenReturn(Map.of("default", configured));
            coalescer = new RefreshCoalescer(executor, manager::drainRefresh);
            set("refreshCoalescer", coalescer);
            set("sessionDisplayAnimations", new ConcurrentHashMap<>());
            set("persistentDisplayAnimations", new ConcurrentHashMap<>());
        }

        void set(String name, Object value) throws Exception {
            final Field field = NameTagManager.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(manager, value);
        }

        PaperTextPacketNameTag rowsFor(Player owner) {
            final PaperTextPacketNameTag row = mock(PaperTextPacketNameTag.class);
            nameTags.put(owner.getUniqueId(), new CopyOnWriteArrayList<>(List.of(row)));
            return row;
        }

        Thread holdManagerLock() throws InterruptedException {
            final CountDownLatch held = new CountDownLatch(1);
            final Thread holder = new Thread(() -> {
                synchronized (manager) {
                    held.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            }, "lifecycle-lock-holder");
            holder.setDaemon(true);
            holder.start();
            assertTrue(held.await(5, TimeUnit.SECONDS));
            return holder;
        }
    }
}
