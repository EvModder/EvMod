package net.evmodder.evmod;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
//? if >=26.4 {
import fi.dy.masa.malilib.gui.button.IButtonActionHandler;
//?} else {
/*import fi.dy.masa.malilib.gui.button.IButtonActionListener;*/
//?}
import fi.dy.masa.malilib.util.StringUtils;

public class ConfigGui extends GuiConfigsBase{
	enum ConfigGuiTab{
		ALL(Main.MOD_ID+".gui.button.all"),
		GENERIC(Main.MOD_ID+".gui.button.generic"),
		VISUALS(Main.MOD_ID+".gui.button.visuals"),
		HOTKEYS(Main.MOD_ID+".gui.button.hotkeys"),
		DATABASE(Main.MOD_ID+".gui.button.database");

		private final String translationKey;
		private ConfigGuiTab(String translationKey){this.translationKey = translationKey;}
		public String getDisplayName(){return StringUtils.translate(translationKey);}
		public String getDescription(){return StringUtils.translate(translationKey+".hover");}
	}

	private final Configs configs;
	ConfigGui(Configs configs){
		super(10, 50, Main.MOD_ID, /*parent=*/null, Main.MOD_ID+".gui.title", Main.MOD_VERSION);
		this.configs = configs;
		setConfigWidth(224);
	}

	//? if >=26.4 {
	public static IButtonActionHandler onPress(BiConsumer<ButtonBase, Integer> action){
		return (button, mouseButton) -> {action.accept(button, mouseButton); return true;};
	}
	//?} else {
	/*public static IButtonActionListener onPress(BiConsumer<ButtonBase, Integer> action){return action::accept;}*/
	//?}

	private int createButton(int x, int y, ConfigGuiTab tab){
		ButtonGeneric button = new ButtonGeneric(x, y, -1, 20,
				tab == ConfigGuiTab.DATABASE ? StringUtils.translate(configs.dataTabTranslationKey) : tab.getDisplayName(), tab.getDescription());
		button.setEnabled(tab.ordinal() != configs.guiTab);
		addButton(button, onPress((_, _) -> {
			if(configs.guiTab == tab.ordinal()) return;
			configs.guiTab = tab.ordinal();
			reCreateListWidget();
			getListWidget().resetScrollbarPosition();
			initGui();
		}));
		return button.getWidth() + 2;
	}

	@Override public void initGui(){
		super.initGui();
		clearOptions();

		int x = 10;
		int y = 26;

		for(ConfigGuiTab tab : configs.guiTabs) x += createButton(x, y, tab);
	}

	@Override protected boolean useKeybindSearch(){return configs.guiTab == ConfigGuiTab.HOTKEYS.ordinal();}

	private String sectionSeparator(String name){
		final String label = StringUtils.translate(Main.MOD_ID+".gui.label."+name);
		final int length = Math.max(0, (getBrowserWidth()-14-getStringWidth(" "+label+" ")) / (2*getStringWidth(" ")));
		final String rule = "\u00a78\u00a7m"+" ".repeat(length)+"\u00a7r";
		return rule+" \u00a77"+label+" "+rule;
	}

	@Override public List<ConfigOptionWrapper> getConfigs(){
		final List<IConfigBase> options = switch(ConfigGuiTab.values()[configs.guiTab]){
			case ALL -> configs.getAllConfigs();
			case GENERIC -> configs.getGenericConfigs();
			case VISUALS -> configs.getVisualsConfigs();
			case HOTKEYS -> configs.getHotkeysConfigs();
			case DATABASE -> configs.getDatabaseConfigs();
//			case RENDER_LAYERS -> Collections.emptyList();
		};
		final List<ConfigOptionWrapper> wrappers = new ArrayList<>();
		for(IConfigBase option : options){
			if(option == Configs.Hotkeys.EBOUNCE_EMPTY_SLOTS) continue;  // Shown beside EBOUNCE_EJECT_JUNK.
			if(option == Configs.Database.CLIENT_ID && !wrappers.isEmpty()){
				wrappers.add(new ConfigOptionWrapper(sectionSeparator("remoteDatabase")));
			}
			if(option == Configs.Visuals.EXPORT_MAP_IMG_UPSCALE){
				wrappers.add(new ConfigOptionWrapper(sectionSeparator("exportImage")));
			}
			wrappers.add(new ConfigOptionWrapper(option));
		}
		return wrappers;
	}
}