package io.github.dean.gifscreenshots;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GifScreenshotsClient implements ClientModInitializer {
	public static final String MOD_ID = "gif-screenshots";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		KeyMapping key = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.gif-screenshots.record", InputConstants.Type.KEYBOARD, InputConstants.KEY_F9, KeyMapping.Category.MISC));
		HudElementRegistry.attachElementAfter(VanillaHudElements.MISC_OVERLAYS,
			Identifier.fromNamespaceAndPath(MOD_ID, "rec"), (g, tick) -> {
				if (GifRecorder.showIndicator()) draw(g);
			});
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			GifRecorder.shutdown();
			CleanScreenshots.clearPending();
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			GifRecorder.cancelStalePreparation(client);
			while (key.consumeClick()) GifRecorder.start(client);
		});
	}

	public static void draw(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		boolean recording = GifRecorder.isRecording();
		var jobs = GifRecorder.processingJobs();
		var rows = new java.util.ArrayList<Component>();
		if (recording) rows.add(Component.literal("REC"));
		for (int i = 0; i < Math.min(4, jobs.size()); i++) {
			String format = jobs.get(i);
			rows.add(format.isEmpty() ? Component.translatable("gif-screenshots.processing.job", i + 1)
				: Component.translatable("gif-screenshots.exporting.job", format, i + 1));
		}
		if (jobs.size() > 4) rows.add(Component.translatable("gif-screenshots.exporting.more", jobs.size() - 4));
		int h = 9, m = 6, step = 16;
		int c = Config.INSTANCE.corner;
		int y = c < 2 ? m : g.guiHeight() - h - m - (rows.size() - 1) * step;
		for (int i = 0; i < rows.size(); i++, y += step) {
			Component text = rows.get(i);
			int color = recording && i == 0 ? 0xFFE02020 : 0xFFFFBF40;
			int w = 10 + mc.font.width(text);
			int x = (c & 1) == 0 ? m : g.guiWidth() - w - m;
			g.fill(x - 2, y - 2, x + w + 2, y + h + 2, 0xA0000000);
			g.fill(x, y + 1, x + 7, y + 8, color);
			g.text(mc.font, text, x + 10, y, color);
		}
	}
}
