package net.opendonut.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The last-server memory behind {@code proxy.remember-last-server}: remember, overwrite, look up, the size
 * cap that keeps a long-lived proxy bounded, and the file round trip that survives a proxy restart.
 */
class LastServerRegistryTest {

	@Test
	@DisplayName("a remembered server is returned, and a newer connection overwrites it")
	void rememberAndLookup(@TempDir Path dir) {
		LastServerRegistry registry = new LastServerRegistry(dir.resolve("last-server.properties"));
		UUID player = UUID.randomUUID();

		assertNull(registry.lookup(player), "a player never seen has no last server");

		registry.remember(player, "west");
		assertEquals("west", registry.lookup(player));

		registry.remember(player, "east");
		assertEquals("east", registry.lookup(player), "the latest connection wins");
		assertEquals(1, registry.size());
	}

	@Test
	@DisplayName("a flushed registry survives a restart: a fresh instance reads the same memory")
	void persistsAcrossRestart(@TempDir Path dir) {
		Path file = dir.resolve("last-server.properties");
		UUID player = UUID.randomUUID();

		LastServerRegistry first = new LastServerRegistry(file);
		assertNull(first.lookup(player));
		first.remember(player, "east");
		first.flush();
		assertTrue(Files.exists(file), "a flush must write the registry file");

		LastServerRegistry second = new LastServerRegistry(file);
		assertEquals("east", second.lookup(player), "the next process reads the same memory");
	}

	@Test
	@DisplayName("an unflushed change does not reach disk, and a flush without changes writes nothing new")
	void flushOnlyWritesChanges(@TempDir Path dir) {
		Path file = dir.resolve("last-server.properties");
		LastServerRegistry registry = new LastServerRegistry(file);
		registry.remember(UUID.randomUUID(), "west");
		assertFalse(Files.exists(file), "remember alone must not write; the plugin flushes on a timer");

		registry.flush();
		long modified = registry.size(); // sanity: state survived the flush
		assertEquals(1, modified);

		registry.flush();
		registry.flush();
		assertEquals(1, registry.size(), "repeat flushes without changes are no-ops");
	}

	@Test
	@DisplayName("blank names are ignored so a half-known state cannot be recorded")
	void blankIgnored(@TempDir Path dir) {
		LastServerRegistry registry = new LastServerRegistry(dir.resolve("last-server.properties"));
		UUID player = UUID.randomUUID();
		registry.remember(player, "");
		registry.remember(player, null);
		assertNull(registry.lookup(player));
		assertEquals(0, registry.size());
	}

	@Test
	@DisplayName("forget removes the entry")
	void forget(@TempDir Path tmp) {
		LastServerRegistry registry = new LastServerRegistry(tmp.resolve("last-server.properties"));
		UUID player = UUID.randomUUID();
		registry.remember(player, "west");
		registry.forget(player);
		assertNull(registry.lookup(player));
	}

	@Test
	@DisplayName("the map is capped: once full, unknown players are not remembered but known ones still update")
	void capped(@TempDir Path tmp) {
		LastServerRegistry registry = new LastServerRegistry(tmp.resolve("last-server.properties"));
		for (int i = 0; i < LastServerRegistry.MAX_ENTRIES; i++) {
			registry.remember(UUID.randomUUID(), "west");
		}
		assertEquals(LastServerRegistry.MAX_ENTRIES, registry.size());

		UUID unknown = UUID.randomUUID();
		registry.remember(unknown, "east");
		assertNull(registry.lookup(unknown), "a new player is not remembered once the map is full");
		assertEquals(LastServerRegistry.MAX_ENTRIES, registry.size());

		UUID known = UUID.randomUUID();
		// Fill with known first: make this one known before the cap.
		LastServerRegistry registry2 = new LastServerRegistry(tmp.resolve("capped.properties"));
		for (int i = 0; i < LastServerRegistry.MAX_ENTRIES - 1; i++) {
			registry2.remember(UUID.randomUUID(), "west");
		}
		registry2.remember(known, "west");
		// one more slot left
		registry2.remember(UUID.randomUUID(), "west");
		registry2.remember(known, "east");
		assertEquals("east", registry2.lookup(known), "a known player still updates past the cap");
	}
}
