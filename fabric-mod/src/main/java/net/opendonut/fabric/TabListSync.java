package net.opendonut.fabric;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;

import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.GameType;

import org.slf4j.Logger;

import net.opendonut.common.bridge.BridgeMessage;
import net.opendonut.common.bridge.BridgeMessage.PlayerListEntry;

/**
 * The backend's half of tab-list synchronisation: the proxy pushes the list of everyone on the network
 * after every membership change, and this class makes the players who are on <em>other</em> backends show
 * up in the local tab list.
 *
 * <h2>How a remote player is shown</h2>
 * The vanilla tab-list packet can only be built from real {@link ServerPlayer}s, so each remote player
 * gets a lightweight, never-spawned one: constructed with their profile, given a connection that is never
 * used (its latency reads 0, which renders as full bars), and fed to the standard packet constructor. The
 * entry is listed with the player's real name and skin; they are not entities in the world and cannot be
 * interacted with — the tab list is the only place they exist.
 *
 * <h2>Reconciliation, not deltas</h2>
 * Every {@code PLAYER_LIST} frame carries the complete network state, and this class diffs it against what
 * it has already added: new players get entries, gone players get removed, and the backend's own players
 * are never touched (they are real entities here). A full snapshot is idempotent and self-healing — a
 * backend that missed a push simply converges on the next one.
 *
 * <p>The fake players are tracked and discarded when their entry goes; nothing is registered with the
 * world, so there is nothing to clean up beyond the tab entry itself.
 *
 * <p>Everything here runs on the Minecraft server thread, so the plain map is safe.
 */
final class TabListSync {

	private final MinecraftServer server;
	private final Logger logger;
	private long updatesApplied;
	private long pushesIgnored;

	/** The remote tab entries currently shown, keyed by player id. */
	private final Map<UUID, GameProfile> remoteEntries = new HashMap<>();

	/**
	 * Creates the synchroniser when the bridge is up.
	 *
	 * @param server the running server
	 * @param bridge the bridge, or {@code null} when it could not be set up
	 * @param logger the server logger
	 * @return the synchroniser, or empty when the bridge is unavailable
	 */
	static Optional<TabListSync> create(MinecraftServer server, BackendBridge bridge, Logger logger) {
		if (bridge == null) {
			return Optional.empty();
		}
		TabListSync sync = new TabListSync(server, logger);
		logger.info("OpenDonut: tab list sync active — players on other backends are shown in the tab list");
		return Optional.of(sync);
	}

	private TabListSync(MinecraftServer server, Logger logger) {
		this.server = server;
		this.logger = logger;
	}

	/**
	 * The proxy pushed the network player list: reconcile the local tab list against it.
	 *
	 * @param list the snapshot
	 */
	void onPlayerList(BridgeMessage.PlayerList list) {
		Set<UUID> local = new HashSet<>();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			local.add(player.getUUID());
		}

		// The desired remote set: everyone on the network who is not on this backend.
		Map<UUID, GameProfile> desired = new HashMap<>();
		for (PlayerListEntry entry : list.entries()) {
			if (local.contains(entry.playerId())) {
				continue;
			}
			desired.put(entry.playerId(), profileOf(entry));
		}

		List<UUID> toRemove = new ArrayList<>();
		for (UUID tracked : new ArrayList<>(remoteEntries.keySet())) {
			if (local.contains(tracked)) {
				// This player is a real entity on this backend now (they transferred in). Their tab entry
				// is the real one; sending a REMOVE would make every client despawn their body — the
				// classic "player went invisible" bug. Drop the fake entry silently instead.
				remoteEntries.remove(tracked);
			} else if (!desired.containsKey(tracked)) {
				toRemove.add(tracked);
			}
		}
		List<UUID> toAdd = new ArrayList<>();
		for (Map.Entry<UUID, GameProfile> entry : desired.entrySet()) {
			if (!remoteEntries.containsKey(entry.getKey())) {
				toAdd.add(entry.getKey());
			}
		}

		for (UUID removed : toRemove) {
			remoteEntries.remove(removed);
		}
		for (UUID added : toAdd) {
			remoteEntries.put(added, desired.get(added));
		}

		if (!toRemove.isEmpty()) {
			ClientboundPlayerInfoRemovePacket packet = new ClientboundPlayerInfoRemovePacket(toRemove);
			broadcast(packet);
			updatesApplied++;
		}
		if (!toAdd.isEmpty()) {
			List<ServerPlayer> fakes = new ArrayList<>(toAdd.size());
			for (UUID added : toAdd) {
				fakes.add(fakePlayerFor(desired.get(added)));
			}
			ClientboundPlayerInfoUpdatePacket packet = new ClientboundPlayerInfoUpdatePacket(
					EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
							ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
							ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
							ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY),
					fakes);
			broadcast(packet);
			updatesApplied++;
		}
		if (toAdd.isEmpty() && toRemove.isEmpty()) {
			pushesIgnored++;
		} else {
			logger.info("OpenDonut: tab list reconciled — {} added, {} removed, {} remote player(s) shown",
					toAdd.size(), toRemove.size(), remoteEntries.size());
		}
	}

	/**
	 * A player finished joining this backend: drop any fake entry for them silently. They are a real
	 * entity here now; the push that removes them from the remote set may still be in flight, and the
	 * local check in {@link #onPlayerList} covers it — this is the belt to that brace.
	 *
	 * @param player the player
	 */
	void onPlayerJoin(ServerPlayer player) {
		if (remoteEntries.remove(player.getUUID()) != null) {
			logger.debug("OpenDonut: dropped the remote tab entry of {} — they are real on this backend now",
					player.getName().getString());
		}
	}

	/**
	 * Builds the profile a tab entry is shown with: the player's name and, when the proxy could see one,
	 * their signed textures property so the entry has the right skin.
	 *
	 * @param entry the wire entry
	 * @return the profile
	 */
	private static GameProfile profileOf(PlayerListEntry entry) {
		// The properties are put into the multimap BEFORE the PropertyMap is built: the constructor may
		// wrap its argument read-only, and a tab entry is never edited after creation anyway.
		com.google.common.collect.HashMultimap<String, Property> properties =
				com.google.common.collect.HashMultimap.create();
		if (!entry.textures().isEmpty()) {
			properties.put("textures", new Property("textures", entry.textures()));
		}
		return new GameProfile(entry.playerId(), entry.name(), new PropertyMap(properties));
	}

	/**
	 * Builds the never-spawned player a tab entry is constructed from.
	 *
	 * <p>The connection is real but never attached to any network: its latency reads 0, which the tab list
	 * renders as full bars. Nothing of this player is registered with the world; it exists so the vanilla
	 * packet constructor has something to read.
	 *
	 * @param profile the player's profile
	 * @return the inert player
	 */
	private ServerPlayer fakePlayerFor(GameProfile profile) {
		ServerPlayer fake = new ServerPlayer(server, level(), profile, ClientInformation.createDefault());
		fake.setGameMode(GameType.SURVIVAL);
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
		fake.connection = new ServerGamePacketListenerImpl(server, connection, fake, cookie);
		return fake;
	}

	/** @return the level fake players are constructed in (they are never added to it) */
	private ServerLevel level() {
		return server.overworld();
	}

	/**
	 * Sends a tab-list packet to every local player.
	 *
	 * @param packet the packet
	 */
	private void broadcast(Object packet) {
		// ClientboundPlayerInfoUpdatePacket and ClientboundPlayerInfoRemovePacket share no common
		// supertype worth naming here beyond Packet; the mod's own code sends both the same way.
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			try {
				player.connection.send((net.minecraft.network.protocol.Packet<?>) packet);
			} catch (RuntimeException e) {
				logger.warn("OpenDonut: could not send a tab-list packet to {}: {}",
						player.getName().getString(), e.toString());
			}
		}
	}

	/**
	 * Whether a player with this username is currently shown here as a remote tab entry — that is, they are
	 * on the network but not on this backend.
	 *
	 * <p>This is the oracle the join/leave suppression uses: a "joined the game" broadcast whose subject is
	 * a remote entry is a transfer arrival, not a login, and can be silenced before it is sent.
	 *
	 * @param name the username from the broadcast component
	 * @return {@code true} when the name belongs to a shown remote entry
	 */
	boolean isRemoteName(String name) {
		if (name == null || name.isEmpty()) {
			return false;
		}
		for (GameProfile profile : remoteEntries.values()) {
			if (profile.name().equals(name)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The backend stopped: drop the tracked entries so a restart starts clean.
	 */
	void stop() {
		remoteEntries.clear();
	}

	/**
	 * Renders the synchroniser for {@code /opendonut}.
	 *
	 * @return a one-line description
	 */
	String describe() {
		return remoteEntries.size() + " remote player(s) shown, " + updatesApplied
				+ " update(s) applied, " + pushesIgnored + " push(es) with no change";
	}
}
