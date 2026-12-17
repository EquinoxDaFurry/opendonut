package net.opendonut.fabric.mixin;

import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.phys.HitResult;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.opendonut.fabric.OpenDonutMod;

/**
 * The hook that lets ender pearls cross region borders: when a pearl lands outside this backend's region,
 * the vanilla landing would teleport the owner locally — straight into land this server does not own, where
 * containment would immediately drag them back. This hook offers the landing to OpenDonut first, which
 * replaces the local teleport with an ordinary transfer to the landing coordinates (or refunds the pearl
 * when it flew too far past the border). Landings inside the region pass through untouched.
 */
@Mixin(ThrownEnderpearl.class)
abstract class ThrownEnderpearlMixin {

	@Inject(method = "onHit(Lnet/minecraft/world/phys/HitResult;)V", at = @At("HEAD"), cancellable = true)
	private void opendonut$onHit(HitResult result, CallbackInfo ci) {
		if (OpenDonutMod.current() != null
				&& OpenDonutMod.current().onEnderPearlHit((ThrownEnderpearl) (Object) this, result)) {
			ci.cancel();
		}
	}
}
