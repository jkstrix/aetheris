package com.comedymonkey.worldrender.gfx.gl46;

import org.lwjgl.opengl.GL32;

import com.comedymonkey.worldrender.gfx.api.GpuFence;

final class Gl46Fence implements GpuFence {
	private long sync;
	private boolean signaled;

	Gl46Fence(long sync) {
		this.sync = sync;
	}

	@Override
	public String label() {
		return "fence";
	}

	@Override
	public boolean isSignaled() {
		if (signaled)
			return true;
		if (sync == 0)
			throw new IllegalStateException("fence was closed");
		int result = GL32.glClientWaitSync(sync, 0, 0);
		signaled = result == GL32.GL_ALREADY_SIGNALED || result == GL32.GL_CONDITION_SATISFIED;
		return signaled;
	}

	@Override
	public void close() {
		if (sync == 0)
			return;
		GL32.glDeleteSync(sync);
		sync = 0;
	}
}
