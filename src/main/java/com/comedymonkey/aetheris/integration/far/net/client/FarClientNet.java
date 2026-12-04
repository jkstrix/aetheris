package com.comedymonkey.aetheris.integration.far.net.client;

import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.store.FarStore;
import com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture;
import com.comedymonkey.aetheris.integration.far.net.FarClientLink;
import com.comedymonkey.aetheris.integration.far.net.FarPayloads;
import com.comedymonkey.aetheris.integration.far.net.FarProtocol;
import com.comedymonkey.aetheris.integration.far.net.FarWorldIdentity;
import com.comedymonkey.aetheris.integration.far.server.FarServer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Joins {@link FarClientLink} to the real client: decides, for the world and dimension the player is in, what stands
 * behind the link, and keeps deciding as that changes.
 * <ul>
 * <li>A world hosted by this game (singleplayer, or a LAN world's host): the integrated server's own store.</li>
 * <li>A server that has the hello's channel: say hello, and on its welcome open the cache filed under the server's
 * address and the world's id, and ask the server for tiles.</li>
 * <li>Any other server: the cache filed under the server's address, filled by the client's own capture.</li>
 * </ul>
 * Whether a server has the mod needs no waiting: NeoForge settles which channels both ends have before the player is
 * in the world. A server that has the channel and still does not answer within a few seconds is treated as not having
 * it.
 * <p>
 * Client only. Nothing that a dedicated server loads may name this class.
 */
public final class FarClientNet {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris/FarClient");
	/** Ticks to wait for a welcome before making do without the server. */
	private static final int WELCOME_TIMEOUT = 100;
	private static final int CACHE_THREADS = 2;
	/** Messages of tiles that may wait to be decoded; beyond it they are dropped and asked for again. */
	private static final int DECODE_BACKLOG = 256;

	private static FarClientNet installed;
	private static volatile boolean wantGeneration = true;

	private final Minecraft minecraft = Minecraft.getInstance();
	private final FarClientLink link;
	private ClientPacketListener boundConnection;
	private ResourceKey<Level> boundDimension;
	private boolean awaitingWelcome, gaveUp;
	private long ticks, helloTick;

	private FarClientNet() {
		ThreadPoolExecutor decoder = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(DECODE_BACKLOG), runnable -> {
			Thread thread = new Thread(runnable, "Aetheris far decode");
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		this.link = new FarClientLink(decoder);
		// a dedicated server's tiles have map colours: put this game's own texture colours in, where the server says what they are
		link.recolourWith(ClientFarCapture::recolour);
		// and tiles stored with the colours of other textures (a resource pack since changed) are given this game's own as they are read
		link.recolourStoredWith(ClientFarCapture::recolourStored);
	}

	/**
	 * To be called once, on the client, while the mod is being constructed.
	 *
	 * @return the far terrain source for the renderer, and (its {@code sink()}) where the client's capture hands tiles in
	 */
	public static synchronized FarClientLink install() {
		if (installed == null) {
			FarClientNet net = new FarClientNet();
			installed = net;
			FarPayloads.clientReceiver = message -> {
				if (message instanceof FarPayloads.Welcome welcome)
					// which store to open is decided on the client's thread, where the world is known
					net.minecraft.execute(() -> net.onWelcome(welcome));
				else
					net.link.receive(message);
			};
			NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> net.tick());
			NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> net.unbind());
		}
		return installed.link;
	}

	/** Whether the server is asked to generate terrain nobody has visited. Takes effect at the next hello. */
	public static void wantGeneration(boolean want) {
		wantGeneration = want;
	}

	private void tick() {
		ticks++;
		if (minecraft.level == null || minecraft.player == null) {
			unbind();
			return;
		}
		ClientPacketListener connection = minecraft.player.connection;
		ResourceKey<Level> dimension = minecraft.level.dimension();
		if (connection != boundConnection || dimension != boundDimension) {
			unbind();
			boundConnection = connection;
			boundDimension = dimension;
			begin();
		} else if (awaitingWelcome && ticks - helloTick > WELCOME_TIMEOUT) {
			awaitingWelcome = false;
			LOGGER.info("Far terrain: the server did not answer; using only what this game has seen");
			attachLocal(addressCache());
		} else if (awaitingWelcome && (ticks - helloTick) % 20 == 0)
			// said again once a second: the first may have reached the server before it had finished letting the player in
			sayHello();
		else if (link.mode() == FarClientLink.Mode.NONE && !awaitingWelcome && !gaveUp)
			// the integrated server had not opened this dimension's store yet
			begin();
		link.tick(minecraft.player.getBlockX(), minecraft.player.getBlockZ(), minecraft.level.getGameTime());
	}

	private void unbind() {
		if (boundConnection == null)
			return;
		boundConnection = null;
		boundDimension = null;
		awaitingWelcome = gaveUp = false;
		link.detach();
	}

	private void begin() {
		if (minecraft.hasSingleplayerServer()) {
			FarStore store = FarServer.store(boundDimension);
			if (store != null)
				link.attachShared(store);
		} else if (boundConnection.hasChannel(FarPayloads.Hello.TYPE)) {
			sayHello();
			awaitingWelcome = true;
			helloTick = ticks;
		} else
			attachLocal(addressCache());
	}

	private void sayHello() {
		boundConnection.send(new FarPayloads.Hello(FarProtocol.OLDEST_VERSION, FarProtocol.VERSION,
			(wantGeneration ? FarProtocol.HELLO_WANTS_GENERATION : 0) | FarProtocol.HELLO_KNOWS_PRUNED | FarProtocol.HELLO_TAKES_MATERIALS));
	}

	private void onWelcome(FarPayloads.Welcome welcome) {
		// a welcome for a dimension we have since left answers a hello that no longer matters; another is on its way
		if (boundDimension == null || !welcome.dimension().equals(boundDimension.location().toString()))
			return;
		if (!awaitingWelcome) {
			// The answer to a hello that was said twice. The server began a new session with each, and only the last counts.
			if (link.mode() == FarClientLink.Mode.REMOTE && welcome.version() != 0 && welcome.has(FarProtocol.FLAG_SERVING))
				link.rewelcome(welcome);
			return;
		}
		awaitingWelcome = false;
		Path folder = FarWorldIdentity.forServer(minecraft.gameDirectory.toPath(), address(), welcome.world(), welcome.dimension());
		if (welcome.version() == 0 || !welcome.has(FarProtocol.FLAG_SERVING)) {
			LOGGER.info("Far terrain: the server {}; using only what this game has seen",
				welcome.version() == 0 ? "speaks no version of the protocol this game does" : "does not serve this dimension");
			attachLocal(folder);
			return;
		}
		FarStore cache = open(folder);
		if (cache == null)
			return;
		ClientPacketListener connection = boundConnection;
		// (closed on a thread of its own when let go of, not in the middle of a change of dimension: review FAR5)
		link.attachRemote(cache, cache, cache::closeInBackground, welcome, connection::send);
		LOGGER.info("Far terrain from the server: reach {} blocks, {} KiB/s, generation {}, underground {}", welcome.maxDistance(),
			welcome.bytesPerSecond() / 1024, welcome.has(FarProtocol.FLAG_GENERATES) ? "on" : "off",
			welcome.has(FarProtocol.FLAG_STRIPS_UNDERGROUND) ? "not sent" : "sent");
	}

	private Path addressCache() {
		return FarWorldIdentity.forAddress(minecraft.gameDirectory.toPath(), address(), boundDimension.location().toString());
	}

	/** The address the player joined by, or null where the game keeps none (a LAN world found on the network list). */
	private String address() {
		ServerData server = minecraft.getCurrentServer();
		return server != null ? server.ip : null;
	}

	private void attachLocal(Path folder) {
		FarStore cache = open(folder);
		if (cache != null)
			link.attachLocal(cache, cache, cache::closeInBackground);
	}

	private FarStore open(Path folder) {
		try {
			FarStore store = FarStore.open(folder, CACHE_THREADS);
			// (islands over a void keep their shape at the coarser levels: FarReducer)
			if (store != null && minecraft.level != null)
				store.setVoidBelow(!minecraft.level.dimensionType().hasSkyLight() && !minecraft.level.dimensionType().hasCeiling());
			return store;
		} catch (RuntimeException e) {
			// without this a store that cannot open would be tried again every tick
			gaveUp = true;
			LOGGER.error("Far terrain: could not open the cache in {}", folder, e);
			return null;
		}
	}
}
