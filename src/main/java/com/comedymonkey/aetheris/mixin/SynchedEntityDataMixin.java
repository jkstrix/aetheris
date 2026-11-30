package com.comedymonkey.aetheris.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.EntityDataChanges;

import net.minecraft.network.syncher.SynchedEntityData;

/**
 * Counts the changes to an entity's synched data (integration.EntityDataChanges), so that the entities' capture for the ray
 * tracer knows an entity has changed in a frame that is not a tick (EntityCapture.mark): a value set to another
 * ({@code set}, where the game itself finds it different), or values arriving from the server ({@code assignValues}).
 * Changes nothing the game sees, so it is not gated by the engine being on: a count kept while it is off is as good as
 * one not kept.
 */
@Mixin(SynchedEntityData.class)
public abstract class SynchedEntityDataMixin implements EntityDataChanges {
	@Unique
	private int aetheris$changeCount;

	@Inject(method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/syncher/SynchedEntityData$DataItem;setValue(Ljava/lang/Object;)V"))
	private void aetheris$changed(CallbackInfo ci) {
		aetheris$changeCount++;
	}

	@Inject(method = "assignValues", at = @At("HEAD"))
	private void aetheris$assigned(List<SynchedEntityData.DataValue<?>> values, CallbackInfo ci) {
		aetheris$changeCount++;
	}

	@Override
	public int aetheris$changes() {
		return aetheris$changeCount;
	}
}
