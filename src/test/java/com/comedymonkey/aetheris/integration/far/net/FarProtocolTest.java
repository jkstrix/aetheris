package com.comedymonkey.aetheris.integration.far.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** The protocol's own pieces: keys, messages on the wire, slicing and putting together, and where a cache is filed. */
class FarProtocolTest {
	@Test
	void keysRoundTripIncludingNegativeCoordinatesAndTheEdgesOfTheWorld() {
		for (int[] k : new int[][] {{0, 0, 0}, {0, 1, 2}, {0, -1, -1}, {8, -3, 7}, {0, 1_875_000, -1_875_000}, {3, -(1 << 29), (1 << 29) - 1}}) {
			FarTileKey key = new FarTileKey(k[0], k[1], k[2]);
			assertTrue(FarProtocol.packs(key));
			long packed = FarProtocol.pack(key);
			assertTrue(FarProtocol.valid(packed));
			assertEquals(key, FarProtocol.unpack(packed));
		}
		assertFalse(FarProtocol.packs(new FarTileKey(0, 1 << 29, 0)));
		assertFalse(FarProtocol.packs(new FarTileKey(0, 0, -(1 << 29) - 1)));
	}

	@Test
	void aLevelThatDoesNotExistIsSeenBeforeItIsUsed() {
		long hostile = FarProtocol.pack(12, 0, 0);
		assertFalse(FarProtocol.valid(hostile));
		assertThrows(IllegalArgumentException.class, () -> FarProtocol.unpack(hostile));
		// and measuring how far away it is, which happens before the check in no code path, still does not throw
		FarProtocol.distance(hostile, 0, 0);
	}

	@Test
	void distanceIsToTheNearestEdgeAndDoesNotOverflow() {
		long chunk = FarProtocol.pack(0, 2, -1);
		assertEquals(0, FarProtocol.distance(chunk, 40, -5));
		assertEquals(32, FarProtocol.distance(chunk, 0, -5));
		assertEquals(100, FarProtocol.distance(chunk, 40, 99));
		// the coarsest tile is 4096 blocks wide: inside it is distance 0 wherever in it
		assertEquals(0, FarProtocol.distance(FarProtocol.pack(8, 0, 0), 4000, 17));
		assertEquals(1, FarProtocol.distance(FarProtocol.pack(8, 0, 0), 4096, 17));
		// a corner far beyond what an int of blocks can hold
		long far = FarProtocol.pack(8, (1 << 29) - 1, 0);
		assertEquals(((1L << 29) - 1) * 4096, FarProtocol.distance(far, 0, 0));
	}

	@Test
	void whatTheClientHoldsDecidesWhetherATileIsNewer() {
		assertTrue(FarProtocol.newer(FarTile.KIND_ROUGH, 0, FarProtocol.HAVE_NOTHING));
		long have = FarProtocol.have(FarTile.KIND_GENERATED, 500);
		assertFalse(FarProtocol.newer(FarTile.KIND_GENERATED, 500, have));
		assertFalse(FarProtocol.newer(FarTile.KIND_GENERATED, 499, have));
		assertTrue(FarProtocol.newer(FarTile.KIND_GENERATED, 501, have));
		assertTrue(FarProtocol.newer(FarTile.KIND_SEEN, 1, have));
		assertFalse(FarProtocol.newer(FarTile.KIND_ROUGH, 9999, have));
		assertEquals(FarProtocol.HAVE_NOTHING, FarProtocol.have((FarTile) null));
		// a stamp that would spill into the kind's byte is not sent as one
		assertEquals(FarProtocol.HAVE_NOTHING, FarProtocol.have(FarTile.KIND_SEEN, -5));
	}

	@Test
	void everyMessageSurvivesTheWire() {
		FarPayloads.Hello hello = FarTesting.wire(new FarPayloads.Hello(1, 3, FarProtocol.HELLO_WANTS_GENERATION));
		assertEquals(new FarPayloads.Hello(1, 3, 1), hello);

		UUID world = UUID.randomUUID();
		FarPayloads.Welcome welcome = new FarPayloads.Welcome(1, 77, world, "minecraft:overworld", 8192, 1024, 8192, 20, 512_000, 2,
			FarProtocol.FLAG_SERVING | FarProtocol.FLAG_GENERATES);
		assertEquals(welcome, FarTesting.wire(welcome));
		assertTrue(welcome.has(FarProtocol.FLAG_SERVING));
		assertFalse(welcome.has(FarProtocol.FLAG_STRIPS_UNDERGROUND));

		long[] keys = new long[FarProtocol.MAX_KEYS], haves = new long[FarProtocol.MAX_KEYS];
		byte[] statuses = new byte[FarProtocol.MAX_KEYS];
		for (int i = 0; i < keys.length; i++) {
			keys[i] = FarProtocol.pack(i % 9, -i, i * 7);
			haves[i] = i % 3 == 0 ? FarProtocol.HAVE_NOTHING : FarProtocol.have(FarTile.KIND_SEEN, i);
			statuses[i] = (byte) (i % 6);
		}
		// the largest of each still fits the size limit, which wire() checks
		FarPayloads.Request request = FarTesting.wire(new FarPayloads.Request(5, keys, haves, keys.length));
		assertEquals(5, request.session());
		assertArrayEquals(keys, request.keys());
		assertArrayEquals(haves, request.haves());
		FarPayloads.Cancel cancel = FarTesting.wire(new FarPayloads.Cancel(5, keys, keys.length));
		assertArrayEquals(keys, cancel.keys());
		assertEquals(0, FarTesting.wire(new FarPayloads.Cancel(5, new long[0], 0)).count());
		FarPayloads.Status status = FarTesting.wire(new FarPayloads.Status(5, keys, statuses, keys.length));
		assertArrayEquals(keys, status.keys());
		assertArrayEquals(statuses, status.statuses());
	}

	@Test
	void aMessageSaysItsOwnSizeExactly() {
		byte[][] tiles = { new byte[1], new byte[200], new byte[20_000] };
		assertEquals(written(FarPayloads.Tiles.CODEC::encode, new FarPayloads.Tiles(300, tiles, 3)), new FarPayloads.Tiles(300, tiles, 3).bytes());
		FarPayloads.Part part = new FarPayloads.Part(1, 70_000, 2_000_000, 1_500_000, new byte[40_000], 100, 30_000);
		assertEquals(written(FarPayloads.Part.CODEC::encode, part), part.bytes());
		FarPayloads.Status status = new FarPayloads.Status(9, new long[200], new byte[200], 200);
		assertEquals(written(FarPayloads.Status.CODEC::encode, status), status.bytes());
	}

	private static <T> int written(java.util.function.BiConsumer<FriendlyByteBuf, T> encoder, T message) {
		FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
		encoder.accept(buffer, message);
		return buffer.readableBytes();
	}

	@Test
	void aCountLargerThanItsMessageIsRefusedBeforeAnythingIsAllocated() {
		// a request that claims the most keys allowed and carries none
		FriendlyByteBuf lying = new FriendlyByteBuf(Unpooled.buffer());
		lying.writeVarInt(1).writeVarInt(FarProtocol.MAX_KEYS);
		assertThrows(DecoderException.class, () -> FarPayloads.Request.CODEC.decode(lying));

		// one that claims two thousand million
		FriendlyByteBuf huge = new FriendlyByteBuf(Unpooled.buffer());
		huge.writeVarInt(1).writeVarInt(Integer.MAX_VALUE);
		huge.writeBytes(new byte[64]);
		assertThrows(DecoderException.class, () -> FarPayloads.Request.CODEC.decode(huge));
		FriendlyByteBuf negative = new FriendlyByteBuf(Unpooled.buffer());
		negative.writeVarInt(1).writeVarInt(-1);
		assertThrows(DecoderException.class, () -> FarPayloads.Cancel.CODEC.decode(negative));

		// a tile that says it is longer than what follows
		FriendlyByteBuf tiles = new FriendlyByteBuf(Unpooled.buffer());
		tiles.writeVarInt(1).writeVarInt(1).writeVarInt(30_000).writeBytes(new byte[10]);
		assertThrows(DecoderException.class, () -> FarPayloads.Tiles.CODEC.decode(tiles));
		FriendlyByteBuf part = new FriendlyByteBuf(Unpooled.buffer());
		part.writeVarInt(1).writeVarInt(1).writeVarInt(100).writeVarInt(0).writeVarInt(Integer.MAX_VALUE);
		assertThrows(DecoderException.class, () -> FarPayloads.Part.CODEC.decode(part));
	}

	// ---- slicing and putting together

	private static List<byte[]> through(TilePacker packer, TileAssembler assembler, int session) {
		List<byte[]> received = new ArrayList<>();
		for (CustomPacketPayload message = packer.next(session); message != null; message = packer.next(session)) {
			CustomPacketPayload arrived = FarTesting.wire(message);
			assertEquals(written(arrived), TilePacker.bytes(message));
			if (arrived instanceof FarPayloads.Tiles tiles)
				for (int i = 0; i < tiles.count(); i++)
					received.add(tiles.tiles()[i]);
			else {
				byte[] whole = assembler.accept((FarPayloads.Part) arrived);
				if (whole != null)
					received.add(whole);
			}
		}
		return received;
	}

	private static int written(CustomPacketPayload message) {
		return message instanceof FarPayloads.Tiles tiles ? written(FarPayloads.Tiles.CODEC::encode, tiles)
			: written(FarPayloads.Part.CODEC::encode, (FarPayloads.Part) message);
	}

	@Test
	void smallTilesAreGatheredAndLargeOnesSlicedAndAllArriveWholeAndInOrder() {
		Random random = new Random(7);
		// (the largest under the protocol's limit for a tile, FarProtocol.MAX_TILE_BYTES)
		int[] sizes = { 100, 5_000, 31_000, 1, 90_000, 31_965, 31_966, 250_000, 12, 12, 12, 40_000 };
		TilePacker packer = new TilePacker();
		List<byte[]> sent = new ArrayList<>();
		for (int size : sizes) {
			byte[] tile = new byte[size];
			random.nextBytes(tile);
			sent.add(tile);
			packer.add(tile);
		}
		assertEquals(sizes.length, packer.size());
		List<byte[]> received = through(packer, new TileAssembler(), 3);
		assertEquals(0, packer.size());
		assertEquals(sent.size(), received.size());
		for (int i = 0; i < sent.size(); i++)
			assertArrayEquals(sent.get(i), received.get(i), "tile " + i);
	}

	@Test
	void smallTilesShareAMessage() {
		TilePacker packer = new TilePacker();
		for (int i = 0; i < 10; i++)
			packer.add(new byte[1000]);
		FarPayloads.Tiles first = (FarPayloads.Tiles) packer.next(1);
		assertEquals(10, first.count());
		assertNull(packer.next(1));
	}

	@Test
	void slicesThatDoNotFitTogetherAreThrownAway() {
		byte[] tile = new byte[100_000];
		new Random(1).nextBytes(tile);
		TilePacker packer = new TilePacker();
		packer.add(tile);
		List<FarPayloads.Part> parts = new ArrayList<>();
		for (CustomPacketPayload message = packer.next(1); message != null; message = packer.next(1))
			parts.add((FarPayloads.Part) message);
		assertTrue(parts.size() >= 4);

		// one slice missing from the middle
		TileAssembler assembler = new TileAssembler();
		for (int i = 0; i < parts.size(); i++)
			if (i != 1)
				assertNull(assembler.accept(parts.get(i)));
		assertTrue(assembler.discarded() > 0);

		// a slice of another transfer in between
		assembler = new TileAssembler();
		assertNull(assembler.accept(parts.get(0)));
		FarPayloads.Part stranger = parts.get(1);
		assertNull(assembler.accept(new FarPayloads.Part(1, stranger.transfer() + 1, stranger.total(), stranger.offset(), stranger.data(), stranger.from(), stranger.length())));
		assertNull(assembler.accept(parts.get(1)));

		// after all that, a clean run still works
		byte[] whole = null;
		for (FarPayloads.Part part : parts)
			whole = assembler.accept(part);
		assertArrayEquals(tile, whole);
	}

	@Test
	void aHostileFirstSliceCannotMakeTheClientAllocateWithoutBound() {
		TileAssembler assembler = new TileAssembler();
		byte[] data = new byte[10];
		assertNull(assembler.accept(new FarPayloads.Part(1, 1, Integer.MAX_VALUE, 0, data, 0, 10)));
		assertNull(assembler.accept(new FarPayloads.Part(1, 1, FarProtocol.MAX_TILE_BYTES + 1, 0, data, 0, 10)));
		assertNull(assembler.accept(new FarPayloads.Part(1, 1, -5, 0, data, 0, 10)));
		assertNull(assembler.accept(new FarPayloads.Part(1, 1, 5, 0, data, 0, 10)));
		// a later slice whose offset and length overflow together
		assertNull(assembler.accept(new FarPayloads.Part(1, 2, 100, 0, data, 0, 10)));
		assertNull(assembler.accept(new FarPayloads.Part(1, 2, 100, Integer.MAX_VALUE, data, 0, 10)));
		assertEquals(5, assembler.discarded());
	}

	// ---- where a cache is filed

	@Test
	void aCacheFolderCannotClimbOutOfItsPlaceWhateverTheServerCallsItsDimension() {
		Path game = Path.of("game").toAbsolutePath();
		Path servers = game.resolve("aetheris").resolve("far").resolve("servers");
		UUID world = UUID.randomUUID();
		Path nether = FarWorldIdentity.forServer(game, "play.example.com", world, "minecraft:the_nether");
		assertTrue(nether.endsWith(Path.of(world.toString(), "minecraft", "the_nether")), nether.toString());
		assertTrue(nether.startsWith(servers));
		Path worldFolder = nether.getParent().getParent();
		for (String hostile : new String[] {"../../..", "minecraft:../../../etc", "..:..", "a:b/../../c", "C:\\Windows", "/absolute", "", ":", "a:b\0c"}) {
			Path folder = FarWorldIdentity.forServer(game, "play.example.com", world, hostile).normalize();
			assertTrue(folder.startsWith(worldFolder), hostile + " gave " + folder);
		}
	}

	@Test
	void aServerCannotWriteIntoTheCacheOfAnotherByClaimingItsId() {
		Path game = Path.of("game").toAbsolutePath();
		UUID world = UUID.randomUUID();
		Path honest = FarWorldIdentity.forServer(game, "play.example.com", world, "minecraft:overworld");
		Path impostor = FarWorldIdentity.forServer(game, "evil.example.com", world, "minecraft:overworld");
		assertFalse(honest.equals(impostor));
		// and two worlds behind one address are kept apart by their ids
		assertFalse(honest.equals(FarWorldIdentity.forServer(game, "play.example.com", UUID.randomUUID(), "minecraft:overworld")));
		assertEquals(honest, FarWorldIdentity.forServer(game, "play.example.com", world, "minecraft:overworld"));
	}

	@Test
	void addressesGetFoldersOfTheirOwn() {
		Path game = Path.of("game").toAbsolutePath();
		Path a = FarWorldIdentity.forAddress(game, "play.example.com:25565", "minecraft:overworld");
		Path b = FarWorldIdentity.forAddress(game, "play.example.com_25565", "minecraft:overworld");
		assertFalse(a.equals(b), "two addresses that reduce to the same letters");
		assertEquals(a, FarWorldIdentity.forAddress(game, " Play.Example.com:25565 ", "minecraft:overworld"));
		assertTrue(a.normalize().startsWith(game.resolve("aetheris").resolve("far").resolve("addresses")));
		assertTrue(FarWorldIdentity.forAddress(game, null, "minecraft:overworld").toString().contains("unknown"));
		assertTrue(FarWorldIdentity.forAddress(game, "../../evil", "x:y").normalize().startsWith(game.resolve("aetheris")));
	}
}
