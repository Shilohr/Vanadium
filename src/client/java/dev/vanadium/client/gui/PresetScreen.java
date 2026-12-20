package dev.vanadium.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/** The overview, Save and Use Preset all describe the same code, including pasted presets. */
final class PresetScreen extends Screen {
	private static final Component SHARE_TEXT = Component.translatable("vanadium_worlds.customize.presets.share");
	private final Screen parent;
	private final List<CustomizeVanadiumScreen.Preset> builtIn;
	private final List<CustomizeVanadiumScreen.Preset> saved = PresetStore.load();
	private final Consumer<CustomizeVanadiumScreen.Preset> onUse;
	private String code;
	private String name = "";
	private EditBox codeBox;
	private EditBox nameBox;
	private PresetList list;
	private Button useButton;
	private Button saveButton;
	private Button deleteButton;
	private Component climate = Component.empty();
	private Component requirements = Component.empty();

	PresetScreen(Screen parent, List<CustomizeVanadiumScreen.Preset> builtIn, CustomizeVanadiumScreen.Preset current, Consumer<CustomizeVanadiumScreen.Preset> onUse) {
		super(Component.translatable("vanadium_worlds.customize.presets.title"));
		this.parent = parent;
		this.builtIn = builtIn;
		this.onUse = onUse;
		this.code = PresetStore.code(current);
	}

	@Override
	protected void init() {
		this.list = this.addRenderableWidget(new PresetList());
		int left = this.width / 2 - 155;
		this.codeBox = this.addRenderableWidget(new EditBox(this.font, left, this.height - 77, 310, 20, SHARE_TEXT));
		this.codeBox.setMaxLength(32768);
		this.codeBox.setValue(this.code);
		this.codeBox.moveCursorToStart(false);
		this.codeBox.setResponder(text -> {
			this.code = text;
			PresetList.Row selected = this.list.getSelected();
			if (selected != null && !text.equals(PresetStore.code(selected.preset))) this.list.setSelected(null);
			this.updateButtons();
		});
		this.nameBox = this.addRenderableWidget(new EditBox(this.font, left, this.height - 52, 150, 20, Component.translatable("vanadium_worlds.customize.presets.name")));
		this.nameBox.setHint(Component.translatable("vanadium_worlds.customize.presets.name"));
		this.nameBox.setValue(this.name);
		this.nameBox.setResponder(text -> {
			this.name = text;
			this.updateButtons();
		});
		this.saveButton = this.addRenderableWidget(Button.builder(Component.translatable("vanadium_worlds.customize.presets.save"), button -> this.save())
			.bounds(left + 160, this.height - 52, 70, 20).build());
		this.deleteButton = this.addRenderableWidget(Button.builder(Component.translatable("vanadium_worlds.customize.presets.delete"), button -> this.delete())
			.bounds(left + 240, this.height - 52, 70, 20).build());
		this.useButton = this.addRenderableWidget(Button.builder(Component.translatable("vanadium_worlds.customize.presets.use"), button -> this.use())
			.bounds(left, this.height - 28, 150, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
			.bounds(left + 160, this.height - 28, 150, 20).build());
		this.list.fill(null);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		graphics.fill(0, 0, width, height, 0xff101b2b);
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(font, title, width / 2, 6, 0xffe4f1fb);
		graphics.centeredText(font, climate, width / 2, 20, useButton.active ? 0xff8ddad9 : 0xffff958a);
		graphics.centeredText(font, requirements, width / 2, 32, 0xffb7cde0);
		graphics.text(font, SHARE_TEXT, codeBox.getX(), height - 89, 0xffb7cde0, false);
	}

	private void updateButtons() {
		var preset = PresetStore.parse(this.code);
		boolean valid = preset != null;
		if (preset == null) {
			climate = Component.translatable("vanadium_worlds.customize.presets.invalid");
			requirements = Component.empty();
		} else {
			climate = Component.translatable("vanadium_worlds.customize.presets.climate",
				Component.translatable("vanadium_worlds.customize.climate.mode." + preset.climate().getSerializedName()),
				preset.temperature(), preset.humidity(), preset.land());
			requirements = Component.translatable("vanadium_worlds.customize.presets.scope",
				preset.faceBiomes().size(), preset.biomes().size(), preset.structures().size());
		}
		this.useButton.active = valid;
		this.saveButton.active = valid && !this.nameBox.getValue().isBlank();
		PresetList.Row row = this.list.getSelected();
		this.deleteButton.active = row != null && row.saved;
	}

	private void use() {
		CustomizeVanadiumScreen.Preset preset = PresetStore.parse(this.code);
		if (preset != null) {
			this.onUse.accept(preset);
			this.onClose();
		}
	}

	/** Saves the code in the box under the name, in place of a saved preset with the same name. */
	private void save() {
		CustomizeVanadiumScreen.Preset preset = PresetStore.parse(this.code);
		String name = this.nameBox.getValue().strip();
		if (preset == null || name.isEmpty()) {
			return;
		}
		CustomizeVanadiumScreen.Preset named = preset.named(name);
		int index = this.indexOf(name);
		if (index >= 0) {
			this.saved.set(index, named);
		} else {
			this.saved.add(named);
		}
		PresetStore.save(this.saved);
		this.nameBox.setValue("");
		this.codeBox.setValue(PresetStore.code(named));
		this.codeBox.moveCursorToStart(false);
		this.list.fill(named);
	}

	private void delete() {
		PresetList.Row row = this.list.getSelected();
		if (row != null && row.saved) {
			this.saved.remove(row.preset);
			PresetStore.save(this.saved);
			this.list.fill(null);
		}
	}

	private int indexOf(String name) {
		for (int i = 0; i < this.saved.size(); i++) {
			if (this.saved.get(i).name().getString().equals(name)) {
				return i;
			}
		}
		return -1;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	private final class PresetList extends ObjectSelectionList<PresetList.Row> {
		PresetList() {
			super(PresetScreen.this.minecraft, PresetScreen.this.width, PresetScreen.this.height - 141, 46, 24);
		}

		/** Lists the presets again, with {@code selected} selected. */
		void fill(CustomizeVanadiumScreen.@Nullable Preset selected) {
			this.clearEntries();
			PresetScreen.this.builtIn.forEach(preset -> this.addEntry(new Row(preset, false)));
			for (CustomizeVanadiumScreen.Preset preset : PresetScreen.this.saved) {
				Row row = new Row(preset, true);
				this.addEntry(row);
				if (preset == selected) {
					super.setSelected(row);
					this.scrollToEntry(row);
				}
			}
			if (selected == null) {
				super.setSelected(null);
			}
			PresetScreen.this.updateButtons();
		}

		@Override
		public void setSelected(@Nullable Row selected) {
			super.setSelected(selected);
			if (selected != null) {
				PresetScreen.this.codeBox.setValue(PresetStore.code(selected.preset));
				PresetScreen.this.codeBox.moveCursorToStart(false);
			}
			PresetScreen.this.updateButtons();
		}

		final class Row extends ObjectSelectionList.Entry<Row> {
			private final CustomizeVanadiumScreen.Preset preset;
			private final boolean saved;

			Row(CustomizeVanadiumScreen.Preset preset, boolean saved) {
				this.preset = preset;
				this.saved = saved;
			}

			@Override
			public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float a) {
				BlockPickerScreen.drawRow(graphics, PresetScreen.this.font, this.getContentX(), this.getContentY(), new ItemStack(this.preset.icon()), this.preset.name());
			}

			@Override
			public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
				PresetList.this.setSelected(this);
				if (doubleClick) {
					PresetScreen.this.use();
				}
				return true;
			}

			@Override
			public Component getNarration() {
				return this.preset.name();
			}
		}
	}
}
