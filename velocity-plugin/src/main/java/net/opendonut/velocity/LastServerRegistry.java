package net.opendonut.velocity;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which backend each player was last connected to, so a login can go straight there.
 *
 * <p>Without this, Velocity's default initial server is the first registered one, so a player who logged
 * off in the east is first connected to the west — which loads chunks around their logout position there —
 * and only then moved on. Remembering the last server avoids that detour entirely.
 *
 * <p>The registry survives a proxy restart: changes are flushed to a small properties file next to the
 * configuration, so a player who logs off in the east still logs back into the east after the proxy has
 * been down. Writes are batched — {@link #remember} only marks the registry dirty, and the plugin flushes
 * it on shutdown and on a short interval, which keeps a login burst from rewriting the file ten times.
 * Entries are never removed on disconnect — that is the point — and the map is capped so a long-lived
 * proxy cannot grow it without bound.
 */
final class LastServerRegistry {

	/** Upper bound on remembered players; beyond this, unknown players are simply not remembered. */
	static final int MAX_ENTRIES = 10_000;

	private final Map<UUID, String> lastServer = new ConcurrentHashMap<>();
	private final Path file;
	private boolean dirty;

	/**
	 * Creates the registry, loading anything a previous run wrote.
	 *
	 * @param file where the registry persists, in the plugin's data directory
	 */
	LastServerRegistry(Path file) {
		this.file = file;
		load();
	}

	/**
	 * Records where a player is now. The change reaches disk on the next {@link #flush()}.
	 *
	 * @param playerId the player
	 * @param serverName the server they connected to
	 */
	void remember(UUID playerId, String serverName) {
		if (serverName == null || serverName.isEmpty()) {
			return;
		}
		if (lastServer.size() >= MAX_ENTRIES && !lastServer.containsKey(playerId)) {
			return;
		}
		lastServer.put(playerId, serverName);
		dirty = true;
	}

	/**
	 * Looks up where a player was last connected.
	 *
	 * @param playerId the player
	 * @return the server name, or {@code null} when never seen
	 */
	String lookup(UUID playerId) {
		return lastServer.get(playerId);
	}

	/**
	 * Drops an entry, for tests and housekeeping. The change reaches disk on the next {@link #flush()}.
	 *
	 * @param playerId the player
	 */
	void forget(UUID playerId) {
		if (lastServer.remove(playerId) != null) {
			dirty = true;
		}
	}

	/** @return how many players are remembered */
	int size() {
		return lastServer.size();
	}

	/**
	 * Writes the registry to disk if anything changed since the last flush.
	 *
	 * <p>A failed write is swallowed: losing the file only means one login takes the detour this registry
	 * exists to avoid, and the next successful flush repairs it.
	 */
	void flush() {
		if (!dirty) {
			return;
		}
		Properties out = new Properties();
		for (Map.Entry<UUID, String> entry : lastServer.entrySet()) {
			out.setProperty(entry.getKey().toString(), entry.getValue());
		}
		try {
			if (file.getParent() != null) {
				Files.createDirectories(file.getParent());
			}
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				out.store(writer, "OpenDonut last-server registry: player uuid -> backend id");
			}
			dirty = false;
		} catch (IOException | RuntimeException e) {
			// Survivable by design; see the method comment.
		}
	}

	/**
	 * Reads the registry back, ignoring entries that are not a uuid-to-name pair.
	 */
	private void load() {
		if (!Files.exists(file)) {
			return;
		}
		Properties in = new Properties();
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			in.load(reader);
		} catch (IOException | RuntimeException e) {
			return;
		}
		for (String key : in.stringPropertyNames()) {
			try {
				lastServer.put(UUID.fromString(key), in.getProperty(key));
			} catch (RuntimeException ignored) {
				// A malformed key is skipped, never fatal.
			}
		}
	}
}
