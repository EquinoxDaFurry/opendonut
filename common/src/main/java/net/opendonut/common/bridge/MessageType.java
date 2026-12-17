package net.opendonut.common.bridge;

import java.util.Optional;

/**
 * Wire identifiers for the OpenDonut bridge protocol.
 *
 * <p>The numbers are part of the protocol and must never be reused or reordered: a backend running an
 * older build must be able to say "I do not understand message 6" instead of misreading it as message 4.
 * Adding a message type is therefore a compatible change; changing the meaning of one is not.
 */
public enum MessageType {

	/**
	 * Backend to proxy. "This is who I am and this is the world I am running."
	 *
	 * <p>Sent once, after the backend's first player connects — plugin message channels are per player in
	 * Velocity, so there is no connection to the proxy to use before that. The proxy uses it to check that
	 * the backend's world name, seed, region and Minecraft version match the central configuration, long
	 * before a player walks into a boundary.
	 */
	HELLO(1),

	/**
	 * Proxy to backend. "I received your HELLO, and here is my verdict."
	 *
	 * <p>A rejection carries the reason so the backend can log a precise, actionable message and refuse to
	 * transfer players instead of silently sending them into a broken route.
	 */
	HELLO_ACK(2),

	/**
	 * Backend to proxy. "Player X has walked from my region into coordinates that should belong to
	 * server Y; please move them."
	 *
	 * <p>The destination in this message is a <em>hint</em>. The proxy re-derives ownership from its own
	 * copy of the configuration and ignores the hint when it disagrees, so a modified client that can
	 * forge this message still cannot choose where it goes.
	 */
	TRANSFER_REQUEST(3),

	/**
	 * Proxy to backend. "The transfer of player X to server Y did or did not happen."
	 *
	 * <p>The requesting backend uses this to clear its pending flag on success, or to apply its failure
	 * policy (by default, moving the player back inside its own region) on failure.
	 */
	TRANSFER_RESULT(4),

	/**
	 * Proxy to backend. "Player X is about to arrive on you at these global coordinates."
	 *
	 * <p>Sent to the destination backend immediately before the proxy starts the connection, so that the
	 * destination has the position ready when the player finishes joining. Coordinates are global, so they
	 * are used as-is: OpenDonut expects every backend to generate the same terrain at the same coordinates.
	 */
	PLACE_PLAYER(5),

	/**
	 * Backend to proxy. "Player X is joining me; send me their stored data."
	 *
	 * <p>A backend asks on join rather than being pushed to, because the backend is the component that knows
	 * when its player object exists and can be given items. The proxy answers only if the asking backend holds
	 * the player's lease, which it confirms or takes over as part of answering.
	 */
	PLAYER_DATA_LOAD_REQUEST(6),

	/**
	 * Proxy to backend. "Here is player X's data, as of revision R." Or, for a player who has never been
	 * stored, "there is nothing".
	 */
	PLAYER_DATA_LOAD_RESPONSE(7),

	/**
	 * Backend to proxy. "Store this snapshot of player X; I based it on revision R."
	 *
	 * <p>The base revision is what makes the write safe: the store applies it only if it has not moved on,
	 * which is what stops a slow backend from overwriting a newer snapshot with an older one.
	 */
	PLAYER_DATA_SAVE_REQUEST(8),

	/**
	 * Proxy to backend. "Your snapshot was stored as revision R" — or refused, with the reason.
	 */
	PLAYER_DATA_SAVE_RESULT(9),

	/**
	 * Proxy to backend. "Save player X now: their lease is about to move."
	 *
	 * <p>Sent before a transfer, so the snapshot is committed before the destination can read it. A backend
	 * that cannot answer in time causes the transfer to be refused (by default), because a player is never
	 * moved away from their own items.
	 */
	PLAYER_DATA_FLUSH_REQUEST(10),

	/**
	 * Backend to proxy. "This is my reading of world clock C right now."
	 *
	 * <p>Sent by every backend that has the {@code time} section enabled, right after its {@code HELLO_ACK}
	 * and then every {@code time.report-interval-seconds}, through whichever player connection is carrying
	 * the frame (the bridge has no connection of its own). The proxy only trusts the reading of the
	 * configured time authority and ignores the rest, so a misconfigured backend cannot move the network
	 * clock. See {@code docs/plan-time-sync.md}.
	 */
	TIME_REPORT(11),

	/**
	 * Proxy to backend. "Set world clock C to this reading."
	 *
	 * <p>Sent when a backend announces itself, when a player arrives on it during a transfer, and
	 * periodically to every non-authority backend, so that all backends converge on the authority's clock.
	 * The destination applies it to its own {@code ServerClockManager} and resynchronises its players.
	 */
	TIME_SET(12),

	/**
	 * Backend to proxy. "Player X is currently in dimension D."
	 *
	 * <p>Sent on the same player connection immediately before a {@code TRANSFER_REQUEST}, so that the proxy
	 * can attach the departure dimension to the transfer. {@code PLACE_PLAYER} cannot carry it — its fields
	 * are frozen — so the dimension travels in this message and in {@link #PLACE_DIMENSION}. An old build
	 * that does not know this id refuses it cleanly with {@code UNKNOWN_MESSAGE_TYPE}, and the transfer then
	 * proceeds exactly as it did before dimensions were synchronised.
	 */
	TRANSFER_DIMENSION(13),

	/**
	 * Proxy to backend. "Place arriving player X in dimension D."
	 *
	 * <p>Sent right after the {@code PLACE_PLAYER} for the same transfer. The destination applies it with a
	 * cross-level teleport to the placement coordinates, so a player who left the nether on one backend
	 * arrives in the nether on the other, at the same global coordinates (OpenDonut's premise is one shared
	 * coordinate space, so no nether/overworld scaling is applied). An old backend refuses this id cleanly
	 * and simply places the player in whatever dimension its local player data says, as before.
	 */
	PLACE_DIMENSION(14),

	/**
	 * Backend to proxy. "Player X just went through a portal and landed outside my region; here are the blocks
	 * around the far side."
	 *
	 * <p>Sent on the same player connection immediately before the {@code TRANSFER_REQUEST} for the same move,
	 * like {@link #TRANSFER_DIMENSION}. The backends have separate world folders, so a player-built portal exists
	 * only where it was built: without this message the player arrives on the destination at the far-side
	 * coordinates with no portal there. The payload is a small box of non-air blocks around the arrival point,
	 * each as an offset plus an opaque NBT block state (the common module has no Minecraft dependency, so the
	 * block state travels as bytes). An old build refuses this id cleanly and the arrival is portal-less, as
	 * before.
	 */
	TRANSFER_PORTAL(15),

	/**
	 * Proxy to backend. "Recreate these blocks at this origin in this dimension before placing the player."
	 *
	 * <p>Sent right after the {@code PLACE_DIMENSION} for the same transfer. The destination sets the blocks in
	 * the arrival level, so the far side of a boundary-straddling portal exists there, and sets the arriving
	 * player's portal cooldown so they are not immediately teleported back through it.
	 */
	PLACE_PORTAL(16),

	/**
	 * Backend to proxy. "Send me the stored advancement progress for player X."
	 *
	 * <p>Sent on the player's own connection right after the {@code PLAYER_DATA_LOAD_REQUEST} for the same
	 * join. Advancements live in a per-player JSON file in each backend's world folder, not in the player
	 * data, so they travel as a separate blob. An old build refuses this id cleanly and simply keeps its
	 * local copy of the player's advancements, as before.
	 */
	ADVANCEMENTS_LOAD_REQUEST(17),

	/**
	 * Proxy to backend. "Here is the stored advancement progress for player X."
	 *
	 * <p>The payload is the raw bytes of the source backend's {@code world/advancements/<uuid>.json}; the
	 * destination writes them to its own copy of that file and reloads. {@code present} false means the store
	 * has nothing, and the destination keeps its local file.
	 */
	ADVANCEMENTS_LOAD_RESPONSE(18),

	/**
	 * Backend to proxy. "Store this advancement progress for player X (compare-and-set on the revision)."
	 *
	 * <p>Sent whenever a backend saves a player — periodically, on disconnect, and on the flush before a
	 * transfer — right after the matching {@code PLAYER_DATA_SAVE_REQUEST}.
	 */
	ADVANCEMENTS_SAVE_REQUEST(19),

	/**
	 * Proxy to backend. "Advancement progress stored (or refused) for player X."
	 */
	ADVANCEMENTS_SAVE_RESULT(20),

	/**
	 * Backend to proxy. "Player X said this in chat; show it on the other backends."
	 *
	 * <p>The content is the plain text of the message (the signed chat body), the sender's name, and nothing
	 * else — the proxy never forwards signatures, so a relayed message is always displayed as an unsigned
	 * relay, never forged as the sender's signed chat. An old build refuses this id cleanly and chat simply
	 * stays local, as before.
	 */
	CHAT_RELAY(21),

	/**
	 * Proxy to backend. "Display this chat message from player X on your server."
	 *
	 * <p>Sent to every backend except the one the message came from, so it is never shown twice on the
	 * source. The receiving backend shows it to its local players as a system-style relay and must not send
	 * it back to the proxy.
	 */
	CHAT_BROADCAST(22),

	/**
	 * Backend to proxy. "Send me the stored statistics progress for player X."
	 *
	 * <p>The statistics twin of {@link #ADVANCEMENTS_LOAD_REQUEST}: sent on the player's own connection right
	 * after the advancement request for the same join. Statistics live in a per-player JSON file in each
	 * backend's world folder ({@code players/stats/<uuid>.json}), not in the player data, so they travel as a
	 * separate blob. An old build refuses this id cleanly with {@code UNKNOWN_MESSAGE_TYPE}, and statistics
	 * simply stay local, as before.
	 */
	STATISTICS_LOAD_REQUEST(23),

	/**
	 * Proxy to backend. "Here is the stored statistics progress for player X."
	 *
	 * <p>The payload is the raw bytes of the source backend's statistics JSON file; the destination writes
	 * them to its own copy of that file and reloads the player's counter. {@code present} false means the
	 * store has nothing, and the destination keeps its local file.
	 */
	STATISTICS_LOAD_RESPONSE(24),

	/**
	 * Backend to proxy. "Store this statistics progress for player X (compare-and-set on the revision)."
	 *
	 * <p>Sent whenever a backend saves a player — periodically, on disconnect, and on the flush before a
	 * transfer — right after the matching {@code ADVANCEMENTS_SAVE_REQUEST}.
	 */
	STATISTICS_SAVE_REQUEST(25),

	/**
	 * Proxy to backend. "Statistics progress stored (or refused) for player X."
	 */
	STATISTICS_SAVE_RESULT(26),

	/**
	 * Backend to proxy. "This vanilla system message was broadcast here; show it on the other backends."
	 *
	 * <p>Join and leave lines, death messages and advancement announcements all travel this way: they are
	 * the system chat messages vanilla already broadcasts to a server's players, and in one shared world
	 * they should be seen on every backend. The content is the message component serialised to JSON — no
	 * signatures are involved in system chat, so relaying the component preserves the vanilla formatting
	 * and translations. A backend with no players online cannot send this, because the bridge has no
	 * connection of its own; there is also nobody to tell. An old build refuses this id cleanly and system
	 * messages simply stay local, as before.
	 */
	SYSTEM_RELAY(27),

	/**
	 * Proxy to backend. "Display this system message from another backend on your server."
	 *
	 * <p>Sent to every backend except the one the message came from, which has already shown it the vanilla
	 * way. The receiving backend displays it as a system message and must not send it back to the proxy —
	 * the display guard makes a relayed line impossible to re-relay, exactly like {@link #CHAT_BROADCAST}.
	 */
	SYSTEM_BROADCAST(28),

	/**
	 * Proxy to backend. "This is everyone on the network right now; show them in the tab list."
	 *
	 * <p>Pushed after every membership change — a login, a disconnect, a transfer — and right after a
	 * {@code HELLO_ACK}, so a freshly announced backend can fill its tab list at once. The payload carries
	 * every player's id, name and (when available) the signed textures property, so remote players appear
	 * with their real name and skin. The destination adds entries for players who are not on it and removes
	 * entries that have gone; it never adds its own players, which are already real entities. An old build
	 * refuses this id cleanly with {@code UNKNOWN_MESSAGE_TYPE} and tab lists simply stay per-server, as
	 * before.
	 */
	PLAYER_LIST(29),

	/**
	 * Backend to proxy, proxy to backend. "Run this command line where this player is."
	 *
	 * <p>A player issued a command that targets somebody on another backend. The proxy resolves the named
	 * target from its own player list and forwards the frame to the backend they are on, where it is
	 * executed by the console. The originating backend never executes it — a consumed command is consumed.
	 * Sender-relative commands ({@code /tp} and friends) are excluded on the sending side; the proxy trusts
	 * that filter and re-resolves only the target's server.
	 */
	COMMAND_EXECUTION(30),

	/**
	 * Backend to proxy, proxy to backend. "Show the issuer of a relayed command these output lines."
	 *
	 * <p>The backend that executed a {@code COMMAND_EXECUTION} collects what the command printed and sends
	 * it back; the proxy routes it to the issuer's current backend, where the lines are shown as system
	 * messages. Without this, a remote {@code /give} would succeed silently and the sender would wonder.
	 */
	COMMAND_RESULT(31),

	/**
	 * Backend to proxy. "Where is this player, exactly?"
	 *
	 * <p>The first half of a cross-server {@code /tp}: the querying backend wants to transfer its player
	 * to somebody on another backend, and only that player's own backend knows their coordinates. The proxy
	 * forwards the query to the target's backend, which answers with a {@code POSITION_RESPONSE}.
	 */
	POSITION_QUERY(32),

	/**
	 * Proxy to backend. "The player you asked about stands here."
	 *
	 * <p>The coordinates, rotation and dimension of the queried player, answered by their own backend. The
	 * querying backend uses them to ask for a normal transfer to that spot — the proxy still re-derives the
	 * destination from its own table, so the answer cannot redirect a player anywhere unowned.
	 */
	POSITION_RESPONSE(33),

	/**
	 * Backend to proxy, proxy to backend. "Bring this player to these coordinates, on my side."
	 *
	 * <p>The second half of cross-server {@code /tp}: {@code /tp friend @s} must move the <em>friend</em>,
	 * who is on another backend, to the issuer's position. Only the friend's own backend can ask for that
	 * transfer, so the issuer's backend sends its own coordinates here, the proxy forwards the frame to the
	 * friend's backend, and that backend requests a completely ordinary transfer to them — the proxy still
	 * re-derives the destination from its own table.
	 */
	TELEPORT_SUMMON(34);

	private final int wireId;

	MessageType(int wireId) {
		this.wireId = wireId;
	}

	/**
	 * The number written on the wire.
	 *
	 * @return the wire identifier
	 */
	public int wireId() {
		return wireId;
	}

	/**
	 * Looks up a message type by wire identifier.
	 *
	 * @param wireId the identifier read from the wire
	 * @return the type, or empty when this build does not know it
	 */
	public static Optional<MessageType> byWireId(int wireId) {
		for (MessageType type : values()) {
			if (type.wireId == wireId) {
				return Optional.of(type);
			}
		}
		return Optional.empty();
	}
}
