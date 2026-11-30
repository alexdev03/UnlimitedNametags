package org.alexdev.unlimitednametags.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.protocol.player.User;
import org.alexdev.unlimitednametags.UnlimitedNameTags;
import org.alexdev.unlimitednametags.listeners.PlayerListener;
import org.alexdev.unlimitednametags.listeners.TrackerManager;
import org.alexdev.unlimitednametags.nametags.NameTagManager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import com.github.Anon8281.universalScheduler.scheduling.schedulers.TaskScheduler;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PacketManagerTrackSpawnTest {

    private static final int OWNER_ID = 42;

    @Test
    void afterSendTaskRunsOnTheViewersEntitySchedulerNeverTheGlobalOne() throws Exception {
        final Fixture f = new Fixture();
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.trackSpawn(f.user, OWNER_ID).run();
        }

        verify(f.scheduler).runTask(eq(f.viewer), any(Runnable.class));
        verify(f.scheduler, never()).runTask(any(Runnable.class));
        verify(f.nametagManager, never()).updateDisplay(any(Player.class), any(Player.class));
    }

    @Test
    void scheduledTaskShowsTheOwnerExactlyOnce() throws Exception {
        final Fixture f = new Fixture();
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.trackSpawn(f.user, OWNER_ID).run();
            f.runScheduled();
        }

        verify(f.nametagManager, times(1)).showTrackedDisplay(f.viewer, f.owner);
        verify(f.nametagManager, never()).updateDisplay(any(Player.class), any(Player.class));
    }

    @Test
    void ownerDestroyedBeforeTheTaskRunsIsNotShown() throws Exception {
        final Fixture f = new Fixture();
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.trackSpawn(f.user, OWNER_ID).run();
            f.manager.destroyed(f.user, OWNER_ID);
            f.runScheduled();
        }

        verify(f.nametagManager, never()).showTrackedDisplay(any(), any());
    }

    @Test
    void replacedViewerObjectIsNotShown() throws Exception {
        final Fixture f = new Fixture();
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.trackSpawn(f.user, OWNER_ID).run();
            when(f.playerListener.getPlayer(f.viewerId)).thenReturn(mock(Player.class));
            f.runScheduled();
        }

        verify(f.nametagManager, never()).showTrackedDisplay(any(), any());
    }

    private static final class Fixture {
        final PacketManager manager;
        final Map<User, PassengerState> connections = new ConcurrentHashMap<>();
        final NameTagManager nametagManager = mock(NameTagManager.class);
        final PlayerListener playerListener = mock(PlayerListener.class);
        final TaskScheduler scheduler = mock(TaskScheduler.class);
        final User user = mock(User.class);
        final Player viewer = mock(Player.class);
        final Player owner = mock(Player.class);
        final UUID viewerId = UUID.randomUUID();
        final UUID ownerId = UUID.randomUUID();

        Fixture() throws Exception {
            final UnlimitedNameTags plugin = mock(UnlimitedNameTags.class);
            final TrackerManager trackerManager = mock(TrackerManager.class);
            when(plugin.getNametagManager()).thenReturn(nametagManager);
            when(plugin.getPlayerListener()).thenReturn(playerListener);
            when(plugin.getTaskScheduler()).thenReturn(scheduler);
            when(plugin.getTrackerManager()).thenReturn(trackerManager);
            when(user.getUUID()).thenReturn(viewerId);
            when(user.getChannel()).thenReturn(new Object());
            when(viewer.getUniqueId()).thenReturn(viewerId);
            when(owner.getUniqueId()).thenReturn(ownerId);
            when(owner.getEntityId()).thenReturn(OWNER_ID);
            when(owner.isOnline()).thenReturn(true);
            when(playerListener.getPlayer(viewerId)).thenReturn(viewer);
            when(playerListener.getPlayer(ownerId)).thenReturn(owner);
            when(playerListener.getPlayerFromEntityId(OWNER_ID)).thenReturn(Optional.of(owner));

            final Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            manager = (PacketManager) ((Unsafe) unsafeField.get(null)).allocateInstance(PacketManager.class);
            set("plugin", plugin);
            set("connections", connections);
            set("levels", new ConcurrentHashMap<>());
            set("rowIds", ConcurrentHashMap.newKeySet());
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        MockedStatic<PacketEvents> mockPacketEvents() {
            final MockedStatic<PacketEvents> mocked = mockStatic(PacketEvents.class);
            final PacketEventsAPI api = mock(PacketEventsAPI.class);
            final PlayerManager playerManager = mock(PlayerManager.class);
            mocked.when(PacketEvents::getAPI).thenReturn(api);
            when(api.getPlayerManager()).thenReturn(playerManager);
            when(playerManager.getUser(viewer)).thenReturn(user);
            return mocked;
        }

        void runScheduled() {
            final ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler).runTask(any(Entity.class), task.capture());
            assertNotNull(task.getValue());
            task.getValue().run();
        }

        private void set(String name, Object value) throws Exception {
            final Field field = PacketManager.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(manager, value);
        }
    }
}
