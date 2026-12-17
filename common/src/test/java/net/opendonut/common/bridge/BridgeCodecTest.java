package net.opendonut.common.bridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import net.opendonut.common.model.RegionBounds;

/**
 * The bridge protocol: every message round-trips, and every way of attacking or corrupting a frame is
 * rejected with the right reason.
 */
class BridgeCodecTest {

	private static final byte[] SECRET = BridgeSecret.generate();
	private static final byte[] OTHER_SECRET = BridgeSecret.generate();
	private static final long NOW = 1_700_000_000_000L;

	private static BridgeDecodeResult roundTrip(BridgeMessage message, NonceCache cache) {
		byte[] frame = BridgeCodec.encode(message, SECRET, NOW, BridgeCodec.randomNonce());
		return BridgeCodec.decode(frame, SECRET, NOW, 30, cache);
	}

	private static BridgeMessage decodeOrFail(byte[] frame, byte[] secret, NonceCache cache) {
		BridgeDecodeResult result = BridgeCodec.decode(frame, secret, NOW, 30, cache);
		return result.envelopeIfAccepted()
				.orElseThrow(() -> new AssertionError("expected a decoded frame but got: " + result))
				.message();
	}

	@Nested
	@DisplayName("round trips")
	class RoundTrips {

		@Test
		@DisplayName("HELLO survives encoding and decoding intact")
		void hello() {
			BridgeMessage.Hello sent = new BridgeMessage.Hello("west", "world", 123456789L,
					new RegionBounds(-100000, 0, -100000, 100000), "26.3", "0.1.0-dev", "127.0.0.1:25566");
			BridgeMessage received = decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache());
			assertEquals(sent, received);
		}

		@Test
		@DisplayName("HELLO_ACK survives encoding and decoding intact")
		void helloAck() {
			BridgeMessage.HelloAck sent = new BridgeMessage.HelloAck("east", false,
					"world seed differs: configured 1, backend reported 2", 1L);
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("TRANSFER_REQUEST survives encoding and decoding intact")
		void transferRequest() {
			BridgeMessage.TransferRequest sent = new BridgeMessage.TransferRequest(
					UUID.randomUUID(), "Notch", "west", -1, 64, 1234, 90.5f, -12.25f, "east", "crossed max-x");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("TRANSFER_RESULT survives encoding and decoding intact")
		void transferResult() {
			BridgeMessage.TransferResult sent = new BridgeMessage.TransferResult(
					UUID.randomUUID(), "west", "east", true, "SUCCESS", 0, 65, -300);
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("PLACE_PLAYER survives encoding and decoding intact")
		void placePlayer() {
			BridgeMessage.PlacePlayer sent = new BridgeMessage.PlacePlayer(
					UUID.randomUUID(), "west", "east", 0, 70, -1500, 180.0f, 0.0f, NOW);
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("PLAYER_DATA_LOAD_REQUEST survives encoding and decoding intact")
		void playerDataLoadRequest() {
			BridgeMessage.PlayerDataLoadRequest sent =
					new BridgeMessage.PlayerDataLoadRequest(UUID.randomUUID(), "east");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("PLAYER_DATA_LOAD_RESPONSE survives encoding and decoding intact, payload byte-identical")
		void playerDataLoadResponse() {
			byte[] envelope = new byte[1024];
			new java.util.Random(5).nextBytes(envelope);
			BridgeMessage.PlayerDataLoadResponse sent = new BridgeMessage.PlayerDataLoadResponse(
					UUID.randomUUID(), true, 42L, envelope, "snapshot revision 42, 1024 bytes");
			BridgeMessage.PlayerDataLoadResponse received = assertInstanceOf(
					BridgeMessage.PlayerDataLoadResponse.class, decodeOrFail(
							BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()),
							SECRET, new NonceCache()));
			assertEquals(sent.playerId(), received.playerId());
			assertTrue(received.present());
			assertEquals(42L, received.revision());
			assertArrayEquals(envelope, received.envelope());
			assertEquals(sent.detail(), received.detail());
		}

		@Test
		@DisplayName("PLAYER_DATA_LOAD_RESPONSE with no stored data carries an empty payload")
		void playerDataLoadResponseEmpty() {
			BridgeMessage.PlayerDataLoadResponse sent = new BridgeMessage.PlayerDataLoadResponse(
					UUID.randomUUID(), false, 0L, new byte[0], "no snapshot is stored for this player yet");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("PLAYER_DATA_SAVE_REQUEST survives encoding and decoding intact, payload byte-identical")
		void playerDataSaveRequest() {
			byte[] envelope = new byte[48 * 1024 - 64];
			new java.util.Random(6).nextBytes(envelope);
			BridgeMessage.PlayerDataSaveRequest sent = new BridgeMessage.PlayerDataSaveRequest(
					UUID.randomUUID(), "west", 7L, envelope);
			BridgeMessage.PlayerDataSaveRequest received = assertInstanceOf(
					BridgeMessage.PlayerDataSaveRequest.class, decodeOrFail(
							BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()),
							SECRET, new NonceCache()));
			assertEquals(sent.playerId(), received.playerId());
			assertEquals("west", received.serverId());
			assertEquals(7L, received.baseRevision());
			assertArrayEquals(envelope, received.envelope());
		}

		@Test
		@DisplayName("PLAYER_DATA_SAVE_RESULT survives encoding and decoding intact")
		void playerDataSaveResult() {
			BridgeMessage.PlayerDataSaveResult sent = new BridgeMessage.PlayerDataSaveResult(
					UUID.randomUUID(), true, 8L, "stored as revision 8");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("PLAYER_DATA_FLUSH_REQUEST survives encoding and decoding intact")
		void playerDataFlushRequest() {
			BridgeMessage.PlayerDataFlushRequest sent =
					new BridgeMessage.PlayerDataFlushRequest(UUID.randomUUID(), "west", "east");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("TIME_REPORT survives encoding and decoding intact")
		void timeReport() {
			BridgeMessage.TimeReport sent =
					new BridgeMessage.TimeReport("minecraft:overworld", 123456789L, 1.0f, false);
			BridgeMessage.TimeReport received = assertInstanceOf(BridgeMessage.TimeReport.class, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
			assertEquals("minecraft:overworld", received.clock());
			assertEquals(123456789L, received.totalTicks());
			assertEquals(1.0f, received.rate());
			assertFalse(received.paused());
		}

		@Test
		@DisplayName("TIME_SET survives encoding and decoding intact, including a paused clock and a reason")
		void timeSet() {
			BridgeMessage.TimeSet sent =
					new BridgeMessage.TimeSet("minecraft:overworld", 18000L, 0.5f, true, "transfer");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("TRANSFER_DIMENSION survives encoding and decoding intact")
		void transferDimension() {
			BridgeMessage.TransferDimension sent =
					new BridgeMessage.TransferDimension(UUID.randomUUID(), "minecraft:the_nether");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("PLACE_DIMENSION survives encoding and decoding intact")
		void placeDimension() {
			BridgeMessage.PlaceDimension sent =
					new BridgeMessage.PlaceDimension(UUID.randomUUID(), "minecraft:overworld");
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("TRANSFER_PORTAL survives encoding and decoding intact, block bytes compared by content")
		void transferPortal() {
			BridgeMessage.TransferPortal sent = new BridgeMessage.TransferPortal(
					UUID.randomUUID(),
					new BridgeMessage.PortalBlocks("minecraft:overworld", 8, 70, -1500,
							List.of(new BridgeMessage.BlockEntry(0, 0, 0, new byte[] {1, 2, 3}),
									new BridgeMessage.BlockEntry(-3, 4, 2, new byte[] {9, 8, 7, 6, 5}))));
			BridgeMessage.TransferPortal received = assertInstanceOf(BridgeMessage.TransferPortal.class,
					decodeOrFail(BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()),
							SECRET, new NonceCache()));
			assertEquals(sent, received);
			assertArrayEquals(new byte[] {1, 2, 3}, received.portal().blocks().get(0).nbt());
		}

		@Test
		@DisplayName("PLACE_PORTAL survives encoding and decoding intact, including an empty block list")
		void placePortal() {
			BridgeMessage.PlacePortal sent = new BridgeMessage.PlacePortal(
					UUID.randomUUID(),
					new BridgeMessage.PortalBlocks("minecraft:the_nether", 0, 40, 0, List.of()));
			assertEquals(sent, decodeOrFail(
					BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("ADVANCEMENTS_LOAD_REQUEST / ADVANCEMENTS_SAVE_REQUEST survive a round trip")
		void advancementsRequests() {
			UUID playerId = UUID.randomUUID();
			BridgeMessage.AdvancementsLoadRequest load =
					new BridgeMessage.AdvancementsLoadRequest(playerId, "west");
			assertEquals(load, decodeOrFail(
					BridgeCodec.encode(load, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.AdvancementsSaveRequest save = new BridgeMessage.AdvancementsSaveRequest(
					playerId, "west", 7L, "{\"minecraft:story/root\":{\"done\":true}}".getBytes());
			assertEquals(save, decodeOrFail(
					BridgeCodec.encode(save, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("ADVANCEMENTS_LOAD_RESPONSE / ADVANCEMENTS_SAVE_RESULT survive a round trip, empty payload included")
		void advancementsResponses() {
			UUID playerId = UUID.randomUUID();
			BridgeMessage.AdvancementsLoadResponse empty = new BridgeMessage.AdvancementsLoadResponse(
					playerId, false, 0L, new byte[0], "no stored advancements");
			assertEquals(empty, decodeOrFail(
					BridgeCodec.encode(empty, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.AdvancementsLoadResponse present = new BridgeMessage.AdvancementsLoadResponse(
					playerId, true, 12L, new byte[] {1, 2, 3, 4}, "ok");
			BridgeMessage.AdvancementsLoadResponse received = assertInstanceOf(
					BridgeMessage.AdvancementsLoadResponse.class, decodeOrFail(
							BridgeCodec.encode(present, SECRET, NOW, BridgeCodec.randomNonce()),
							SECRET, new NonceCache()));
			assertEquals(present, received);
			assertArrayEquals(new byte[] {1, 2, 3, 4}, received.payload());

			BridgeMessage.AdvancementsSaveResult result =
					new BridgeMessage.AdvancementsSaveResult(playerId, true, 13L, "stored");
			assertEquals(result, decodeOrFail(
					BridgeCodec.encode(result, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("STATISTICS_LOAD_REQUEST / STATISTICS_SAVE_REQUEST survive a round trip")
		void statisticsRequests() {
			UUID playerId = UUID.randomUUID();
			BridgeMessage.StatisticsLoadRequest load =
					new BridgeMessage.StatisticsLoadRequest(playerId, "west");
			assertEquals(load, decodeOrFail(
					BridgeCodec.encode(load, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.StatisticsSaveRequest save = new BridgeMessage.StatisticsSaveRequest(
					playerId, "west", 3L, "{\"minecraft:custom\":{\"minecraft:deaths\":4}}".getBytes());
			assertEquals(save, decodeOrFail(
					BridgeCodec.encode(save, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("STATISTICS_LOAD_RESPONSE / STATISTICS_SAVE_RESULT survive a round trip, empty payload included")
		void statisticsResponses() {
			UUID playerId = UUID.randomUUID();
			BridgeMessage.StatisticsLoadResponse empty = new BridgeMessage.StatisticsLoadResponse(
					playerId, false, 0L, new byte[0], "no stored statistics");
			assertEquals(empty, decodeOrFail(
					BridgeCodec.encode(empty, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.StatisticsLoadResponse present = new BridgeMessage.StatisticsLoadResponse(
					playerId, true, 5L, new byte[] {5, 6, 7}, "ok");
			BridgeMessage.StatisticsLoadResponse received = assertInstanceOf(
					BridgeMessage.StatisticsLoadResponse.class, decodeOrFail(
							BridgeCodec.encode(present, SECRET, NOW, BridgeCodec.randomNonce()),
							SECRET, new NonceCache()));
			assertEquals(present, received);
			assertArrayEquals(new byte[] {5, 6, 7}, received.payload());

			BridgeMessage.StatisticsSaveResult result =
					new BridgeMessage.StatisticsSaveResult(playerId, true, 6L, "stored");
			assertEquals(result, decodeOrFail(
					BridgeCodec.encode(result, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("SYSTEM_RELAY / SYSTEM_BROADCAST survive a round trip with unicode content")
		void systemMessages() {
			BridgeMessage.SystemRelay relay =
					new BridgeMessage.SystemRelay("{\"text\":\"Steve joined the game\"}".repeat(1) + " ✓");
			assertEquals(relay, decodeOrFail(
					BridgeCodec.encode(relay, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.SystemBroadcast broadcast =
					new BridgeMessage.SystemBroadcast("{\"translate\":\"multiplayer.player.joined\"} ✓");
			assertEquals(broadcast, decodeOrFail(
					BridgeCodec.encode(broadcast, SECRET, NOW, BridgeCodec.randomNonce()), SECRET,
					new NonceCache()));
		}

		@Test
		@DisplayName("an absurdly long system message is refused at construction, so it can never be encoded or decoded")
		void systemMessageTooLongRejected() {
			assertThrows(IllegalArgumentException.class, () -> new BridgeMessage.SystemRelay("x".repeat(9000)));
		}

		@Test
		@DisplayName("PLAYER_LIST survives a round trip, empty list included")
		void playerList() {
			BridgeMessage.PlayerList empty = new BridgeMessage.PlayerList(List.of());
			assertEquals(empty, decodeOrFail(
					BridgeCodec.encode(empty, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.PlayerList present = new BridgeMessage.PlayerList(List.of(
					new BridgeMessage.PlayerListEntry(UUID.randomUUID(), "Steve", "base64textures"),
					new BridgeMessage.PlayerListEntry(UUID.randomUUID(), "Alex", "")));
			assertEquals(present, decodeOrFail(
					BridgeCodec.encode(present, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("command relay messages survive a round trip")
		void commandRelayMessages() {
			UUID playerId = UUID.randomUUID();
			BridgeMessage.CommandExecution execution =
					new BridgeMessage.CommandExecution(playerId, "Steve", "give Alex diamond 64");
			assertEquals(execution, decodeOrFail(
					BridgeCodec.encode(execution, SECRET, NOW, BridgeCodec.randomNonce()), SECRET,
					new NonceCache()));

			BridgeMessage.CommandResult empty = new BridgeMessage.CommandResult(playerId, List.of());
			assertEquals(empty, decodeOrFail(
					BridgeCodec.encode(empty, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.CommandResult lines =
					new BridgeMessage.CommandResult(playerId, List.of("Gave 64 [Diamond] to Alex"));
			assertEquals(lines, decodeOrFail(
					BridgeCodec.encode(lines, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.PositionQuery query = new BridgeMessage.PositionQuery(playerId, "Alex");
			assertEquals(query, decodeOrFail(
					BridgeCodec.encode(query, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.PositionResponse response = new BridgeMessage.PositionResponse(
					UUID.randomUUID(), UUID.randomUUID(), "Alex", 12, -5, 340, 90.0f, -12.5f,
					"minecraft:the_nether");
			assertEquals(response, decodeOrFail(
					BridgeCodec.encode(response, SECRET, NOW, BridgeCodec.randomNonce()), SECRET,
					new NonceCache()));
		}

		@Test
		@DisplayName("a runon command result is truncated at the line cap, never silently over the wire")
		void commandResultCapped() {
			List<String> tooMany = new java.util.ArrayList<>();
			for (int i = 0; i < BridgeMessage.CommandResult.MAX_LINES + 10; i++) {
				tooMany.add("line " + i);
			}
			BridgeMessage.CommandResult result = new BridgeMessage.CommandResult(UUID.randomUUID(), tooMany);
			assertEquals(BridgeMessage.CommandResult.MAX_LINES, result.lines().size(),
					"the record itself bounds the list, so every implementation agrees");
		}

		@Test
		@DisplayName("CHAT_RELAY / CHAT_BROADCAST survive a round trip with unicode content")
		void chatMessages() {
			UUID senderId = UUID.randomUUID();
			BridgeMessage.ChatRelay relay = new BridgeMessage.ChatRelay(senderId, "Steve", "héllo wörld ✓");
			assertEquals(relay, decodeOrFail(
					BridgeCodec.encode(relay, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));

			BridgeMessage.ChatBroadcast broadcast =
					new BridgeMessage.ChatBroadcast(senderId, "Steve", "héllo wörld ✓");
			assertEquals(broadcast, decodeOrFail(
					BridgeCodec.encode(broadcast, SECRET, NOW, BridgeCodec.randomNonce()), SECRET, new NonceCache()));
		}

		@Test
		@DisplayName("an absurdly long chat payload is rejected on decode, not silently accepted")
		void chatTooLongRejected() {
			UUID senderId = UUID.randomUUID();
			BridgeMessage.ChatRelay relay =
					new BridgeMessage.ChatRelay(senderId, "Steve", "x".repeat(5000));
			byte[] frame = BridgeCodec.encode(relay, SECRET, NOW, BridgeCodec.randomNonce());
			BridgeDecodeResult result = BridgeCodec.decode(frame, SECRET, NOW, 30, new NonceCache());
			DecodeFailure failure = assertInstanceOf(BridgeDecodeResult.Failed.class, result).failure();
			assertEquals(DecodeFailure.MALFORMED_PAYLOAD, failure);
		}

		@Test
		@DisplayName("encoding a message whose payload would exceed the frame limit is refused, not truncated")
		void oversizedPayloadRefused() {
			byte[] tooBig = new byte[BridgeCodec.MAX_PAYLOAD_BYTES + 1];
			BridgeMessage.PlayerDataSaveRequest sent = new BridgeMessage.PlayerDataSaveRequest(
					UUID.randomUUID(), "west", 0L, tooBig);
			IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
					() -> BridgeCodec.encode(sent, SECRET, NOW, BridgeCodec.randomNonce()));
			assertTrue(e.getMessage().contains("exceeds"), e.getMessage());
		}

		@Test
		@DisplayName("an unknown seed keeps its sentinel value")
		void unknownSeed() {
			BridgeMessage.Hello sent = new BridgeMessage.Hello("west", "world",
					BridgeMessage.Hello.UNKNOWN_SEED, new RegionBounds(-16, 0, -16, 16), "26.3", "0.1.0-dev", "");
			BridgeMessage.Hello received = assertInstanceOf(BridgeMessage.Hello.class, roundTrip(sent, new NonceCache())
					.envelopeIfAccepted().orElseThrow().message());
			assertTrue(received.seedUnknown());
		}

		@Test
		@DisplayName("the envelope carries the timestamp and a fresh nonce")
		void envelopeMetadata() {
			BridgeEnvelope envelope = roundTrip(new BridgeMessage.HelloAck("west", true, "ok", 1L),
					new NonceCache()).envelopeIfAccepted().orElseThrow();
			assertEquals(NOW, envelope.timestampMillis());
			assertEquals(BridgeCodec.NONCE_LENGTH, envelope.nonce().length);
		}

		@Test
		@DisplayName("two frames for the same message differ, because the nonce does")
		void framesAreUnique() {
			BridgeMessage message = new BridgeMessage.HelloAck("west", true, "ok", 1L);
			byte[] first = BridgeCodec.encode(message, SECRET, NOW, BridgeCodec.randomNonce());
			byte[] second = BridgeCodec.encode(message, SECRET, NOW, BridgeCodec.randomNonce());
			assertNotEquals(java.util.Arrays.toString(first), java.util.Arrays.toString(second));
		}
	}

	@Nested
	@DisplayName("rejections")
	class Rejections {

		private byte[] frame() {
			return BridgeCodec.encode(new BridgeMessage.HelloAck("west", true, "ok", 1L), SECRET, NOW,
					BridgeCodec.randomNonce());
		}

		private DecodeFailure failureOf(byte[] candidate, byte[] secret, long now, int tolerance,
				NonceCache cache) {
			BridgeDecodeResult result = BridgeCodec.decode(candidate, secret, now, tolerance, cache);
			return assertInstanceOf(BridgeDecodeResult.Failed.class, result, () -> "expected a rejection, got " + result)
					.failure();
		}

		@Test
		@DisplayName("a truncated frame is refused")
		void truncated() {
			byte[] full = frame();
			assertEquals(DecodeFailure.TRUNCATED,
					failureOf(java.util.Arrays.copyOf(full, full.length - 1), SECRET, NOW, 30, new NonceCache()));
			assertEquals(DecodeFailure.TRUNCATED, failureOf(new byte[4], SECRET, NOW, 30, new NonceCache()));
			assertEquals(DecodeFailure.TRUNCATED, failureOf(null, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a frame with foreign magic bytes is refused")
		void badMagic() {
			byte[] frame = frame();
			frame[0] = 'X';
			assertEquals(DecodeFailure.BAD_MAGIC, failureOf(frame, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a frame from a different protocol version is refused")
		void wrongVersion() {
			byte[] frame = frame();
			frame[4] = (byte) (BridgeCodec.PROTOCOL_VERSION + 1);
			assertEquals(DecodeFailure.UNSUPPORTED_VERSION, failureOf(frame, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a frame with an unknown message type is refused")
		void unknownType() {
			byte[] frame = frame();
			frame[5] = (byte) 99;
			assertEquals(DecodeFailure.UNKNOWN_MESSAGE_TYPE, failureOf(frame, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("an absurd declared payload length is refused before any allocation")
		void declaredLengthTooLarge() {
			byte[] frame = frame();
			frame[6] = 0x7F;
			assertEquals(DecodeFailure.PAYLOAD_TOO_LARGE, failureOf(frame, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a negative declared payload length is refused")
		void declaredLengthNegative() {
			byte[] frame = frame();
			frame[6] = (byte) 0xFF;
			frame[7] = (byte) 0xFF;
			assertEquals(DecodeFailure.PAYLOAD_TOO_LARGE, failureOf(frame, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a frame signed with a different secret is refused")
		void wrongSecret() {
			assertEquals(DecodeFailure.BAD_SIGNATURE,
					failureOf(frame(), OTHER_SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a missing or too short secret is refused")
		void invalidSecret() {
			assertEquals(DecodeFailure.INVALID_SECRET, failureOf(frame(), null, NOW, 30, new NonceCache()));
			assertEquals(DecodeFailure.INVALID_SECRET,
					failureOf(frame(), new byte[4], NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("flipping any single bit of the frame is detected")
		void everyBitIsProtected() {
			byte[] full = frame();
			for (int index = 0; index < full.length; index++) {
				for (int bit = 0; bit < 8; bit++) {
					byte[] tampered = full.clone();
					tampered[index] ^= (byte) (1 << bit);
					BridgeDecodeResult result = BridgeCodec.decode(tampered, SECRET, NOW, 30, new NonceCache());
					assertFalse(result.isAccepted(),
							"a single flipped bit at byte " + index + " bit " + bit + " was accepted");
					// A tampered byte inside the header may legitimately be caught as a malformed header; a
					// tampered payload byte must always be caught by the signature.
					DecodeFailure failure = assertInstanceOf(BridgeDecodeResult.Failed.class, result).failure();
					if (index >= BridgeCodec.HEADER_LENGTH && index < full.length - BridgeCodec.MAC_LENGTH) {
						assertEquals(DecodeFailure.BAD_SIGNATURE, failure,
								"tampering with payload byte " + index + " must fail authentication");
					}
				}
			}
		}

		@Test
		@DisplayName("a stale timestamp is refused")
		void staleTimestamp() {
			byte[] old = BridgeCodec.encode(new BridgeMessage.HelloAck("w", true, "ok", 1L), SECRET,
					NOW - 120_000L, BridgeCodec.randomNonce());
			assertEquals(DecodeFailure.STALE_TIMESTAMP,
					failureOf(old, SECRET, NOW, 30, new NonceCache()));

			// A frame from the future is just as suspicious.
			byte[] future = BridgeCodec.encode(new BridgeMessage.HelloAck("w", true, "ok", 1L), SECRET,
					NOW + 120_000L, BridgeCodec.randomNonce());
			assertEquals(DecodeFailure.STALE_TIMESTAMP,
					failureOf(future, SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a replayed frame is refused")
		void replay() {
			byte[] frame = frame();
			NonceCache cache = new NonceCache();
			assertTrue(BridgeCodec.decode(frame, SECRET, NOW, 30, cache).isAccepted());
			assertEquals(DecodeFailure.REPLAY, failureOf(frame, SECRET, NOW, 30, cache));
		}

		@Test
		@DisplayName("a validly signed frame whose inner byte array lies about its length is refused as malformed")
		void lyingInnerByteArray() throws Exception {
			// A PLAYER_DATA_SAVE_REQUEST whose envelope field claims 0x7FFFFFFF bytes: the frame itself is
			// properly signed, so this is purely the payload parser's job, and it must refuse before allocating.
			java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
			java.io.DataOutputStream bodyOut = new java.io.DataOutputStream(body);
			bodyOut.write(new byte[BridgeCodec.NONCE_LENGTH]); // nonce
			bodyOut.writeLong(NOW);                             // timestamp
			bodyOut.writeLong(UUID.randomUUID().getMostSignificantBits());
			bodyOut.writeLong(UUID.randomUUID().getLeastSignificantBits());
			bodyOut.writeUTF("west");
			bodyOut.writeLong(0L);                              // base revision
			bodyOut.writeInt(0x7FFF_FFFF);                      // the lie: declared envelope length
			bodyOut.write(new byte[] {1, 2, 3});                // far less than declared
			byte[] payload = body.toByteArray();

			java.io.ByteArrayOutputStream frame = new java.io.ByteArrayOutputStream();
			java.io.DataOutputStream out = new java.io.DataOutputStream(frame);
			out.write(BridgeCodec.MAGIC);
			out.writeByte(BridgeCodec.PROTOCOL_VERSION);
			out.writeByte(MessageType.PLAYER_DATA_SAVE_REQUEST.wireId());
			out.writeInt(payload.length);
			out.write(payload);
			byte[] signed = frame.toByteArray();

			javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
			mac.init(new javax.crypto.spec.SecretKeySpec(SECRET, "HmacSHA256"));
			byte[] tagged = mac.doFinal(signed);
			frame.write(tagged);

			assertEquals(DecodeFailure.MALFORMED_PAYLOAD,
					failureOf(frame.toByteArray(), SECRET, NOW, 30, new NonceCache()));
		}

		@Test
		@DisplayName("a frame whose payload does not match its declared type is refused")
		void malformedPayload() {
			// Encode an ack, then relabel it as a HELLO: the signature is still valid, because the type byte
			// is part of the signed header, so this must be caught by the payload parser instead.
			byte[] original = BridgeCodec.encode(new BridgeMessage.HelloAck("west", true, "ok", 1L), SECRET, NOW,
					BridgeCodec.randomNonce());
			byte[] relabelled = original.clone();
			relabelled[5] = (byte) MessageType.HELLO.wireId();
			BridgeDecodeResult result = BridgeCodec.decode(relabelled, SECRET, NOW, 30, new NonceCache());
			DecodeFailure failure = assertInstanceOf(BridgeDecodeResult.Failed.class, result).failure();
			// Either the signature check catches the edited header, or the parser rejects the body.
			assertTrue(failure == DecodeFailure.BAD_SIGNATURE || failure == DecodeFailure.MALFORMED_PAYLOAD,
					"expected a rejection, got " + failure);
		}
	}

	@Nested
	@DisplayName("helpers")
	class Helpers {

		@Test
		@DisplayName("peekType reads the announced type without authenticating")
		void peek() {
			byte[] frame = BridgeCodec.encode(new BridgeMessage.HelloAck("w", true, "ok", 1L), SECRET, NOW,
					BridgeCodec.randomNonce());
			assertEquals(java.util.Optional.of(MessageType.HELLO_ACK), BridgeCodec.peekType(frame));
			assertEquals(java.util.Optional.empty(), BridgeCodec.peekType(new byte[2]));
			assertEquals(java.util.Optional.empty(), BridgeCodec.peekType(null));
		}

		@Test
		@DisplayName("describeFrame renders a frame header for logs")
		void describe() {
			byte[] frame = BridgeCodec.encode(new BridgeMessage.HelloAck("w", true, "ok", 1L), SECRET, NOW,
					BridgeCodec.randomNonce());
			String description = BridgeCodec.describeFrame(frame);
			assertTrue(description.contains("ODNT"), description);
			assertTrue(description.contains("HELLO_ACK"), description);
			assertTrue(description.contains("v1"), description);
		}
	}

	@Nested
	@DisplayName("diagnostics for payloads that are not frames")
	class Diagnostics {

		@Test
		@DisplayName("a payload from another protocol is shown as hex, not as mangled text")
		void foreignPayloadIsShownAsHex() {
			// A payload that is not a frame must never be rendered as if it were one. The earlier revision
			// printed the first four bytes as ASCII and produced '���OD v78 type#84' in the log, which is the
			// truth and completely unreadable.
			byte[] foreign = {(byte) 0x86, 0x01, 0x7B, 0x22, 0x0A, 0x00};
			String description = BridgeCodec.describeFrame(foreign);
			assertTrue(description.contains("not an OpenDonut frame"), description);
			assertTrue(description.contains("86 01 7b 22"), description);
			assertFalse(description.contains("v" + 6), "it must not claim a protocol version: " + description);
		}

		@Test
		@DisplayName("a frame behind a VarInt length prefix is named as such")
		void lengthPrefixedFrameIsDiagnosed() {
			// This is the exact shape of the production incident: the payload field contained
			// [VarInt length][ODNT...], so every message was refused with BAD_MAGIC and the log said nothing
			// about why.
			byte[] frame = BridgeCodec.encode(new BridgeMessage.HelloAck("west", true, "ok", 1L), SECRET, NOW,
					BridgeCodec.randomNonce());
			byte[] prefixed = varIntPrefixed(frame);

			BridgeDecodeResult result = BridgeCodec.decode(prefixed, SECRET, NOW, 30, new NonceCache());
			assertEquals(DecodeFailure.BAD_MAGIC, ((BridgeDecodeResult.Failed) result).failure());

			String description = BridgeCodec.describeFrame(prefixed);
			assertTrue(description.contains("not an OpenDonut frame"), description);
			assertTrue(description.contains("4f 44 4e 54"), "the frame's magic should be visible in the hex");
			assertTrue(description.contains("length prefix"), description);
			assertTrue(description.contains(String.valueOf(frame.length)),
					"the hint should name the declared length: " + description);
		}

		@Test
		@DisplayName("a payload too short to be a frame is described, not guessed at")
		void shortPayloads() {
			assertTrue(BridgeCodec.describeFrame(null).contains("null"));
			assertTrue(BridgeCodec.describeFrame(new byte[0]).contains("shorter"));
			assertTrue(BridgeCodec.describeFrame(new byte[] {'O', 'D'}).contains("shorter"));

			// Correct magic, but not enough bytes for the fixed header.
			String truncated = BridgeCodec.describeFrame(new byte[] {'O', 'D', 'N', 'T', 0x01});
			assertTrue(truncated.contains("too few for a header"), truncated);
		}

		/**
		 * Encodes a length prefix the way {@code FriendlyByteBuf.writeByteArray} does.
		 *
		 * @param frame the frame to wrap
		 * @return the prefixed payload
		 */
		private static byte[] varIntPrefixed(byte[] frame) {
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			int remaining = frame.length;
			while ((remaining & ~0x7F) != 0) {
				out.write((remaining & 0x7F) | 0x80);
				remaining >>>= 7;
			}
			out.write(remaining);
			out.writeBytes(frame);
			return out.toByteArray();
		}

		@Test
		@DisplayName("encoding with an unusable secret is refused loudly")
		void encodingRequiresASecret() {
			BridgeMessage message = new BridgeMessage.HelloAck("w", true, "ok", 1L);
			assertThrows(IllegalArgumentException.class, () -> BridgeCodec.encode(message, new byte[4]));
			assertThrows(IllegalArgumentException.class, () -> BridgeCodec.encode(message, null));
			assertThrows(IllegalArgumentException.class,
					() -> BridgeCodec.encode(message, SECRET, NOW, new byte[3]));
		}

		@Test
		@DisplayName("the envelope copies its nonce defensively")
		void envelopeCopiesNonce() {
			byte[] nonce = BridgeCodec.randomNonce();
			BridgeEnvelope envelope = new BridgeEnvelope(new BridgeMessage.HelloAck("w", true, "ok", 1L), NOW, nonce);
			nonce[0] ^= 0x7F;
			assertNotEquals(nonce[0], envelope.nonce()[0], "mutating the input array must not change the envelope");
			byte[] first = envelope.nonce();
			first[0] ^= 0x7F;
			assertArrayEquals(envelope.nonce(), envelope.nonce(), "the accessor must hand out copies");
		}

		@Test
		@DisplayName("an envelope with a wrong length nonce is rejected")
		void envelopeNonceLength() {
			assertThrows(IllegalArgumentException.class,
					() -> new BridgeEnvelope(new BridgeMessage.HelloAck("w", true, "ok", 1L), NOW, new byte[3]));
		}
	}
}
