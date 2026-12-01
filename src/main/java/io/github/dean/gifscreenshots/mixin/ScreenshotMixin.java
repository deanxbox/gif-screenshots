package io.github.dean.gifscreenshots.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.dean.gifscreenshots.CleanScreenshots;
import java.util.function.Consumer;
import net.minecraft.client.Screenshot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screenshot.class)
public class ScreenshotMixin {
	// Both vanilla grab() and the two-argument capture overload delegate here, including other mods' calls.
	@Inject(method = "takeScreenshot(Lcom/mojang/blaze3d/pipeline/RenderTarget;ILjava/util/function/Consumer;)V",
		at = @At("HEAD"), cancellable = true)
	private static void gifscreenshots$cleanCapture(RenderTarget target, int downscale, Consumer<NativeImage> callback, CallbackInfo ci) {
		if (CleanScreenshots.defer(target, downscale, callback)) ci.cancel();
	}
}
