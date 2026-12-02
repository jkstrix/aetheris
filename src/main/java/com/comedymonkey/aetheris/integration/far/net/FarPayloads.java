package com.comedymonkey.aetheris.integration.far.net;

import java.util.UUID;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * The far terrain protocol's eight messages, how each is written and read, and their registration with NeoForge.
 * <p>
 * Every channel is registered optional, so a client with the mod joins a server without it and the reverse; whether
 * the other end has the mod is then a question of whether it has the hello's channel. Every message is handled on the
 * network thread: none of them needs the game's own thread, and a burst of tiles must not wait for a tick.
 * <p>
 * A reader trusts nothing: every count is checked against the protocol's limit and against the bytes actually there
 * before anything is allocated for it, so no message can make its receiver allocate more than the message is long.
 * A message that fails those checks is a broken or hostile peer, and the game disconnects it as it does for any
 * packet it cannot read.
 * <p>
 * This class is loaded on a dedicated server. It must not name a client class; the client's handling is whatever was
 * put in {@link #clientReceiver}.
 */
public final class FarPayloads {
	/** Takes what a client sent. Called on a network thread. */
	public interface ServerReceiver {
		void receive(ServerPlayer player, CustomPacketPayload message);
	}

	/** Takes what the server sent. Called on the client's network thread. */
	public interface ClientReceiver {
		void receive(CustomPacketPayload message);
	}

	/** Set while a server is running in this process (dedicated, or the one inside a client). */
	public static volatile ServerReceiver serverReceiver;
	/** Set once by the client's side of the mod; never on a dedicated server. */
	public static volatile ClientReceiver clientReceiver;

	private FarPayloads() {}

	/** For the mod bus. Registers the same channels on both sides, which is what makes them negotiable. */
	public static void register(RegisterPayloadHandlersEvent event) {
		PayloadRegistrar registrar = event.registrar(FarProtocol.CHANNEL_VERSION).optional().executesOn(HandlerThread.NETWORK);
		registrar.playToServer(Hello.TYPE, Hello.CODEC, (message, context) -> toServer(message, context.player()));
		registrar.playToServer(Request.TYPE, Request.CODEC, (message, context) -> toServer(message, context.player()));
		registrar.playToServer(Cancel.TYPE, Cancel.CODEC, (message, context) -> toServer(message, context.player()));
		registrar.playToClient(Welcome.TYPE, Welcome.CODEC, (message, context) -> toClient(message));
		registrar.playToClient(Tiles.TYPE, Tiles.CODEC, (message, context) -> toClient(message));
		registrar.playToClient(Part.TYPE, Part.CODEC, (message, context) -> toClient(message));
		registrar.playToClient(Status.TYPE, Status.CODEC, (message, context) -> toClient(message));
		registrar.playToClient(Materials.TYPE, Materials.CODEC, (message, context) -> toClient(message));
	}

	private static void toServer(CustomPacketPayload message, Object player) {
		ServerReceiver receiver = serverReceiver;
		if (receiver != null && player instanceof ServerPlayer serverPlayer)
			receiver.receive(serverPlayer, message);
	}

	private static void toClient(CustomPacketPayload message) {
		ClientReceiver receiver = clientReceiver;
		if (receiver != null)
			receiver.receive(message);
	}

	private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> channel(String name) {
		return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(FarProtocol.MOD_ID, name));
	}

	/** A count off the network: within the protocol's limit, and no more than the bytes left could hold. */
	private static int readCount(FriendlyByteBuf in, int limit, int bytesEach) {
		int count = in.readVarInt();
		if (count < 0 || count > limit || (long) count * bytesEach > in.readableBytes())
			throw new DecoderException("far terrain: a count of " + count + " does not fit its message");
		return count;
	}

	/** How many bytes a number takes written the game's way, seven bits at a time. */
	static int varIntBytes(int value) {
		int bytes = 1;
		while ((value & ~0x7F) != 0) {
			value >>>= 7;
			bytes++;
		}
		return bytes;
	}

	// ---- client to server

	/**
	 * The client's first word, and its word again whenever it finds itself in another dimension: the range of protocol
	 * versions it can speak, and what it would like.
	 */
	public record Hello(int oldestVersion, int newestVersion, int flags) implements CustomPacketPayload {
		public static final Type<Hello> TYPE = channel("far/hello");
		public static final StreamCodec<FriendlyByteBuf, Hello> CODEC = StreamCodec.of(
			(out, message) -> out.writeVarInt(message.oldestVersion).writeVarInt(message.newestVersion).writeVarInt(message.flags),
			in -> new Hello(in.readVarInt(), in.readVarInt(), in.readVarInt()));

		@Override
		public Type<Hello> type() {
			return TYPE;
		}
	}

	/**
	 * Asks for tiles, nearest first, and subscribes to each: the server sends the tile again whenever it changes, until
	 * the key is cancelled or the player is too far from it.
	 *
	 * @param keys  packed keys ({@link FarProtocol#pack}); the first {@code count} are meant
	 * @param haves what the client already holds for each ({@link FarProtocol#have}), or {@link FarProtocol#HAVE_NOTHING}
	 */
	public record Request(int session, long[] keys, long[] haves, int count) implements CustomPacketPayload {
		public static final Type<Request> TYPE = channel("far/request");
		public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(Request::write, Request::read);

		private static void write(FriendlyByteBuf out, Request message) {
			out.writeVarInt(message.session).writeVarInt(message.count);
			for (int i = 0; i < message.count; i++)
				out.writeLong(message.keys[i]).writeLong(message.haves[i]);
		}

		private static Request read(FriendlyByteBuf in) {
			int session = in.readVarInt(), count = readCount(in, FarProtocol.MAX_KEYS, 16);
			long[] keys = new long[count], haves = new long[count];
			for (int i = 0; i < count; i++) {
				keys[i] = in.readLong();
				haves[i] = in.readLong();
			}
			return new Request(session, keys, haves, count);
		}

		@Override
		public Type<Request> type() {
			return TYPE;
		}
	}

	/** Withdraws keys: what is queued for them is dropped and their changes are no longer sent. No keys means all of them. */
	public record Cancel(int session, long[] keys, int count) implements CustomPacketPayload {
		public static final Type<Cancel> TYPE = channel("far/cancel");
		public static final StreamCodec<FriendlyByteBuf, Cancel> CODEC = StreamCodec.of(Cancel::write, Cancel::read);

		private static void write(FriendlyByteBuf out, Cancel message) {
			out.writeVarInt(message.session).writeVarInt(message.count);
			for (int i = 0; i < message.count; i++)
				out.writeLong(message.keys[i]);
		}

		private static Cancel read(FriendlyByteBuf in) {
			int session = in.readVarInt(), count = readCount(in, FarProtocol.MAX_KEYS, 8);
			long[] keys = new long[count];
			for (int i = 0; i < count; i++)
				keys[i] = in.readLong();
			return new Cancel(session, keys, count);
		}

		@Override
		public Type<Cancel> type() {
			return TYPE;
		}
	}

	// ---- server to client

	/**
	 * The server's answer to a hello: the version to speak (0 when there is none in common, and then nothing else
	 * follows), a number for this session that every later message carries, which world and dimension this is, and the
	 * limits the client must keep to.
	 *
	 * @param world            the world's own id, made once and kept in its save folder: what the client files its cache under
	 * @param dimension        the dimension the server takes the player to be in, as "namespace:path"
	 * @param maxDistance      the furthest a tile's nearest edge may be from the player, in blocks
	 * @param maxQueue         the most keys the server holds waiting for this player
	 * @param maxSubscriptions the most keys this player may be subscribed to
	 * @param requestsPerSecond how many request and cancel messages a second the server reads; more are thrown away
	 * @param bytesPerSecond   what the server will send this player
	 * @param generationLevel  the coarsest level at which asking makes the server generate, or -1
	 * @param flags            FarProtocol.FLAG_*
	 */
	public record Welcome(int version, int session, UUID world, String dimension, int maxDistance, int maxQueue, int maxSubscriptions,
		int requestsPerSecond, int bytesPerSecond, int generationLevel, int flags) implements CustomPacketPayload {
		public static final Type<Welcome> TYPE = channel("far/welcome");
		/** The longest a dimension's name may be; the game's own ids are far shorter. */
		public static final int MAX_DIMENSION_LENGTH = 256;
		public static final StreamCodec<FriendlyByteBuf, Welcome> CODEC = StreamCodec.of(Welcome::write, Welcome::read);

		private static void write(FriendlyByteBuf out, Welcome message) {
			out.writeVarInt(message.version).writeVarInt(message.session);
			out.writeUUID(message.world).writeUtf(message.dimension, MAX_DIMENSION_LENGTH);
			out.writeVarInt(message.maxDistance).writeVarInt(message.maxQueue).writeVarInt(message.maxSubscriptions);
			out.writeVarInt(message.requestsPerSecond).writeVarInt(message.bytesPerSecond).writeVarInt(message.generationLevel);
			out.writeVarInt(message.flags);
		}

		private static Welcome read(FriendlyByteBuf in) {
			return new Welcome(in.readVarInt(), in.readVarInt(), in.readUUID(), in.readUtf(MAX_DIMENSION_LENGTH), in.readVarInt(),
				in.readVarInt(), in.readVarInt(), in.readVarInt(), in.readVarInt(), in.readVarInt(), in.readVarInt());
		}

		public boolean has(int flag) {
			return (flags & flag) != 0;
		}

		@Override
		public Type<Welcome> type() {
			return TYPE;
		}
	}

	/**
	 * Whole tiles, each exactly the bytes FarTileCodec made. The bytes say which tile they are, so no key is sent.
	 *
	 * @param tiles the first {@code count} are meant; the arrays are the encoder's own, not copies
	 */
	public record Tiles(int session, byte[][] tiles, int count) implements CustomPacketPayload {
		public static final Type<Tiles> TYPE = channel("far/tiles");
		public static final StreamCodec<FriendlyByteBuf, Tiles> CODEC = StreamCodec.of(Tiles::write, Tiles::read);

		private static void write(FriendlyByteBuf out, Tiles message) {
			out.writeVarInt(message.session).writeVarInt(message.count);
			for (int i = 0; i < message.count; i++)
				out.writeVarInt(message.tiles[i].length).writeBytes(message.tiles[i]);
		}

		private static Tiles read(FriendlyByteBuf in) {
			int session = in.readVarInt(), count = readCount(in, FarProtocol.MAX_BODY, 1);
			byte[][] tiles = new byte[count][];
			for (int i = 0; i < count; i++) {
				tiles[i] = new byte[readCount(in, FarProtocol.MAX_BODY, 1)];
				in.readBytes(tiles[i]);
			}
			return new Tiles(session, tiles, count);
		}

		/** How many bytes this message's body is, for counting against a bandwidth limit. */
		public int bytes() {
			int bytes = varIntBytes(session) + varIntBytes(count);
			for (int i = 0; i < count; i++)
				bytes += varIntBytes(tiles[i].length) + tiles[i].length;
			return bytes;
		}

		@Override
		public Type<Tiles> type() {
			return TYPE;
		}
	}

	/**
	 * A slice of one tile too large for a single message. The slices of a tile are sent in order with nothing of
	 * another sliced tile between them, so the receiver holds one tile being put together at a time.
	 *
	 * @param transfer a number the slices of one tile share
	 * @param total    the whole tile's length
	 * @param offset   where this slice goes in it
	 * @param data     the bytes are {@code length} of them starting at {@code from}: when sending, the whole tile's own
	 *                 array, so that slicing copies nothing
	 */
	public record Part(int session, int transfer, int total, int offset, byte[] data, int from, int length) implements CustomPacketPayload {
		public static final Type<Part> TYPE = channel("far/part");
		public static final StreamCodec<FriendlyByteBuf, Part> CODEC = StreamCodec.of(Part::write, Part::read);

		private static void write(FriendlyByteBuf out, Part message) {
			out.writeVarInt(message.session).writeVarInt(message.transfer).writeVarInt(message.total).writeVarInt(message.offset);
			out.writeVarInt(message.length).writeBytes(message.data, message.from, message.length);
		}

		private static Part read(FriendlyByteBuf in) {
			int session = in.readVarInt(), transfer = in.readVarInt(), total = in.readVarInt(), offset = in.readVarInt();
			byte[] data = new byte[readCount(in, FarProtocol.MAX_BODY, 1)];
			in.readBytes(data);
			return new Part(session, transfer, total, offset, data, 0, data.length);
		}

		public int bytes() {
			return varIntBytes(session) + varIntBytes(transfer) + varIntBytes(total) + varIntBytes(offset) + varIntBytes(length) + length;
		}

		@Override
		public Type<Part> type() {
			return TYPE;
		}
	}

	/**
	 * What palette entries stand for (review FS1): for each, a block state and a biome as the game's registry numbers,
	 * which a server and the clients joined to it share (TileRecolour.identity). Sent only to a client whose hello said
	 * FarProtocol.HELLO_TAKES_MATERIALS, each entry once a session, before the first tile that has it, so that the
	 * client can colour a tile again from its own textures as it arrives. Entries the server cannot answer for are left
	 * out, and keep the server's colours.
	 */
	public record Materials(int session, long[] entries, long[] identities, int count) implements CustomPacketPayload {
		public static final Type<Materials> TYPE = channel("far/materials");
		public static final StreamCodec<FriendlyByteBuf, Materials> CODEC = StreamCodec.of(Materials::write, Materials::read);

		private static void write(FriendlyByteBuf out, Materials message) {
			out.writeVarInt(message.session).writeVarInt(message.count);
			for (int i = 0; i < message.count; i++)
				out.writeLong(message.entries[i]).writeLong(message.identities[i]);
		}

		private static Materials read(FriendlyByteBuf in) {
			int session = in.readVarInt(), count = readCount(in, FarProtocol.MAX_KEYS, 16);
			long[] entries = new long[count], identities = new long[count];
			for (int i = 0; i < count; i++) {
				entries[i] = in.readLong();
				identities[i] = in.readLong();
			}
			return new Materials(session, entries, identities, count);
		}

		public int bytes() {
			return varIntBytes(session) + varIntBytes(count) + count * 16;
		}

		@Override
		public Type<Materials> type() {
			return TYPE;
		}
	}

	/** What became of keys that no tile is being sent for: FarProtocol.STATUS_* for each. */
	public record Status(int session, long[] keys, byte[] statuses, int count) implements CustomPacketPayload {
		public static final Type<Status> TYPE = channel("far/status");
		public static final StreamCodec<FriendlyByteBuf, Status> CODEC = StreamCodec.of(Status::write, Status::read);

		private static void write(FriendlyByteBuf out, Status message) {
			out.writeVarInt(message.session).writeVarInt(message.count);
			for (int i = 0; i < message.count; i++)
				out.writeLong(message.keys[i]).writeByte(message.statuses[i]);
		}

		private static Status read(FriendlyByteBuf in) {
			int session = in.readVarInt(), count = readCount(in, FarProtocol.MAX_KEYS, 9);
			long[] keys = new long[count];
			byte[] statuses = new byte[count];
			for (int i = 0; i < count; i++) {
				keys[i] = in.readLong();
				statuses[i] = in.readByte();
			}
			return new Status(session, keys, statuses, count);
		}

		public int bytes() {
			return varIntBytes(session) + varIntBytes(count) + count * 9;
		}

		@Override
		public Type<Status> type() {
			return TYPE;
		}
	}
}
