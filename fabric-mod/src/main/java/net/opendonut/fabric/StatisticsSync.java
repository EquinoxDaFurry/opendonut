package net.opendonut.fabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatType;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;

import org.slf4j.Logger;

import net.opendonut.common.bridge.BridgeMessage;
import net.opendonut.common.model.OpenDonutConfig;
import net.opendonut.common.model.PlayerDataSettings;

/**
 * The backend's half of statistics synchronisation: statistics live in a per-player JSON file in each
 * backend's world folder ({@code players/stats/<uuid>.json}), not in the player data, so they travel as
 * their own payload through the proxy's store — exactly like {@link AdvancementSync}.
 *
 * <h2>Flow</h2>
 * <ul>
 *   <li><strong>Load:</strong> on join, right after the advancement load request on the same connection, the
 *       backend asks the proxy for the stored payload. The answer is applied to the player's live counters
 *       <em>and</em> written to the local file, so the statistics screen is correct immediately and the next
 *       save persists the merged view;</li>
 *   <li><strong>Save:</strong> on the periodic tick, on disconnect, and on the proxy's flush before a
 *       transfer, the live counters are flushed to the local file (the same call vanilla makes at logout),
 *       the file is read and sent with the current revision as its base — the store applies it
 *       compare-and-set, exactly like player data and advancements.</li>
 * </ul>
 *
 * <h2>Why the live counters must be applied, not just the file</h2>
 * Vanilla rewrites the statistics file from the live counters at logout. Writing only the file and leaving
 * the counters alone would mean that write — and every periodic save — replaces the freshly loaded network
 * progress with this server's own stale view. Applying the counters is what makes the loaded payload the
 * baseline the session builds on.
 *
 * <p>Unknown statistic keys are skipped rather than fatal: a datapack-provided custom stat the parser cannot
 * resolve must not stop the rest of the progress from applying, and the file write still carries it.
 *
 * <p>Gated on {@code player-data.enabled} and {@code player-data.sync-statistics} and a working bridge;
 * when any is off the local files simply stay local, which is the behaviour of older builds.
 *
 * <p>Everything here runs on the Minecraft server thread, so the plain map is safe.
 */
final class StatisticsSync {

	/** What is stored for a player who has never earned anything: an empty statistics object. */
	private static final byte[] EMPTY_JSON = "{}".getBytes(StandardCharsets.UTF_8);

	private final MinecraftServer server;
	private final PlayerDataSettings settings;
	private final BackendBridge bridge;
	private final String serverId;
	private final Logger logger;

	private final Map<UUID, Long> revisions = new HashMap<>();
	private long lastPeriodicSaveMillis;
	private long savesSent;
	private long savesRefused;
	private long loadsApplied;

	/**
	 * Creates the synchroniser when the configuration enables it.
	 *
	 * @param server the running server
	 * @param config the configuration
	 * @param bridge the bridge, or {@code null} when it could not be set up
	 * @param serverId this backend's id
	 * @param logger the server logger
	 * @return the synchroniser, or empty when statistics sync is off or the bridge is unavailable
	 */
	static Optional<StatisticsSync> create(
			MinecraftServer server, OpenDonutConfig config, BackendBridge bridge, String serverId, Logger logger) {
		if (!config.playerData().enabled() || !config.playerData().syncStatistics()) {
			return Optional.empty();
		}
		if (bridge == null) {
			logger.error("OpenDonut: player-data.sync-statistics is on but the bridge is not up, so "
					+ "statistics cannot be synchronised. Fix the bridge findings above, or set "
					+ "player-data.sync-statistics: false.");
			return Optional.empty();
		}
		StatisticsSync sync = new StatisticsSync(server, config.playerData(), bridge, serverId, logger);
		logger.info("OpenDonut: statistics sync ready on this backend — saves on transfer, disconnect and "
				+ "every {} s", sync.settings.syncIntervalSeconds());
		return Optional.of(sync);
	}

	private StatisticsSync(
			MinecraftServer server, PlayerDataSettings settings, BackendBridge bridge, String serverId,
			Logger logger) {
		this.server = server;
		this.settings = settings;
		this.bridge = bridge;
		this.serverId = serverId;
		this.logger = logger;
	}

	/**
	 * A player joined: ask the proxy for their stored statistics progress.
	 *
	 * @param player the player
	 */
	void onPlayerJoin(ServerPlayer player) {
		revisions.put(player.getUUID(), 0L);
		bridge.send(player, BackendBridge.statisticsLoadRequest(player, serverId));
	}

	/**
	 * A player disconnected: save their statistics one last time, then forget the revision.
	 *
	 * @param player the player
	 */
	void onPlayerDisconnect(ServerPlayer player) {
		saveNow(player, "disconnect");
		revisions.remove(player.getUUID());
	}

	/**
	 * Periodic save for every online player, at {@code player-data.sync-interval-seconds}.
	 *
	 * @param server the running server
	 */
	void tick(MinecraftServer server) {
		int intervalSeconds = settings.syncIntervalSeconds();
		if (intervalSeconds <= 0) {
			return;
		}
		long now = System.currentTimeMillis();
		if (now - lastPeriodicSaveMillis < settings.syncIntervalMillis()) {
			return;
		}
		lastPeriodicSaveMillis = now;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			saveNow(player, "periodic");
		}
	}

	/**
	 * The proxy demanded a save before moving the player.
	 *
	 * @param request the flush request
	 */
	void onFlushRequest(BridgeMessage.PlayerDataFlushRequest request) {
		if (!request.fromServerId().equals(serverId)) {
			logger.warn("OpenDonut: a flush request for {} says it is from '{}' but this server is '{}'; "
					+ "ignoring it", request.playerId(), request.fromServerId(), serverId);
			return;
		}
		ServerPlayer player = server.getPlayerList().getPlayer(request.playerId());
		if (player == null) {
			logger.warn("OpenDonut: cannot flush the statistics of {} — they are not on this server any "
					+ "more", request.playerId());
			return;
		}
		saveNow(player, "flush requested by the proxy before the move to '" + request.toServerId() + "'");
	}

	/**
	 * The proxy answered a load request: apply the payload to the live counters, write it to the local
	 * file, and log the result.
	 *
	 * @param response the response
	 */
	void onLoadResponse(BridgeMessage.StatisticsLoadResponse response) {
		revisions.put(response.playerId(), response.revision());
		if (!response.present()) {
			logger.info("OpenDonut: the proxy has no stored statistics for {} yet ({}); keeping the local "
					+ "file", response.playerId(), response.detail());
			return;
		}
		Path file = statisticsFile(response.playerId());
		ServerPlayer player = server.getPlayerList().getPlayer(response.playerId());
		if (player != null) {
			applyToLiveCounters(player, response.payload());
		}
		try {
			Files.createDirectories(file.getParent());
			Files.write(file, response.payload());
		} catch (IOException | RuntimeException e) {
			logger.error("OpenDonut: could not write the stored statistics of {} to {}: {}",
					response.playerId(), file, e.toString(), e);
			return;
		}
		loadsApplied++;
		if (player == null) {
			// The file is written, so the next join on this server reads it.
			logger.info("OpenDonut: stored the statistics of {} ({} bytes, revision {}) to disk, but they "
					+ "are not online to apply", response.playerId(), response.payload().length,
					response.revision());
		} else {
			logger.info("OpenDonut: applied the stored statistics of {} ({} bytes, revision {})",
					player.getName().getString(), response.payload().length, response.revision());
		}
	}

	/**
	 * The proxy reported the outcome of a save.
	 *
	 * @param result the result
	 */
	void onSaveResult(BridgeMessage.StatisticsSaveResult result) {
		if (result.accepted()) {
			revisions.put(result.playerId(), result.revision());
			logger.debug("OpenDonut: the proxy stored the statistics of {} as revision {}",
					result.playerId(), result.revision());
		} else {
			savesRefused++;
			logger.warn("OpenDonut: the proxy refused the statistics of {} (revision {}): {}",
					result.playerId(), result.revision(), result.detail());
		}
	}

	/**
	 * Saves a player's statistics: flush the live counters to the local file, read the file, and send it to
	 * the proxy with the current revision as the compare-and-set base.
	 *
	 * @param player the player
	 * @param why why the save happens, for the log
	 */
	private void saveNow(ServerPlayer player, String why) {
		try {
			// The same flush vanilla performs at logout; without it the file on disk trails the session.
			player.getStats().save();
		} catch (RuntimeException e) {
			logger.warn("OpenDonut: could not flush the statistics of {} to disk first: {}",
					player.getName().getString(), e.toString());
		}
		Path file = statisticsFile(player.getUUID());
		byte[] payload;
		try {
			payload = Files.exists(file) ? Files.readAllBytes(file) : EMPTY_JSON;
		} catch (IOException | RuntimeException e) {
			logger.error("OpenDonut: could not read the statistics file of {} for {}: {}",
					player.getName().getString(), why, e.toString(), e);
			return;
		}
		if (payload.length > settings.maxPayloadBytes()) {
			logger.error("OpenDonut: the statistics of {} are {} bytes, over the configured limit of {}; "
					+ "they were NOT saved ({})", player.getName().getString(), payload.length,
					settings.maxPayloadBytes(), why);
			return;
		}
		long baseRevision = revisions.getOrDefault(player.getUUID(), 0L);
		if (bridge.send(player,
				BackendBridge.statisticsSaveRequest(player.getUUID(), serverId, baseRevision, payload))) {
			savesSent++;
			logger.debug("OpenDonut: sent the statistics of {} to the proxy ({} bytes, base revision {}, "
					+ "{})", player.getName().getString(), payload.length, baseRevision, why);
		}
	}

	/**
	 * Applies a stored statistics payload to a player's live counters, so the session continues from the
	 * network's progress instead of from this server's stale local view.
	 *
	 * <p>The payload is the JSON vanilla writes; its entries are grouped by stat type id. Every unknown or
	 * unresolvable key is skipped: a statistic this build cannot name must not prevent the rest from
	 * applying, and the file write in {@link #onLoadResponse} still carries it verbatim.
	 *
	 * @param player the player
	 * @param payload the stored statistics JSON bytes
	 */
	private void applyToLiveCounters(ServerPlayer player, byte[] payload) {
		try {
			JsonObject root = JsonParser.parseString(new String(payload, StandardCharsets.UTF_8))
					.getAsJsonObject();
			// Accept both shapes: some formats wrap the groups in a "stats" object, some do not.
			JsonObject groups = root.has("stats") && root.get("stats").isJsonObject()
					? root.getAsJsonObject("stats") : root;

			HolderGetter<Block> blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);
			HolderGetter<Item> items = server.registryAccess().lookupOrThrow(Registries.ITEM);
			HolderGetter<EntityType<?>> entities = server.registryAccess().lookupOrThrow(Registries.ENTITY_TYPE);

			// Each group is isolated: one statistic the parser cannot resolve must not cost the player the
			// rest of their progress, and the file write still carries everything for the next login.
			safely(player, "mined", () -> applyGroup(player, groups, "minecraft:mined", Stats.BLOCK_MINED,
					id -> element(blocks, Registries.BLOCK, id)));
			safely(player, "crafted", () -> applyGroup(player, groups, "minecraft:crafted", Stats.ITEM_CRAFTED,
					id -> element(items, Registries.ITEM, id)));
			safely(player, "used", () -> applyGroup(player, groups, "minecraft:used", Stats.ITEM_USED,
					id -> element(items, Registries.ITEM, id)));
			safely(player, "broken", () -> applyGroup(player, groups, "minecraft:broken", Stats.ITEM_BROKEN,
					id -> element(items, Registries.ITEM, id)));
			safely(player, "picked_up", () -> applyGroup(player, groups, "minecraft:picked_up",
					Stats.ITEM_PICKED_UP, id -> element(items, Registries.ITEM, id)));
			safely(player, "dropped", () -> applyGroup(player, groups, "minecraft:dropped", Stats.ITEM_DROPPED,
					id -> element(items, Registries.ITEM, id)));
			safely(player, "killed", () -> applyGroup(player, groups, "minecraft:killed", Stats.ENTITY_KILLED,
					id -> element(entities, Registries.ENTITY_TYPE, id)));
			safely(player, "killed_by", () -> applyGroup(player, groups, "minecraft:killed_by",
					Stats.ENTITY_KILLED_BY, id -> element(entities, Registries.ENTITY_TYPE, id)));
			safely(player, "custom", () -> applyGroup(player, groups, "minecraft:custom", Stats.CUSTOM,
					StatisticsSync::knownCustomStat));
		} catch (RuntimeException e) {
			// A payload that is not the shape we expect must never break the join; the file write still
			// carries it, so the progress is not lost — it applies at the next login instead.
			logger.warn("OpenDonut: could not apply the stored statistics of {} to the live counters; they "
					+ "will apply at the next login instead", player.getName().getString(), e);
		}
	}

	/**
	 * Runs one group's apply, logging a failure with its stack trace instead of aborting the rest.
	 *
	 * @param player the player, for the log
	 * @param group the group name, for the log
	 * @param apply the group apply
	 */
	private void safely(ServerPlayer player, String group, Runnable apply) {
		try {
			apply.run();
		} catch (RuntimeException e) {
			logger.warn("OpenDonut: could not apply the '{}' statistics group of {}; the group applies at "
					+ "the next login instead", group, player.getName().getString(), e);
		}
	}

	/**
	 * Applies one stat-type group ({@code "minecraft:mined"} and friends) to a player's counters.
	 *
	 * @param player the player
	 * @param groups the whole statistics object
	 * @param groupKey the stat-type id whose entries to apply
	 * @param type the matching stat type
	 * @param resolver resolves an element id from the payload to the element the stat is keyed by
	 * @param <T> the element type the stat is keyed by
	 */
	private static <T> void applyGroup(
			ServerPlayer player, JsonObject groups, String groupKey, StatType<T> type,
			Function<Identifier, T> resolver) {
		JsonElement group = groups.get(groupKey);
		if (group == null || !group.isJsonObject()) {
			return;
		}
		for (Map.Entry<String, JsonElement> entry : group.getAsJsonObject().entrySet()) {
			Identifier id = Identifier.tryParse(entry.getKey());
			if (id == null || !entry.getValue().isJsonPrimitive()) {
				continue;
			}
			T element = resolver.apply(id);
			if (element == null) {
				continue;
			}
			Stat<T> stat = type.get(element);
			player.getStats().setValue(player, stat, entry.getValue().getAsInt());
		}
	}

	/**
	 * Resolves a registry element by id, through the same holder lookup the portal replication uses.
	 *
	 * @param registry the holder lookup for the registry
	 * @param key the registry's key, used to build the resource key
	 * @param id the element id from the payload
	 * @param <T> the element type
	 * @return the element, or {@code null} when the payload names something this build does not know
	 */
	private static <T> T element(HolderGetter<T> registry, ResourceKey<? extends Registry<T>> key,
			Identifier id) {
		return registry.get(ResourceKey.create(key, id))
				.map(holder -> holder.value())
				.orElse(null);
	}

	/**
	 * Resolves a custom statistic id ({@code "minecraft:deaths"} and friends) to the element the custom
	 * stat type is keyed by — which in this version is the id itself ({@code Stats.CUSTOM} is a
	 * {@code StatType<Identifier>}). The membership test mirrors exactly what {@code StatType.get} will
	 * do internally ({@code getRegistry().getKey(element)}), so an id the stat type cannot name resolves
	 * to nothing here and is skipped rather than throwing inside the stat type.
	 *
	 * @param id the stat id from the payload
	 * @return the id, or {@code null} when this stat type does not know it
	 */
	private static Identifier knownCustomStat(Identifier id) {
		return Stats.CUSTOM.getRegistry().getKey(id) != null ? id : null;
	}

	/**
	 * The local statistics file of a player.
	 *
	 * @param playerId the player
	 * @return {@code <world>/players/stats/<uuid>.json} — the sibling of the advancements path vanilla uses
	 */
	private Path statisticsFile(UUID playerId) {
		// The stats directory is the sibling of the advancements directory under the per-player data root.
		// Derived from the advancements constant rather than a second constant so both paths move together
		// if Minecraft relocates the per-player layout again.
		return server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).getParent().resolve("stats")
				.resolve(playerId + ".json");
	}

	/**
	 * Renders the synchroniser for {@code /opendonut}.
	 *
	 * @return a one-line description
	 */
	String describe() {
		return savesSent + " save(s) sent, " + savesRefused + " refused, " + loadsApplied
				+ " load(s) applied, " + revisions.size() + " tracked player(s)";
	}
}
