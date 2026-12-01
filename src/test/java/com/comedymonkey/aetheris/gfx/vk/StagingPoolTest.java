package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** The staging buffers of the Vulkan device's buffer writes: a full one still read is never waited for, another is taken. */
class StagingPoolTest {
	private int made;
	private final StagingPool<String> pool = new StagingPool<>(100, () -> "staging " + made++);
	/** The buffers work sent and not yet done reads, as the device would say. */
	private final Set<String> inFlight = new HashSet<>();

	private long take(long bytes) {
		return pool.take(bytes, inFlight::contains);
	}

	@Test
	void bytesFollowOneAnotherFourByteAligned() {
		assertEquals(0, take(10));
		assertEquals(12, take(4));
		assertEquals(16, take(84));
		assertEquals("staging 0", pool.buffer());
		assertEquals(1, pool.made());
	}

	@Test
	void aFullBufferNothingReadsIsBegunAgain() {
		take(60);
		assertEquals(0, take(60), "nothing reads the first bytes any longer");
		assertEquals("staging 0", pool.buffer());
		assertEquals(1, pool.made());
	}

	@Test
	void aFullBufferTheBatchReadsIsNotOverwrittenNorWaitedFor() {
		take(60);
		pool.readByBatch();
		assertEquals(0, take(60));
		assertEquals("staging 1", pool.buffer(), "another buffer, not a wait for the GPU");
		pool.readByBatch();
		assertEquals(List.of("staging 0", "staging 1"), pool.batchSent(), "the batch's submission keeps both until it is done");
	}

	@Test
	void aFullBufferStillReadBySentWorkIsLeftUntilThatWorkIsDone() {
		take(60);
		pool.readByBatch();
		inFlight.addAll(pool.batchSent());
		take(60);
		assertEquals("staging 1", pool.buffer());
		take(60);
		assertEquals("staging 1", pool.buffer(), "the second, read by nothing, is begun again");
		pool.readByBatch();
		inFlight.addAll(pool.batchSent());
		take(60);
		assertEquals("staging 2", pool.buffer(), "both earlier ones are still read");
		inFlight.remove("staging 0");
		take(60);
		take(60);
		assertEquals("staging 2", pool.buffer(), "the third is read by nothing, so begun again");
		pool.readByBatch();
		take(60);
		assertEquals("staging 0", pool.buffer(), "the first is free again once its work is done");
		assertEquals(3, pool.made());
	}

	@Test
	void idleBeginsTheBufferAgainUnlessTheBatchBeingGatheredReadsIt() {
		take(60);
		pool.idle();
		assertEquals(0, take(60));
		pool.readByBatch();
		pool.idle();
		long next = take(20);
		assertTrue(next >= 60, "commands gathered and not yet sent still read the first bytes");
		assertEquals("staging 0", pool.buffer());
		pool.batchSent();
		pool.idle();
		assertEquals(0, take(20));
	}

	@Test
	void moreThanABufferHoldsIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> take(101));
		assertNotSame(null, pool.buffer());
	}
}
