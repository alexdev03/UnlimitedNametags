package org.alexdev.unlimitednametags.listeners;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import lombok.Getter;
import org.alexdev.unlimitednametags.UnlimitedNameTags;
import org.alexdev.unlimitednametags.data.ConcurrentSetMultimap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class TrackerManager {

    private final UnlimitedNameTags plugin;
    private final ConcurrentSetMultimap<UUID, UUID> trackingVetoes = new ConcurrentSetMultimap<>();

    /**
     * Map associating a player (key) with the players they are tracking (value).
     * A -> [B, C] means A sees B and C.
     */
    @Getter
    private final ConcurrentSetMultimap<UUID, UUID> trackedPlayers;

    /**
     * Reverse map associating a player (key) with those who are tracking them
     * (value).
     * B -> [A] means B is seen by A.
     * Used to optimize reverse lookups.
     */
    private final ConcurrentSetMultimap<UUID, UUID> trackedBy;

    public TrackerManager(UnlimitedNameTags plugin) {
        this.plugin = plugin;
        this.trackedPlayers = new ConcurrentSetMultimap<>();
        this.trackedBy = new ConcurrentSetMultimap<>();
        loadTracker();
    }

    private void loadTracker() {
        // Existing nearby entities are not evidence of a client-side player spawn.
        Bukkit.getOnlinePlayers().forEach(target -> target.getTrackedBy().forEach(viewer -> {
            trackedPlayers.put(viewer.getUniqueId(), target.getUniqueId());
            trackedBy.put(target.getUniqueId(), viewer.getUniqueId());
        }));
    }

    public boolean isTrackingVetoed(UUID viewer, UUID owner) {
        return trackingVetoes.containsEntry(viewer, owner);
    }

    public void setTrackingVeto(Player viewer, Player owner, boolean veto) {
        if (veto) {
            trackingVetoes.put(viewer.getUniqueId(), owner.getUniqueId());
            removePlayerInternal(viewer, owner);
        } else {
            trackingVetoes.remove(viewer.getUniqueId(), owner.getUniqueId());
        }
    }

    public void onDisable() {
        trackedPlayers.clear();
        trackedBy.clear();
        trackingVetoes.clear();
    }

    /**
     * Handles adding a target to a player's tracking list.
     * Updates both direct and reverse maps.
     *
     * @param player The observer player.
     * @param target The target player being observed.
     */
    public void handleAdd(@NotNull Player player, @NotNull Player target) {
        if (isTrackingVetoed(player.getUniqueId(), target.getUniqueId())) return;
        if (player.hasMetadata("NPC") || target.hasMetadata("NPC"))
            return;
        if (isInvisible(target))
            return;

        if (trackedPlayers.containsEntry(player.getUniqueId(), target.getUniqueId())) {
            return;
        }

        trackedPlayers.put(player.getUniqueId(), target.getUniqueId());
        trackedBy.put(target.getUniqueId(), player.getUniqueId());

        // Until the owner SPAWN reaches this viewer an early show is refused by the platform eligibility gate;
        // PacketManager.trackSpawn shows once the spawn was sent.
        final User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
        if (!plugin.getPacketManager().knowsOwner(user, target)) {
            return;
        }

        plugin.getNametagManager().showTrackedDisplay(player, target);
    }

    // Package-private seam: PotionEffectType cannot be initialised without a running server.
    boolean isInvisible(@NotNull Player target) {
        return target.hasPotionEffect(org.bukkit.potion.PotionEffectType.INVISIBILITY);
    }

    /**
     * Removes tracking between two players.
     *
     * @param player The observer player.
     * @param target The target player being observed.
     */
    public void handleRemove(@NotNull Player player, @NotNull Player target) {
        trackingVetoes.remove(player.getUniqueId(), target.getUniqueId());
        removePlayerInternal(player, target);
    }

    private void removePlayerInternal(@NotNull Player player, @NotNull Player target) {
        trackedPlayers.remove(player.getUniqueId(), target.getUniqueId());
        trackedBy.remove(target.getUniqueId(), player.getUniqueId());
        plugin.getNametagManager().removeDisplay(player, target);
    }

    /**
     * Handles a player quitting the server.
     * Efficiently cleans up all references in both maps.
     *
     * @param player The player who is quitting.
     */
    public void handleQuit(@NotNull Player player) {
        UUID quittingUuid = player.getUniqueId();
        trackingVetoes.removeAll(quittingUuid);
        trackingVetoes.keySet().forEach(viewer -> trackingVetoes.remove(viewer, quittingUuid));

        // 1. Remove the player from the lists of those who were watching them.
        // trackedBy.removeAll returns who was watching the quitting player.
        Set<UUID> watchers = trackedBy.removeAll(quittingUuid);
        if (watchers != null) {
            for (UUID watcherUuid : watchers) {
                trackedPlayers.remove(watcherUuid, quittingUuid);
            }
        }

        // 2. Remove the lists of players the quitting player was watching.
        // trackedPlayers.removeAll returns who the quitting player was watching.
        Set<UUID> targets = trackedPlayers.removeAll(quittingUuid);
        if (targets != null) {
            for (UUID targetUuid : targets) {
                trackedBy.remove(targetUuid, quittingUuid);
            }
        }
    }

    /**
     * Forces removal of all targets tracked by a specific player.
     * Useful during world changes or distant teleports.
     *
     * @param player The player to reset.
     */
    public void forceUntrack(@NotNull Player player) {
        Set<UUID> tracked = trackedPlayers.get(player.getUniqueId());
        if (tracked == null || tracked.isEmpty())
            return;

        // Copy to avoid ConcurrentModification during iteration if necessary,
        // although removePlayerInternal handles concurrency.
        Set<UUID> targetsSnapshot = new HashSet<>(tracked);

        Map<UUID, Player> onlinePlayers = plugin.getPlayerListener().getOnlinePlayers();

        for (UUID targetUuid : targetsSnapshot) {
            Player target = onlinePlayers.get(targetUuid);
            if (target != null) {
                removePlayerInternal(player, target);
            }
        }
    }

    public void reconcileTrackedState(@NotNull Player player) {
        final Map<UUID, Player> onlinePlayers = plugin.getPlayerListener().getOnlinePlayers();
        final UUID playerId = player.getUniqueId();

        final Set<UUID> currentTargets = new HashSet<>();
        for (Player target : onlinePlayers.values()) {
            if (target.equals(player)) {
                continue;
            }
            if (target.getTrackedBy().contains(player)
                    && !isTrackingVetoed(playerId, target.getUniqueId())) {
                currentTargets.add(target.getUniqueId());
            }
        }

        final Set<UUID> cachedTargets = new HashSet<>(trackedPlayers.get(playerId));
        final Set<UUID> targetsToRemove = new HashSet<>(cachedTargets);
        targetsToRemove.removeAll(currentTargets);
        final Set<UUID> targetsToAdd = new HashSet<>(currentTargets);
        targetsToAdd.removeAll(cachedTargets);

        for (UUID targetId : targetsToRemove) {
            final Player target = onlinePlayers.get(targetId);
            if (target != null) {
                removePlayerInternal(player, target);
            }
        }
        for (UUID targetId : targetsToAdd) {
            final Player target = onlinePlayers.get(targetId);
            if (target != null) {
                handleAdd(player, target);
            }
        }

        final Set<UUID> currentViewers = player.getTrackedBy().stream()
                .map(Player::getUniqueId)
                .filter(viewerId -> !viewerId.equals(playerId) && !isTrackingVetoed(viewerId, playerId))
                .collect(java.util.stream.Collectors.toSet());
        final Set<UUID> cachedViewers = new HashSet<>(trackedBy.get(playerId));
        final Set<UUID> viewersToRemove = new HashSet<>(cachedViewers);
        viewersToRemove.removeAll(currentViewers);
        final Set<UUID> viewersToAdd = new HashSet<>(currentViewers);
        viewersToAdd.removeAll(cachedViewers);

        for (UUID viewerId : viewersToRemove) {
            final Player viewer = onlinePlayers.get(viewerId);
            if (viewer != null) {
                removePlayerInternal(viewer, player);
            }
        }
        for (UUID viewerId : viewersToAdd) {
            final Player viewer = onlinePlayers.get(viewerId);
            if (viewer != null) {
                handleAdd(viewer, player);
            }
        }
    }

    /**
     * Retrieves the list of players currently tracking the specified target.
     * Uses the reverse map for O(1) performance.
     *
     * @param target The target player.
     * @return List of players seeing the target.
     */
    @NotNull
    public List<Player> getWhoTracks(@NotNull Player target) {
        final List<Player> trackers = new ArrayList<>();
        final Map<UUID, Player> onlinePlayers = plugin.getPlayerListener().getOnlinePlayers();

        Set<UUID> trackerUuids = trackedBy.get(target.getUniqueId());
        if (trackerUuids != null) {
            for (UUID uuid : trackerUuids) {
                Player p = onlinePlayers.get(uuid);
                if (p != null) {
                    trackers.add(p);
                }
            }
        }
        return trackers;
    }

    /**
     * Retrieves the UUIDs of players that the specified tracker is observing.
     *
     * @param uuid UUID of the tracker.
     * @return Set of UUIDs of the targets.
     */
    public Set<UUID> getTrackedPlayers(@NotNull UUID uuid) {
        return trackedPlayers.get(uuid);
    }
}
