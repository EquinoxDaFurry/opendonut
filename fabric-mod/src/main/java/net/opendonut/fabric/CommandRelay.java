package net.opendonut.fabric;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.slf4j.Logger;

import net.opendonut.common.bridge.BridgeMessage;

/**
 * The backend's half of cross-server commands: a command that targets a player on another backend is
 * forwarded there, executed by that backend's console, and the lines it prints are sent back to the
 * player who issued it.
 *
 * <h2>What is routed, and what deliberately is not</h2>
 * A command is routed when one of its words names a player who is shown here as a remote tab entry — the
 * same oracle the transfer silence uses. Three exceptions keep semantics intact:
 *
 * <ul>
 *   <li>{@code /opendonut} is always local: it reports this backend's state;</li>
 *   <li>sender-relative commands ({@code /tp}, {@code /teleport}, {@code /spectate}) are refused with a
 *       hint instead of routed — executing {@code /tp X} by the console on X's server would teleport X
 *       nowhere useful. {@code /tp X} with a single argument is special-cased into a real cross-server
 *       teleport to that player;</li>
 *   <li>selector arguments ({@code @p} and friends) are never matched against names.</li>
 * </ul>
 *
 * <h2>Execution</h2>
 * The remote backend runs the command through its own console source, with the output sink swapped for a
 * collector: exactly what the console would have printed comes back as a {@code CommandResult}. The
 * executing backend has the target's player online, so the bridge has a connection to send on; the proxy
 * routes the result to the issuer's backend, where it is shown as system messages.
 *
 * <h2>The cross-server teleport</h2>
 * {@code /tp X} asks the proxy where X stands ({@code POSITION_QUERY}), the answer arrives from X's own
 * backend, and the querying backend asks for a completely ordinary transfer to those coordinates — the
 * proxy still re-derives the destination from its own table, so nothing here can teleport a player into
 * unowned space. The target's dimension travels with the answer, so a player in the nether is joined in
 * the nether.
 *
 * <p>Everything here runs on the Minecraft server thread, so the plain collections are safe.
 */
final class CommandRelay {

	/** Commands whose meaning depends on who runs them; routing them would change what they do. */
	private static final Set<String> SENDER_RELATIVE = Set.of("tp", "teleport", "spectate");

	private final MinecraftServer server;
	private final BackendBridge bridge;
	private final TabListSync tabList;
	private final OpenDonutBackend backend;
	private final Logger logger;
	private long commandsRouted;
	private long teleportsRequested;

	/**
	 * Creates the relay when the bridge and the tab list are up — the tab list is what tells this class
	 * who is on another backend.
	 *
	 * @param server the running server
	 * @param bridge the bridge, or {@code null} when it could not be set up
	 * @param tabList the tab-list synchroniser, or {@code null}
	 * @param backend the backend, for the transfer request on {@code /tp}
	 * @param logger the server logger
	 * @return the relay, or empty when it cannot work here
	 */
	static Optional<CommandRelay> create(
			MinecraftServer server, BackendBridge bridge, TabListSync tabList, OpenDonutBackend backend,
			Logger logger) {
		if (bridge == null || tabList == null) {
			return Optional.empty();
		}
		CommandRelay relay = new CommandRelay(server, bridge, tabList, backend, logger);
		logger.info("OpenDonut: command relay active — commands naming a player on another backend run there, "
				+ "and /tp <player> teleports across the network");
		return Optional.of(relay);
	}

	private CommandRelay(
			MinecraftServer server, BackendBridge bridge, TabListSync tabList, OpenDonutBackend backend,
			Logger logger) {
		this.server = server;
		this.bridge = bridge;
		this.tabList = tabList;
		this.backend = backend;
		this.logger = logger;
	}

	/**
	 * A player issued a command: decide whether it belongs to another backend.
	 *
	 * @param sender the player
	 * @param command the command as typed, without the leading slash
	 * @return {@code true} when this backend will not execute it (it was routed, or refused with a message)
	 */
	boolean onPlayerCommand(ServerPlayer sender, String command) {
		String line = command.startsWith("/") ? command.substring(1) : command;
		String trimmed = line.trim();
		if (trimmed.isEmpty()) {
			return false;
		}
		String[] tokens = trimmed.split("\\s+");
		String base = tokens[0].toLowerCase(java.util.Locale.ROOT);

		if (base.equals("opendonut")) {
			return false;
		}

		// The cross-server teleport: /tp <player> with exactly one argument and a remote player.
		if (SENDER_RELATIVE.contains(base) && tokens.length == 2) {
			String targetName = tokens[1];
			if (tabList.isRemoteName(targetName)) {
				bridge.send(sender, new BridgeMessage.PositionQuery(sender.getUUID(), targetName));
				teleportsRequested++;
				logger.info("OpenDonut: {} wants to teleport to {} on another backend; asking where they "
						+ "stand", sender.getName().getString(), targetName);
				return true;
			}
			return false;
		}

		// The cross-server summon: /tp <remote-player> @s (or a local player's name) brings the remote
		// player HERE. Only their backend can move them, so this side supplies the coordinates and the
		// remote side asks for the transfer.
		if (SENDER_RELATIVE.contains(base) && tokens.length == 3 && tabList.isRemoteName(tokens[1])) {
			ServerPlayer summonTo = tokens[2].equalsIgnoreCase("@s") ? sender
					: server.getPlayerList().getPlayerByName(tokens[2]);
			if (summonTo != null) {
				BridgeMessage.TeleportSummon summon = new BridgeMessage.TeleportSummon(
						sender.getUUID(),
						sender.getName().getString(),
						tokens[1],
						summonTo.blockPosition().getX(),
						summonTo.blockPosition().getY(),
						summonTo.blockPosition().getZ(),
						summonTo.getYRot(),
						summonTo.getXRot(),
						summonTo.level().dimension().identifier().toString());
				bridge.send(sender, summon);
				teleportsRequested++;
				logger.info("OpenDonut: {} summoned {} from another backend to {} at global ({}, {}, {})",
						sender.getName().getString(), tokens[1], summonTo.getName().getString(),
						summon.x(), summon.y(), summon.z());
				return true;
			}
		}

		if (SENDER_RELATIVE.contains(base)) {
			// A sender-relative command naming a remote player would change meaning if routed; refuse with
			// the hint rather than do something else.
			for (int i = 1; i < tokens.length; i++) {
				if (tabList.isRemoteName(tokens[i])) {
					sender.sendSystemMessage(Component.literal(
							"[OpenDonut] That player is on another server. Use /tp " + tokens[i]
									+ " to teleport to them."));
					return true;
				}
			}
			return false;
		}

		// Everything else: route when a word names a remote player. Selector arguments never match.
		for (int i = 1; i < tokens.length; i++) {
			String token = tokens[i];
			if (token.isEmpty() || token.startsWith("@")) {
				continue;
			}
			if (tabList.isRemoteName(token)) {
				bridge.send(sender, new BridgeMessage.CommandExecution(
						sender.getUUID(), sender.getName().getString(), trimmed));
				commandsRouted++;
				logger.info("OpenDonut: {} ran '{}' which targets {} on another backend; routed it there",
						sender.getName().getString(), trimmed, token);
				return true;
			}
		}
		return false;
	}

	/**
	 * The proxy forwarded a command because its subject is here: run it by the console and send the output
	 * back to the issuer.
	 *
	 * @param execution the command
	 */
	void onCommandExecution(BridgeMessage.CommandExecution execution) {
		List<String> lines = new ArrayList<>();
		CommandSource collector = new CommandSource() {
			@Override
			public void sendSystemMessage(Component message) {
				lines.add(message.getString());
			}

			@Override
			public boolean acceptsSuccess() {
				return true;
			}

			@Override
			public boolean acceptsFailure() {
				return true;
			}

			@Override
			public boolean shouldInformAdmins() {
				return false;
			}
		};
		CommandSourceStack stack = server.createCommandSourceStack()
				.withSuppressedOutput()
				.withSource(collector);
		try {
			server.getCommands().performPrefixedCommand(stack, execution.commandLine());
		} catch (RuntimeException e) {
			lines.add("[OpenDonut] The command failed to run: " + e.toString());
		}
		if (lines.isEmpty()) {
			lines.add("[OpenDonut] The command ran without output.");
		}
		sendResult(execution.senderId(), lines);
		logger.info("OpenDonut: ran '{}' for {} from another backend ({} line(s) of output)",
				execution.commandLine(), execution.senderName(), lines.size());
	}

	/**
	 * The proxy routed a command result to this backend because the issuer is here: show them the lines.
	 *
	 * @param result the result
	 */
	void onCommandResult(BridgeMessage.CommandResult result) {
		ServerPlayer recipient = server.getPlayerList().getPlayer(result.recipientId());
		if (recipient == null) {
			return;
		}
		for (String line : result.lines()) {
			recipient.sendSystemMessage(Component.literal(line));
		}
	}

	/**
	 * The proxy forwarded a "where are they?" question: answer with our player's exact position. The answer
	 * carries the original querier's id, because the querying backend is the one that can act on it.
	 *
	 * @param query the query
	 */
	void onPositionQuery(BridgeMessage.PositionQuery query) {
		ServerPlayer target = null;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (player.getName().getString().equalsIgnoreCase(query.targetName())) {
				target = player;
				break;
			}
		}
		if (target == null) {
			logger.debug("OpenDonut: a position query for {} found nobody here", query.targetName());
			return;
		}
		BridgeMessage.PositionResponse response = new BridgeMessage.PositionResponse(
				query.querierId(),
				target.getUUID(),
				target.getName().getString(),
				target.blockPosition().getX(),
				target.blockPosition().getY(),
				target.blockPosition().getZ(),
				target.getYRot(),
				target.getXRot(),
				target.level().dimension().identifier().toString());
		bridge.send(target, response);
	}

	/**
	 * The position of the player to teleport to arrived: ask for a completely ordinary transfer to those
	 * coordinates. The proxy re-derives the destination server from its own table, exactly as a walk across
	 * the border does.
	 *
	 * @param response the answer
	 */
	void onPositionResponse(BridgeMessage.PositionResponse response) {
		ServerPlayer querier = server.getPlayerList().getPlayer(response.querierId());
		if (querier == null) {
			return;
		}
		// The dimension to arrive in is the TARGET's, not the traveller's: the proxy attaches the most
		// recently reported dimension to the transfer, so report the target's before asking.
		bridge.send(querier, BackendBridge.dimensionFor(querier.getUUID(), response.dimension()));
		bridge.send(querier, new BridgeMessage.TransferRequest(
				querier.getUUID(),
				querier.getName().getString(),
				backend.self().id(),
				response.x(),
				response.y(),
				response.z(),
				response.yaw(),
				response.pitch(),
				"",
				"teleported to " + response.targetName()));
		teleportsRequested++;
		logger.info("OpenDonut: transferring {} to {} at global ({}, {}, {}) in {}",
				querier.getName().getString(), response.targetName(),
				response.x(), response.y(), response.z(), response.dimension());
	}

	/**
	 * Sends a result back to the issuer, through whichever local player carries the bridge.
	 *
	 * @param recipientId the issuer
	 * @param lines the output lines
	 */
	private void sendResult(UUID recipientId, List<String> lines) {
		List<ServerPlayer> players = server.getPlayerList().getPlayers();
		if (players.isEmpty()) {
			return;
		}
		bridge.send(players.get(0), new BridgeMessage.CommandResult(recipientId, lines));
	}

	/**
	 * The proxy forwarded a summon: the named player is here, and somebody on another backend wants them at
	 * the enclosed coordinates. Ask for a completely ordinary transfer to those coordinates — the proxy
	 * re-derives the destination server from its own table.
	 *
	 * @param summon the summon
	 */
	void onTeleportSummon(BridgeMessage.TeleportSummon summon) {
		ServerPlayer target = null;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (player.getName().getString().equalsIgnoreCase(summon.targetName())) {
				target = player;
				break;
			}
		}
		if (target == null) {
			logger.debug("OpenDonut: a summon for {} found nobody here", summon.targetName());
			return;
		}
		// The arrival dimension is the summoning position's, not the traveller's: report it so the proxy
		// attaches it to the transfer.
		bridge.send(target, BackendBridge.dimensionFor(target.getUUID(), summon.dimension()));
		bridge.send(target, new BridgeMessage.TransferRequest(
				target.getUUID(),
				target.getName().getString(),
				backend.self().id(),
				summon.x(),
				summon.y(),
				summon.z(),
				summon.yaw(),
				summon.pitch(),
				"",
				"summoned by " + summon.issuerName()));
		teleportsRequested++;
		logger.info("OpenDonut: transferring {} to {} at global ({}, {}, {}) in {}",
				target.getName().getString(), summon.issuerName(),
				summon.x(), summon.y(), summon.z(), summon.dimension());
	}

	/**
	 * Renders the relay for {@code /opendonut}.
	 *
	 * @return a one-line description
	 */
	String describe() {
		return commandsRouted + " command(s) routed, " + teleportsRequested
				+ " cross-server teleport(s) requested";
	}
}
