package dev.webconsole.mixin;

import dev.webconsole.WebConsoleMod;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void webconsole$onConstructed(CallbackInfo ci) {
        WebConsoleMod.onServerConstructed((MinecraftServer) (Object) this);
    }

    @Inject(method = "runServer", at = @At("HEAD"))
    private void webconsole$onRunServer(CallbackInfo ci) {
        WebConsoleMod.onServerStarting();
    }

    @Inject(method = "shutdown", at = @At("TAIL"))
    private void webconsole$onShutdown(CallbackInfo ci) {
        WebConsoleMod.onServerStopped();
    }
}
