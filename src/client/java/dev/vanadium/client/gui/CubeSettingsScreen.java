package dev.vanadium.client.gui;

import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.worldgen.CubePregen;
import dev.vanadium.worldgen.CubeSettings;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Pre-generation, extra item sources and edge rounding of the cube. The size is set on the Customize screen. Done gives the new settings to the Customize screen. */
final class CubeSettingsScreen extends Screen {
	private static final int WIDTH = 310;

	private final Screen parent;
	private final Consumer<CubeSettings> onDone;
	private final HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
	private CubeSettings settings;
	private StringWidget pregenLabel;
	private CycleButton<CubeSettings.Pregen> pregenButton;

	CubeSettingsScreen(Screen parent, CubeSettings settings, Consumer<CubeSettings> onDone) {
		super(Component.translatable("vanadium_worlds.customize.settings.title"));
		this.parent = parent;
		this.settings = settings;
		this.onDone = onDone;
	}

	@Override
	protected void init() {
		this.layout.addTitleHeader(this.title, this.font);
		LinearLayout content = this.layout.addToContents(LinearLayout.vertical().spacing(8));
		content.defaultCellSetting().alignHorizontallyCenter();

		this.pregenButton = content.addChild(CycleButton.builder(
				(CubeSettings.Pregen pregen) -> Component.translatable("vanadium_worlds.customize.pregen." + pregen.getSerializedName()), this.settings.pregen()
			)
			.withValues(CubeSettings.Pregen.values())
			.create(0, 0, WIDTH, 20, Component.translatable("vanadium_worlds.customize.pregen"), (button, pregen) -> this.update(this.settings.withPregen(pregen))));
		this.pregenLabel = content.addChild(new StringWidget(WIDTH, 12, Component.empty(), this.font));
		content.addChild(CycleButton.onOffBuilder(this.settings.extraItemSources())
			.withTooltip(value -> Tooltip.create(Component.translatable("vanadium_worlds.customize.extra_item_sources.tooltip")))
			.create(0, 0, WIDTH, 20, Component.translatable("vanadium_worlds.customize.extra_item_sources"), (button, value) -> this.update(this.settings.withExtraItemSources(value))));
		AbstractSliderButton rounding = content.addChild(slider(
			CubePlanetMath.MIN_EDGE_ROUNDING, CubePlanetMath.MAX_EDGE_ROUNDING, this.settings.edgeRounding(),
			blocks -> Component.translatable("vanadium_worlds.customize.edge_rounding", blocks),
			blocks -> this.update(this.settings.withEdgeRounding(blocks))
		));
		rounding.setTooltip(Tooltip.create(Component.translatable("vanadium_worlds.customize.edge_rounding.tooltip")));
		this.update(this.settings);

		LinearLayout footer = this.layout.addToFooter(LinearLayout.horizontal().spacing(8));
		footer.addChild(Button.builder(CommonComponents.GUI_DONE, button -> {
			this.onDone.accept(this.settings);
			this.onClose();
		}).build());
		footer.addChild(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose()).build());

		this.layout.visitWidgets(this::addRenderableWidget);
		this.repositionElements();
	}

	private static AbstractSliderButton slider(int min, int max, int initial, IntFunction<Component> text, IntConsumer onChange) {
		return new AbstractSliderButton(0, 0, WIDTH, 20, text.apply(initial), (double) (initial - min) / (max - min)) {
			private int current = initial;

			@Override
			protected void updateMessage() {
				this.setMessage(text.apply(this.current));
			}

			@Override
			protected void applyValue() {
				this.current = Mth.clamp(min + (int) Math.round(this.value * (max - min)), min, max);
				onChange.accept(this.current);
			}
		};
	}

	private void update(CubeSettings settings) {
		this.settings = settings;
		this.pregenButton.active = CubePregen.supports(settings);
		this.pregenLabel.setMessage(settings.pregen() == CubeSettings.Pregen.OFF
			? Component.translatable("vanadium_worlds.customize.pregen.none")
			: Component.translatable("vanadium_worlds.customize.pregen.columns", CubePregen.count(settings)));
	}

	@Override
	protected void repositionElements() {
		this.layout.arrangeElements();
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}
}
