/*
 * This file is adaped from the TweakerMore project, licensed under the
 * GNU Lesser General Public License v3.0
 *
 * Copyright (C) 2023  Fallen_Breath and contributors
 *
 * TweakerMore is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * TweakerMore is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with TweakerMore.  If not, see <https://www.gnu.org/licenses/>.
 */
package net.evmodder.evmod.mixin;

import fi.dy.masa.malilib.config.*;
import fi.dy.masa.malilib.config.gui.ConfigOptionChangeListenerTextField;
import fi.dy.masa.malilib.config.gui.ConfigOptionListenerResetConfig;
import fi.dy.masa.malilib.config.gui.ConfigOptionListenerResetConfig.ConfigResetterBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase.ConfigOptionWrapper;
import fi.dy.masa.malilib.gui.GuiTextFieldGeneric;
import fi.dy.masa.malilib.gui.MaLiLibIcons;
import fi.dy.masa.malilib.gui.button.*;
import fi.dy.masa.malilib.gui.interfaces.IGuiIcon;
import fi.dy.masa.malilib.gui.interfaces.IKeybindConfigGui;
import fi.dy.masa.malilib.gui.widgets.*;
import fi.dy.masa.malilib.gui.widgets.WidgetConfigOption.ListenerSliderToggle;
//? if >=1.21.11 {
import fi.dy.masa.malilib.gui.wrappers.TextFieldType;
//?}
import fi.dy.masa.malilib.hotkeys.*;
import fi.dy.masa.malilib.util.StringUtils;
//? if >=1.21.11 {
import fi.dy.masa.malilib.render.GuiContext;
//?}
//? if 1.21.4 {
/*import net.minecraft.client.gui.GuiGraphics;*/
//?}
import net.evmodder.evmod.ConfigGui;
import net.evmodder.evmod.Configs.Hotkeys;
import net.evmodder.evmod.Main;
import net.evmodder.evmod.config.ConfigStringHotkeyed;
import net.evmodder.evmod.config.ConfigYawPitchHotkeyed;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Objects;

@Mixin(value=WidgetConfigOption.class, remap=false)
abstract class MixinWidgetConfigOption extends WidgetConfigOptionBase<GuiConfigsBase.ConfigOptionWrapper>{
	@Shadow @Final private final IKeybindConfigGui host;
	@Shadow @Final private final GuiConfigsBase.ConfigOptionWrapper wrapper;
	@Shadow @Final @Mutable private KeybindSettings initialKeybindSettings;

	@Shadow protected abstract void addKeybindResetButton(int x, int y, IKeybind keybind, ConfigButtonKeybind buttonHotkey);

	@Unique private String initialString$OURS;
	@Unique private float initialYaw$OURS, initialPitch$OURS;
	@Unique private GuiTextFieldGeneric junkSlots$OURS;
	@Unique private int initialJunkSlots$OURS;
	@Unique private boolean initialEjectJunk$OURS;
//	@Unique private IConfigOptionListEntry initialOptionListEntry$OURS;

	// Java requires we provide a constructor because of the <T>, but it'll never be called
	private MixinWidgetConfigOption(int x, int y, int width, int height, WidgetListConfigOptionsBase<?, ?> parent, GuiConfigsBase.ConfigOptionWrapper entry, int listIndex){
		super(x, y, width, height, parent, entry, listIndex);
		throw new RuntimeException("EvMod: unreachable (cnstr of MixinWidgetConfigOption)");
	}

	@Unique private final void addStringWithHotkey(int x, int y, int configWidth, ConfigStringHotkeyed config){
		int textFieldWidth = (configWidth - 24) * 3 / 5;
		int configHeight = 20;
		GuiTextFieldGeneric textField = createTextField(x, y + 1, textFieldWidth, configHeight - 3);
		textField.setMaxLength(maxTextfieldTextLength);

		x += textFieldWidth + 3;
		configWidth -= textFieldWidth + 23;
		IKeybind keybind = config.getKeybind();
		ConfigButtonKeybind keybindButton = new ConfigButtonKeybind(x, y, configWidth - 2, 20, keybind, host);
		x += configWidth;
		addWidget(new WidgetKeybindSettings(x, y, 20, 20, keybind, config.getName(), parent, host.getDialogHandler()));

		x += 22;
		ButtonGeneric resetButton = createResetButton(x, y, config);
		ConfigOptionChangeListenerTextField listenerChange = new ConfigOptionChangeListenerTextField(config, textField, resetButton);
		ConfigOptionListenerResetConfig resetListener = new ConfigOptionListenerResetConfig(config, new ConfigResetterBase(){
			@Override public void resetConfigOption(){
				textField.setValue(config.getStringValue());
				keybindButton.updateDisplayString();
				resetButton.setEnabled(config.isModified());
			}
		}, resetButton, null);

		//? if >=1.21.11 {
		addTextField(textField, listenerChange, TextFieldType.STRING.setMaxLength(maxTextfieldTextLength));
		//?} else {
		/*addTextField(textField, listenerChange);*/
		//?}
		// MaLiLib may lower the limit while registering legacy text fields. Restore ours
		// before assigning the value so the cursor remains within the field's bounds.
		textField.setMaxLength(maxTextfieldTextLength);
		textField.setValue(config.getStringValue());
		addButton(keybindButton, host.getButtonPressListener());
		addButton(resetButton, resetListener);

	}

	private final void goofyAddFloatWidget(GuiTextFieldGeneric textFieldI, ButtonGeneric resetButton, ConfigYawPitchHotkeyed config, boolean yaw){
		ConfigOptionChangeListenerTextField changeListener = new ConfigOptionChangeListenerTextField(config, textFieldI, resetButton){
			@Override public boolean onTextChange(GuiTextFieldGeneric textField){
				if(textFieldI.getValue().isBlank()) resetButton.setEnabled(true);
				return super.onTextChange(textField);
			}
		};
		WidgetConfigOptionBase<ConfigOptionWrapper> fakeChildWidget = new WidgetConfigOptionBase<>(
				textFieldI.getX(), textFieldI.getY(), textFieldI.getWidth(), textFieldI.getHeight(), parent, wrapper, 1){
			{
				//? if >=1.21.11 {
				addTextField(textFieldI, changeListener, TextFieldType.FLOAT);
				//?} else {
				/*addTextField(textFieldI, changeListener);*/
				//?}
			}
			//? if >=26.4 {
			@Override public void render(GuiContext guiContext, boolean selected){
				textFieldI.extractRenderState(guiContext.getGuiGraphics());
			}
			//?}
			//? if >=26.1 <26.4 {
			/*@Override public void render(GuiContext guiContext, int mouseX, int mouseY, boolean selected){
				textFieldI.extractRenderState(guiContext.getGuiGraphics(), mouseX, mouseY, 0f);
			}
			*///?}
			//? if 1.21.11 {
			/*@Override public void render(GuiContext guiContext, int mouseX, int mouseY, boolean selected){
				textFieldI.render(guiContext.getGuiGraphics(), mouseX, mouseY, 0f);
			}
			*///?}
			//? if 1.21.4 {
			/*@Override public void render(int mouseX, int mouseY, boolean selected, GuiGraphics drawContext){
				textFieldI.render(drawContext, mouseX, mouseY, 0f);
			}*/
			//?}

			@Override public boolean wasConfigModified(){
				return yaw ? initialYaw$OURS != config.getYaw() : initialPitch$OURS != config.getPitch();
			}

			@Override public void applyNewValueToConfig(){
				try{
					if(yaw) config.setYaw(Float.parseFloat(textFieldI.getValue()));
					else config.setPitch(Float.parseFloat(textFieldI.getValue()));
				}
				catch(NumberFormatException e){}
			}
		};
		addWidget(fakeChildWidget);
	}
	@Unique private final void addYawPitchWithHotkey(int x, int y, int configWidth, ConfigYawPitchHotkeyed config){
//		if(config.shouldUseSlider()){
//			addConfigSliderEntry(x, y, resetX, configWidth, configHeight, (IConfigSlider) config);//WidgetConfigOption
//		}
//		else{
//			addConfigTextFieldEntry(x, y, resetX, configWidth, configHeight, (IConfigValue) config);//WidgetConfigOption
//		}

		int sliderWidth = MaLiLibIcons.BTN_SLIDER.getWidth();
		int textFieldWidth = (configWidth - sliderWidth - 40) * 3 / 10;
		int configHeight = 20;
		GuiTextFieldGeneric textField1 = createTextField(x, y + 1, textFieldWidth, configHeight - 3);
		x += textFieldWidth + 2;
		GuiTextFieldGeneric textField2 = createTextField(x, y + 1, textFieldWidth, configHeight - 3);
		textField1.setMaxLength(maxTextfieldTextLength);
		textField1.setValue(""+config.getYaw());
		textField2.setMaxLength(maxTextfieldTextLength);
		textField2.setValue(""+config.getPitch());

		x += textFieldWidth + 4;
		IGuiIcon icon = config.shouldUseSlider() ? MaLiLibIcons.BTN_TXTFIELD : MaLiLibIcons.BTN_SLIDER;
		ButtonGeneric togglesliderBtn = new ButtonGeneric(x, y + 2, icon);
		x += sliderWidth + 1;

		configWidth -= textFieldWidth*2 + sliderWidth + 27;
		IKeybind keybind = config.getKeybind();
		ConfigButtonKeybind keybindButton = new ConfigButtonKeybind(x, y, configWidth - 2, 20, keybind, host);
		x += configWidth;
		addWidget(new WidgetKeybindSettings(x, y, 20, 20, keybind, config.getName(), parent, host.getDialogHandler()));

		x += 22;
		ButtonGeneric resetButton = createResetButton(x, y, config);

		ConfigOptionListenerResetConfig resetListener = new ConfigOptionListenerResetConfig(config, new ConfigResetterBase(){
			@Override public void resetConfigOption(){
				textField1.setValue(""+config.getYaw());
				textField2.setValue(""+config.getPitch());
				keybindButton.updateDisplayString();
				resetButton.setEnabled(config.isModified());
			}
		}, resetButton, null);

		goofyAddFloatWidget(textField1, resetButton, config, /*yaw=*/true);
		goofyAddFloatWidget(textField2, resetButton, config, /*yaw=*/false);
		addButton(togglesliderBtn, new ListenerSliderToggle(config));
		addButton(keybindButton, host.getButtonPressListener());
		addButton(resetButton, resetListener);

	}

	@Unique private void addJunkEjectControls(int x, int y, int configWidth){
		final ConfigButtonBoolean toggle = new ConfigButtonBoolean(x, y, 60, 20, Hotkeys.EBOUNCE_EJECT_JUNK);
		final int numberX = x + configWidth - 40;
		String label = StringUtils.translate(Main.MOD_ID+".gui.label.junkFreeSlots");
		if(getStringWidth(label) > numberX-x-70) label = StringUtils.translate(Main.MOD_ID+".gui.label.junkSlots");
		addLabel(x + 66, y + 7, numberX-x-70, 8, 0xFFFFFFFF, label);
		addWidget(new WidgetHoverInfo(x + 66, y, configWidth-66, 20, Hotkeys.EBOUNCE_EMPTY_SLOTS.getComment()));
		junkSlots$OURS = createTextField(numberX, y + 1, 36, 17);
		final ButtonGeneric reset = createResetButton(x + configWidth + 2, y, Hotkeys.EBOUNCE_EJECT_JUNK);
		final ConfigOptionChangeListenerTextField listener = new ConfigOptionChangeListenerTextField(Hotkeys.EBOUNCE_EMPTY_SLOTS, junkSlots$OURS, reset){
			@Override public boolean onTextChange(GuiTextFieldGeneric field){
				super.onTextChange(field);
				if(Hotkeys.EBOUNCE_EJECT_JUNK.isModified()) reset.setEnabled(true);
				return false;
			}
		};
		//? if >=1.21.11 {
		addTextField(junkSlots$OURS, listener, TextFieldType.INTEGER);
		//?} else {
		/*addTextField(junkSlots$OURS, listener);*/
		//?}
		junkSlots$OURS.setValue(Hotkeys.EBOUNCE_EMPTY_SLOTS.getStringValue());
		reset.setEnabled(Hotkeys.EBOUNCE_EJECT_JUNK.isModified() || Hotkeys.EBOUNCE_EMPTY_SLOTS.isModified());
		addButton(toggle, ConfigGui.onPress((button, mouseButton) -> {
			reset.setEnabled(Hotkeys.EBOUNCE_EJECT_JUNK.isModified() || Hotkeys.EBOUNCE_EMPTY_SLOTS.isModified(junkSlots$OURS.getValue()));
			host.getButtonPressListener().handleAction(button, mouseButton);
		}));
		addButton(reset, ConfigGui.onPress((button, mouseButton) -> {
			Hotkeys.EBOUNCE_EJECT_JUNK.resetToDefault();
			Hotkeys.EBOUNCE_EMPTY_SLOTS.resetToDefault();
			junkSlots$OURS.setValue(Hotkeys.EBOUNCE_EMPTY_SLOTS.getStringValue());
			toggle.updateDisplayString();
			reset.setEnabled(false);
			host.getButtonPressListener().handleAction(button, mouseButton);
		}));
	}

	@Unique private final boolean isOurConfigGui(){
//		return parent instanceof WidgetListConfigOptions wlco && wlco.getParent() instanceof ConfigGui;
		// Goofy but necessary: Using the above alternative breaks the custom config widgets
		return parent instanceof WidgetListConfigOptions && ((AccessorWidgetListConfigOptions)parent).getParent() instanceof ConfigGui;
	}

	@Inject(method="addConfigOption", at=@At(value="FIELD",
			target="Lfi/dy/masa/malilib/config/ConfigType;BOOLEAN:Lfi/dy/masa/malilib/config/ConfigType;"), cancellable=true)
	//? if >=1.21.11 {
	private final void customConfigGui(int x, int y, int labelWidth, int configWidth, IConfigBase config, CallbackInfo ci){
	//?} else {
	/*private final void customConfigGui(int x, int y, float zLevel, int labelWidth, int configWidth, IConfigBase config, CallbackInfo ci){*/
	//?}
		if(!isOurConfigGui()) return;
		if(config == Hotkeys.EBOUNCE_EJECT_JUNK){
			addJunkEjectControls(x, y, configWidth);
			ci.cancel();
			return;
		}
		if(!(config instanceof IHotkey)) return;

		boolean modified = true;
//		if(config instanceof IHotkeyTogglable iht){
//			addHotkeyTogglableButtons(x, y, configWidth, iht);
//		}
		/*else */if(config instanceof ConfigStringHotkeyed csh){
			addStringWithHotkey(x, y, configWidth, csh);
		}
		else if(config instanceof ConfigYawPitchHotkeyed cyph){
			addYawPitchWithHotkey(x, y, configWidth, cyph);
		}
//		else if(config instanceof IOptionListHotkeyed iolh){
//			addOptionListWithHotkey(x, y, configWidth, iolh);
//		}
//		else if(ih.getKeybind() instanceof KeybindMulti){
//			addButtonAndHotkeyWidgets(x, y, configWidth, (IHotkey)config);
//		}
		else{
			modified = false;
		}
		if(modified) ci.cancel();
	}


//	@Unique private void addOptionListWithHotkey(int x, int y, int configWidth, IOptionListHotkeyed config){
//		int optionBtnWidth = (configWidth - 24) / 2;
//		ConfigButtonOptionList optionButton = new ConfigButtonOptionList(x, y, optionBtnWidth, 20, config);
//		((ConfigButtonOptionListHovering)optionButton).setEnableValueHovering$OURS();
//		addValueWithKeybindWidgets(x, y, configWidth, config, optionButton);
//	}

	@Inject(method="<init>", at=@At("TAIL"))
	private final void initInitialState(final CallbackInfo ci){
		if(!isOurConfigGui() || wrapper.getType() != GuiConfigsBase.ConfigOptionWrapper.Type.CONFIG) return;

		IConfigBase config = wrapper.getConfig();
		if(config == Hotkeys.EBOUNCE_EJECT_JUNK){
			initialEjectJunk$OURS = Hotkeys.EBOUNCE_EJECT_JUNK.getBooleanValue();
			initialJunkSlots$OURS = Hotkeys.EBOUNCE_EMPTY_SLOTS.getIntegerValue();
			lastAppliedValue = Hotkeys.EBOUNCE_EMPTY_SLOTS.getStringValue();
		}
		if(config instanceof ConfigStringHotkeyed csh){
			initialString$OURS = csh.getStringValue();
			initialStringValue = csh.getKeybind().getStringValue();
			initialKeybindSettings = csh.getKeybind().getSettings();
		}
		if(config instanceof ConfigYawPitchHotkeyed cyph){
			initialYaw$OURS = cyph.getYaw();
			initialPitch$OURS = cyph.getPitch();
			initialStringValue = cyph.getKeybind().getStringValue();
			initialKeybindSettings = cyph.getKeybind().getSettings();
		}
//		else if(config instanceof IOptionListHotkeyed iolh){
//			initialOptionListEntry$OURS = iolh.getOptionListValue();
//			initialStringValue = iolh.getKeybind().getStringValue();
//			initialKeybindSettings = iolh.getKeybind().getSettings();
//		}
	}

	@Inject(method="applyNewValueToConfig", at=@At("HEAD"), cancellable=true)
	private void applyJunkSlots(CallbackInfo ci){
		if(junkSlots$OURS == null) return;
		if(hasPendingModifications()) Hotkeys.EBOUNCE_EMPTY_SLOTS.setValueFromString(junkSlots$OURS.getValue());
		lastAppliedValue = Hotkeys.EBOUNCE_EMPTY_SLOTS.getStringValue();
		ci.cancel();
	}

	@Inject(method="wasConfigModified", at=@At(value="INVOKE",
			target="Lfi/dy/masa/malilib/gui/GuiConfigsBase$ConfigOptionWrapper;getConfig()Lfi/dy/masa/malilib/config/IConfigBase;",
			ordinal=0), cancellable=true)
	private final void specialJudgeCustomConfigValueHotkeyed(final CallbackInfoReturnable<Boolean> cir){
		final IConfigBase config = wrapper.getConfig();
		if(junkSlots$OURS != null){
			cir.setReturnValue(initialEjectJunk$OURS != Hotkeys.EBOUNCE_EJECT_JUNK.getBooleanValue()
					|| initialJunkSlots$OURS != Hotkeys.EBOUNCE_EMPTY_SLOTS.getIntegerValue());
			return;
		}
//		if(!OurConfigs.hasConfig(config)) return;

		if(config instanceof ConfigStringHotkeyed csh){
			final IKeybind keybind = csh.getKeybind();
			cir.setReturnValue(
					!Objects.equals(initialString$OURS, csh.getStringValue())
					|| !Objects.equals(initialStringValue, keybind.getStringValue())
					|| !Objects.equals(initialKeybindSettings, keybind.getSettings()));
		}
		if(config instanceof ConfigYawPitchHotkeyed cyph){
			final IKeybind keybind = cyph.getKeybind();
			cir.setReturnValue(
					initialYaw$OURS != cyph.getYaw() || initialPitch$OURS != cyph.getPitch()
					|| !Objects.equals(initialStringValue, keybind.getStringValue())
					|| !Objects.equals(initialKeybindSettings, keybind.getSettings()));
		}
//		if(config instanceof IOptionListHotkeyed iolh){
//			final IKeybind keybind = iolh.getKeybind();
//			cir.setReturnValue(
//					!Objects.equals(initialOptionListEntry$OURS, iolh.getOptionListValue())
//					|| !Objects.equals(initialStringValue, keybind.getStringValue())
//					|| !Objects.equals(initialKeybindSettings, keybind.getSettings()));
//		}
	}
}