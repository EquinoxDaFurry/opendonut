package net.opendonut.fabric;

import java.util.Optional;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.slf4j.Logger;

import net.opendonut.common.bridge.BridgeMessage;
import net.opendonut.common.model.OpenDonutConfig;

/**
 * The backend's half of cross-server system messages: the vanilla broadcasts a server makes to its own
 * players — join and leave lines, death messages, advancement announcements — are relayed to the proxy,
 * which shows them on every other backend.
 *
 * <h2>What travels, and how it is shown</h2>
 * The message component is serialised to JSON. System chat is not signed (unlike player chat), so relaying
 * the component preserves the vanilla formatting and lets every receiving client translate it in its own
 * language. A broadcast is displayed as the system message it is, through the same call vanilla uses, and
 * is never relayed again.
 *
 * <h2>The re-relay guard</h2>
 * A displayed broadcast is itself a system message, so the same event that catches vanilla messages would
 * catch it and send it round the network forever. {@link #DISPLAYING} is a server-thread flag set for the
 * duration of every display of an OpenDonut-relayed message — both here and in {@link ChatSync} — and the
 * relay path skips anything displayed under it. The bridge can only ever deliver to a server thread, so a
 * plain static flag is sound.
 *
 * <p>Disabled by default, together with the rest of the {@code chat} section; a network that upgrades keeps
 * behaving exactly as it did until an administrator turns it on.
 *
 * <p>Everything here runs on the Minecraft server thread, so no locking is needed.
 */
final class SystemMessageSync {

	/**
	 * Set while an OpenDonut-relayed system message is being displayed. Vanilla event handlers that would
	 * otherwise re-relay it check this flag first.
	 */
	private static final ThreadLocal<Boolean> DISPLAYING = ThreadLocal.withInitial(() -> Boolean.FALSE);

	private final MinecraftServer server;
	private final BackendBridge bridge;
	private final Logger logger;
	private long relaysSent;
	private long broadcastsShown;

	/**
	 * Creates the relayer when the configuration enables it.
	 *
	 * @param server the running server
	 * @param config the configuration
	 * @param bridge the bridge, or {@code null} when it could not be set up
	 * @param logger the server logger
	 * @return the relayer, or empty when the chat section is off or the bridge is unavailable
	 */
	static Optional<SystemMessageSync> create(
			MinecraftServer server, OpenDonutConfig config, BackendBridge bridge, Logger logger) {
		if (!config.chat().enabled()) {
			return Optional.empty();
		}
		if (bridge == null) {
			// Already reported by ChatSync; the two share the same gate, so the finding is only logged once.
			return Optional.empty();
		}
		SystemMessageSync sync = new SystemMessageSync(server, bridge, logger);
		logger.info("OpenDonut: system message relay active — join, leave, death and advancement "
				+ "announcements are shown on the other backends");
		return Optional.of(sync);
	}

	private SystemMessageSync(MinecraftServer server, BackendBridge bridge, Logger logger) {
		this.server = server;
		this.bridge = bridge;
		this.logger = logger;
	}

	/**
	 * Displays a component as a system message, marking it as OpenDonut-relayed so the relay path does not
	 * pick it up again.
	 *
	 * <p>This is the one way to display a relayed message: both the chat broadcast and the system-message
	 * broadcast go through here, which is what makes one flag cover both.
	 *
	 * @param server the running server
	 * @param component the message to show to every player
	 */
	static void show(MinecraftServer server, Component component) {
		DISPLAYING.set(Boolean.TRUE);
		try {
			server.getPlayerList().broadcastSystemMessage(component, false);
		} finally {
			DISPLAYING.set(Boolean.FALSE);
		}
	}

	/**
	 * Whether the message currently being processed is one OpenDonut itself is displaying.
	 *
	 * @return {@code true} when the caller must not relay it
	 */
	static boolean isDisplayingRelay() {
		return DISPLAYING.get();
	}

	/**
	 * A vanilla system message was broadcast on this server: relay its component to the proxy.
	 *
	 * <p>The frame needs a player's connection to travel on, and the bridge has none of its own, so any
	 * online player carries it — the message is not about the carrier. With no players online there is
	 * nobody to relay to and nobody who triggered the message, so it is skipped.
	 *
	 * @param message the broadcast component
	 */
	void onGameMessage(Component message) {
		if (isDisplayingRelay()) {
			return;
		}
		String json;
		try {
			RegistryOps<JsonElement> ops =
					server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
			json = ComponentSerialization.CODEC.encodeStart(ops, message).result()
					.map(JsonElement::toString).orElse(null);
		} catch (RuntimeException e) {
			logger.warn("OpenDonut: could not serialise a system message for the relay: {}", e.toString());
			return;
		}
		if (json == null || json.isBlank()) {
			return;
		}
		ServerPlayer carrier = server.getPlayerList().getPlayers().stream().findFirst().orElse(null);
		if (carrier == null) {
			return;
		}
		if (bridge.send(carrier, new BridgeMessage.SystemRelay(json))) {
			relaysSent++;
		}
	}

	/**
	 * The proxy broadcast a system message from another backend: show it to every local player. It is never
	 * relayed again.
	 *
	 * @param broadcast the broadcast
	 */
	void onBroadcast(BridgeMessage.SystemBroadcast broadcast) {
		try {
			RegistryOps<JsonElement> ops =
					server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
			Component component = ComponentSerialization.CODEC
					.parse(ops, JsonParser.parseString(broadcast.contentJson())).result().orElse(null);
			if (component == null) {
				logger.warn("OpenDonut: a relayed system message did not describe a component; not showing "
						+ "it");
				return;
			}
			show(server, component);
			broadcastsShown++;
			logger.debug("OpenDonut: showed a relayed system message to the local players");
		} catch (RuntimeException e) {
			logger.warn("OpenDonut: could not show a relayed system message: {}", e.toString());
		}
	}

	/**
	 * Renders the relayer for {@code /opendonut}.
	 *
	 * @return a one-line description
	 */
	String describe() {
		return relaysSent + " relay(s) sent, " + broadcastsShown + " broadcast(s) shown";
	}
}
