package org.alexdev.unlimitednametags.listeners;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.protocol.player.User;
import org.alexdev.unlimitednametags.UnlimitedNameTags;
import org.alexdev.unlimitednametags.data.ConcurrentSetMultimap;
import org.alexdev.unlimitednametags.nametags.NameTagManager;
import org.alexdev.unlimitednametags.packet.PacketManager;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TrackerManagerHandleAddTest {

    @Test
    void unknownOwnerRecordsThePairButDoesNotTouchTheNametagManager() throws Exception {
        final Fixture f = new Fixture(false);
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.handleAdd(f.viewer, f.target);
        }

        assertTrue(f.manager.getTrackedPlayers(f.viewerId).contains(f.targetId));
        assertTrue(f.trackedBy.get(f.targetId).contains(f.viewerId));
        verifyNoInteractions(f.nametagManager);
    }

    @Test
    void knownOwnerShowsTheTrackedDisplayOnce() throws Exception {
        final Fixture f = new Fixture(true);
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.handleAdd(f.viewer, f.target);
        }

        assertTrue(f.manager.getTrackedPlayers(f.viewerId).contains(f.targetId));
        verify(f.nametagManager, times(1)).showTrackedDisplay(f.viewer, f.target);
        verifyNoMoreInteractions(f.nametagManager);
    }

    @Test
    void alreadyTrackedPairIsNotShownAgain() throws Exception {
        final Fixture f = new Fixture(true);
        try (MockedStatic<PacketEvents> ignored = f.mockPacketEvents()) {
            f.manager.handleAdd(f.viewer, f.target);
            f.manager.handleAdd(f.viewer, f.target);
        }

        verify(f.nametagManager, times(1)).showTrackedDisplay(f.viewer, f.target);
    }

    private static final class Fixture {
        final TrackerManager manager;
        final NameTagManager nametagManager = mock(NameTagManager.class);
        final ConcurrentSetMultimap<UUID, UUID> trackedBy = new ConcurrentSetMultimap<>();
        final Player viewer = mock(Player.class);
        final Player target = mock(Player.class);
        final UUID viewerId = UUID.randomUUID();
        final UUID targetId = UUID.randomUUID();
        final User user = mock(User.class);

        Fixture(boolean ownerKnown) throws Exception {
            final UnlimitedNameTags plugin = mock(UnlimitedNameTags.class);
            final PacketManager packetManager = mock(PacketManager.class);
            when(plugin.getNametagManager()).thenReturn(nametagManager);
            when(plugin.getPacketManager()).thenReturn(packetManager);
            when(packetManager.knowsOwner(user, target)).thenReturn(ownerKnown);
            when(viewer.getUniqueId()).thenReturn(viewerId);
            when(target.getUniqueId()).thenReturn(targetId);

            final Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            final TrackerManager allocated =
                    (TrackerManager) ((Unsafe) unsafeField.get(null)).allocateInstance(TrackerManager.class);
            set(allocated, "plugin", plugin);
            set(allocated, "trackingVetoes", new ConcurrentSetMultimap<UUID, UUID>());
            set(allocated, "trackedPlayers", new ConcurrentSetMultimap<UUID, UUID>());
            set(allocated, "trackedBy", trackedBy);
            manager = spy(allocated);
            // PotionEffectType needs a running server to initialise; invisibility is not under test here.
            doReturn(false).when(manager).isInvisible(any());
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        MockedStatic<PacketEvents> mockPacketEvents() {
            final MockedStatic<PacketEvents> mocked = mockStatic(PacketEvents.class);
            final PacketEventsAPI api = mock(PacketEventsAPI.class);
            final PlayerManager playerManager = mock(PlayerManager.class);
            mocked.when(PacketEvents::getAPI).thenReturn(api);
            when(api.getPlayerManager()).thenReturn(playerManager);
            when(playerManager.getUser(any())).thenReturn(user);
            return mocked;
        }

        private static void set(TrackerManager manager, String name, Object value) throws Exception {
            final Field field = TrackerManager.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(manager, value);
        }
    }
}
