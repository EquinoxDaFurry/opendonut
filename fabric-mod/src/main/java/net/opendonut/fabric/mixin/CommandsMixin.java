package net.opendonut.fabric.mixin;

import com.mojang.brigadier.ParseResults;

import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.opendonut.fabric.OpenDonutMod;

/**
 * The one hook the cross-server command relay needs: every player-issued command passes through
 * {@code Commands.performCommand} after chat-signature bookkeeping is done and before anything executes,
 * which is exactly the moment a command can be forwarded instead of run.
 *
 * <p>Console and function sources pass straight through — the relay only ever consumes commands a
 * <em>player</em> issued, and the remote execution this enables runs by a console source, which is what
 * keeps the hook from recursing on its own forwarded commands.
 */
@Mixin(Commands.class)
abstract class CommandsMixin {

	@Inject(method = "performCommand(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V",
			at = @At("HEAD"), cancellable = true)
	private void opendonut$onPerformCommand(
			ParseResults<CommandSourceStack> parse, String command, CallbackInfo ci) {
		if (parse == null || parse.getContext() == null) {
			return;
		}
		if (!(parse.getContext().getSource().getEntity() instanceof ServerPlayer player)) {
			return;
		}
		if (OpenDonutMod.current() != null && OpenDonutMod.current().onPlayerCommand(player, command)) {
			ci.cancel();
		}
	}
}
