package io.github.dean.gifscreenshots;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

public class ConfigScreen extends Screen {
	private final Screen parent;
	private final java.util.List<Checkbox> dropdownChecks = new java.util.ArrayList<>();
	private Button formatButton;
	private Button deviceButton, popupOwner;
	private java.util.List<String> gpuNames = java.util.List.of();
	private java.util.concurrent.CompletableFuture<java.util.List<String>> gpuDiscovery;
	private boolean dropdownOpen;
	private int popupX, popupY, popupWidth = 200;

	public ConfigScreen(Screen parent) {
		super(Component.translatable("gif-screenshots.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		Config c = Config.INSTANCE;
		c.clamp();
		dropdownChecks.clear();
		dropdownOpen = false;
		popupOwner = null;
		int step = height < 262 ? 20 : 22;
		int x = width / 2 - 100, y = Math.max(2, (height - (11 * step + 26)) / 2);
		addRenderableWidget(new IntSlider(x, y, "gif-screenshots.seconds", 1, Config.MAX_SECONDS, c.seconds, v -> c.seconds = v));
		addRenderableWidget(new IntSlider(x, y + step, "gif-screenshots.fps", 1, Config.MAX_FPS, c.fps, v -> c.fps = v));
		addRenderableWidget(new IntSlider(x, y + 2 * step, "gif-screenshots.width", Config.MIN_WIDTH, Config.MAX_WIDTH, c.width, v -> c.width = v));
		addRenderableWidget(CycleButton.onOffBuilder(c.indicator).create(x, y + 3 * step, 200, 20,
			Component.translatable("gif-screenshots.indicator"), (b, v) -> c.indicator = v));
		addRenderableWidget(CycleButton.builder((Integer v) -> Component.translatable("gif-screenshots.corner." + v), c.corner)
			.withValues(0, 1, 2, 3).create(x, y + 4 * step, 200, 20,
				Component.translatable("gif-screenshots.corner"), (b, v) -> c.corner = v));
		var gpus = gpuDiscovery == null ? null : gpuDiscovery.getNow(null);
		deviceButton = addRenderableWidget(Button.builder(Component.translatable("gif-screenshots.device.loading"), b -> openDevices())
			.bounds(x, y + 5 * step, 200, 20).build());
		deviceButton.active = false;
		if (gpus != null) updateDevices(gpus);
		formatButton = addRenderableWidget(Button.builder(formatLabel(), b -> openFormats())
			.bounds(x, y + 6 * step, 200, 20).build());
		addRenderableWidget(CycleButton.builder((EncodingMode mode) -> Component.translatable(
				"gif-screenshots.mode." + mode.name().toLowerCase(java.util.Locale.ROOT)), c.encodingMode)
			.withValues(EncodingMode.values()).create(x, y + 7 * step, 200, 20,
				Component.translatable("gif-screenshots.mode"), (b, v) -> c.encodingMode = v))
			.setTooltip(Tooltip.create(Component.translatable("gif-screenshots.mode.disclaimer")));
		var disclaimer = Tooltip.create(Component.translatable("gif-screenshots.smartTarget.disclaimer"));
		var target = new IntSlider(x, y + 9 * step, "gif-screenshots.targetMb", 1, 100, c.targetMb, v -> c.targetMb = v);
		target.active = c.smartTarget;
		target.setTooltip(disclaimer);
		addRenderableWidget(CycleButton.onOffBuilder(c.smartTarget).create(x, y + 8 * step, 200, 20,
			Component.translatable("gif-screenshots.smartTarget"), (b, v) -> {
				c.smartTarget = v;
				target.active = v;
			})).setTooltip(disclaimer);
		addRenderableWidget(target);
		addRenderableWidget(CycleButton.builder((Boolean v) -> Component.translatable(v ? "gif-screenshots.exportMode.sequential" : "gif-screenshots.exportMode.parallel"), c.sequentialExports)
			.withValues(true, false).create(x, y + 10 * step, 200, 20,
			Component.translatable("gif-screenshots.exportMode"), (b, v) -> c.sequentialExports = v))
			.setTooltip(Tooltip.create(Component.translatable("gif-screenshots.exportMode.tooltip")));
		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(x, y + 11 * step + 6, 200, 20).build());
	}

	@Override
	public void tick() {
		super.tick();
		if (gpuDiscovery == null && !GifRecorder.isRecording()) {
			gpuDiscovery = java.util.concurrent.CompletableFuture.supplyAsync(Config::gpus).exceptionally(error -> {
				GifScreenshotsClient.LOGGER.warn("GPU discovery failed", error);
				return java.util.List.of();
			});
		}
		if (gpuDiscovery != null && gpuDiscovery.isDone() && !deviceButton.active) {
			updateDevices(gpuDiscovery.join()); // already complete: never wait on discovery from the client thread
		}
	}

	private void updateDevices(java.util.List<String> gpus) {
		gpuNames = gpus;
		deviceButton.setMessage(Component.translatable("gif-screenshots.device.selected", deviceName(Config.INSTANCE.device)));
		deviceButton.active = true;
	}

	private Component deviceName(int device) {
		return device < 0 || device >= gpuNames.size() ? Component.translatable("gif-screenshots.device.cpu")
			: Component.literal(device + ": " + gpuNames.get(device).replaceFirst("^NVIDIA ", "").replaceFirst("^GeForce ", ""));
	}

	private void openDevices() {
		int popupWidth = 200;
		for (int i = 0; i < gpuNames.size(); i++) popupWidth = Math.max(popupWidth, font.width(deviceName(i)) + 36);
		openDropdown(deviceButton, gpuNames.size() + 1, popupWidth);
		for (int row = 0; row <= gpuNames.size(); row++) {
			int device = row < gpuNames.size() ? row : -1;
			// An unavailable saved GPU is displayed as CPU, but only an explicit selection changes it.
			int selected = Config.INSTANCE.device < gpuNames.size() ? Config.INSTANCE.device : -1;
			Checkbox checkbox = Checkbox.builder(deviceName(device), font)
				.pos(popupX + 6, popupY + 4 + row * 20).selected(selected == device)
				.onValueChange((box, value) -> {
					Config.INSTANCE.device = device;
					updateDevices(gpuNames);
					closeDropdown();
				}).build();
			dropdownChecks.add(addWidget(checkbox));
		}
		focusNextChoice(1);
	}

	private void openDropdown(Button owner, int rows, int requestedWidth) {
		if (dropdownOpen) closeDropdown();
		popupOwner = owner;
		dropdownOpen = true;
		popupWidth = Math.min(requestedWidth, width - 4);
		popupX = Math.clamp(owner.getX(), 2, Math.max(2, width - popupWidth - 2));
		popupY = Math.clamp(owner.getY() + 18, 2, Math.max(2, height - 8 - rows * 20 - 2));
	}

	private Component formatLabel() {
		String names = Config.INSTANCE.selectedFormats().stream()
			.map(f -> Component.translatable("gif-screenshots.format." + f.extension()).getString())
			.collect(java.util.stream.Collectors.joining(" + "));
		return Component.translatable("gif-screenshots.formats", names);
	}

	private void openFormats() {
		openDropdown(formatButton, 3, 200);
		int row = 0;
		for (OutputFormat format : OutputFormat.values()) {
			if (format == OutputFormat.BOTH) continue;
			Checkbox checkbox = Checkbox.builder(Component.translatable("gif-screenshots.format." + format.extension()), font)
				.pos(popupX + 6, popupY + 4 + row++ * 20)
				.selected(Config.INSTANCE.formats.contains(format))
				.onValueChange((box, selected) -> {
					if (selected) Config.INSTANCE.formats.add(format);
					else Config.INSTANCE.formats.remove(format);
					formatButton.setMessage(formatLabel());
					updateFormatChecks();
				}).build();
			dropdownChecks.add(addWidget(checkbox));
		}
		updateFormatChecks();
		focusNextChoice(1);
	}

	private void updateFormatChecks() {
		for (Checkbox checkbox : dropdownChecks)
			checkbox.active = !checkbox.selected() || Config.INSTANCE.formats.size() > 1;
		if (getFocused() instanceof Checkbox checkbox && !checkbox.active) focusNextChoice(1);
	}

	private void focusNextChoice(int direction) {
		int current = dropdownChecks.indexOf(getFocused());
		for (int i = 1; i <= dropdownChecks.size(); i++) {
			int index = Math.floorMod(current + direction * i, dropdownChecks.size());
			Checkbox checkbox = dropdownChecks.get(index);
			if (checkbox.active) {
				if (getFocused() != null) getFocused().setFocused(false);
				setFocused(checkbox);
				checkbox.setFocused(true);
				return;
			}
		}
	}

	private void closeDropdown() {
		dropdownOpen = false;
		for (Checkbox checkbox : dropdownChecks) removeWidget(checkbox);
		dropdownChecks.clear();
		setFocused(popupOwner);
		popupOwner.setFocused(true);
		popupOwner = null;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		if (dropdownOpen) {
			graphics.fill(popupX, popupY, popupX + popupWidth, popupY + 8 + dropdownChecks.size() * 20, 0xff111111);
			for (Checkbox checkbox : dropdownChecks) checkbox.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (!dropdownOpen) return super.mouseClicked(event, doubleClick);
		for (Checkbox checkbox : dropdownChecks) {
			if (checkbox.mouseClicked(event, doubleClick)) {
				if (!dropdownOpen) return true;
				if (getFocused() != null) getFocused().setFocused(false);
				if (checkbox.active) { setFocused(checkbox); checkbox.setFocused(true); }
				else focusNextChoice(1);
				return true;
			}
		}
		if (event.x() < popupX || event.x() >= popupX + popupWidth || event.y() < popupY
				|| event.y() >= popupY + 8 + dropdownChecks.size() * 20) closeDropdown();
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (!dropdownOpen) return super.keyPressed(event);
		if (event.isEscape()) { closeDropdown(); return true; }
		if (event.isCycleFocus() || event.isDown() || event.isUp()) {
			focusNextChoice(event.isUp() || (event.isCycleFocus() && event.hasShiftDown()) ? -1 : 1);
			return true;
		}
		if (getFocused() instanceof Checkbox checkbox) checkbox.keyPressed(event);
		return true;
	}

	@Override
	public void onClose() {
		Config.INSTANCE.save();
		minecraft.setScreenAndShow(parent);
	}

	private static class IntSlider extends AbstractSliderButton {
		private final String key;
		private final int min, max;
		private final java.util.function.IntConsumer setter;

		IntSlider(int x, int y, String key, int min, int max, int cur, java.util.function.IntConsumer setter) {
			super(x, y, 200, 20, Component.empty(), (cur - min) / (double) (max - min));
			this.key = key; this.min = min; this.max = max; this.setter = setter;
			updateMessage();
		}

		private int val() { return min + (int) Math.round(value * (max - min)); }

		@Override protected void updateMessage() { setMessage(Component.translatable(key, val())); }
		@Override protected void applyValue() { setter.accept(val()); }
	}
}
