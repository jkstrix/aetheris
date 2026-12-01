package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

class ServerCapturePendingTest {
	@Test
	void refusedChunksAreRememberedPerDimension() {
		ServerCapturePending pending = new ServerCapturePending();
		pending.mark(Level.OVERWORLD, ChunkPos.asLong(1, 2));
		pending.mark(Level.NETHER, ChunkPos.asLong(3, 4));
		assertEquals(2, pending.size());
		pending.clear();
		assertEquals(0, pending.size());
	}
}