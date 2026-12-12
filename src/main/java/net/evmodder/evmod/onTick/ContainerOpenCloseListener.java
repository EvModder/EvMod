package net.evmodder.evmod.onTick;

import static net.evmodder.evmod.compat.MinecraftCompat.screen;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.apis.MapStateCacher;
import net.evmodder.evmod.apis.TickListener;
import net.evmodder.evmod.config.OptionMapStateCache;
import net.evmodder.evmod.keybinds.KeybindInventoryRestock;
import net.evmodder.evmod.listeners.BlockClickListener;
import net.evmodder.evmod.apis.PlayerUnload;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

public final class ContainerOpenCloseListener implements TickListener{
	private final KeybindInventoryRestock kbInvRestock;
	public ContainerOpenCloseListener(final KeybindInventoryRestock kbInvRestock){
		this.kbInvRestock = kbInvRestock;
		PlayerUnload.register(_ -> {
			syncId = 0;
			waitingForContents = currentlyViewingEchest = currentlyViewingContainer = false;
			slots = null;
		});
	}

	private int syncId;
	private boolean waitingForContents, currentlyViewingEchest, currentlyViewingContainer;
	private List<Slot> slots;

	public static boolean echestCacheLoaded;  // TODO: remove horrible public static vars
	public static HashSet<UUID> containerCachesLoaded = new HashSet<>();

	// Until the server's first contents packet arrives (it has a state ID of at least 1), a container's slots are empty
	// because nothing was sent yet, not because it holds nothing. Servers too old for state IDs: any item shows it arrived.
	private static boolean contentsArrived(final AbstractContainerMenu menu, final Inventory inventory){
		return menu.getStateId() != 0 || menu.slots.stream().anyMatch(slot -> slot.container != inventory && slot.hasItem());
	}
	private void restoreWhenContentsArrive(final Minecraft client, final AbstractContainerMenu sh){
		if(!waitingForContents || !contentsArrived(sh, client.player.getInventory())) return;
		waitingForContents = false;
		if(currentlyViewingEchest){
			// Don't reload from echest-cache unless player leaves and rejoins server
			if(!echestCacheLoaded) MapStateCacher.loadMapStatesByPos(sh.getItems(), MapStateCacher.BY_PLAYER_EC);
			echestCacheLoaded = true;
			return;
		}
		if(Configs.Database.MAP_CACHE_BY_CONTAINER_POS.getBooleanValue() && containerCachesLoaded.add(BlockClickListener.lastClickedBlockHash)){
			MapStateCacher.loadMapStatesByPos(sh.getItems(), MapStateCacher.BY_CONTAINER);
		}
		if(Configs.Database.MAP_CACHE_BY_NAME.getBooleanValue()) sh.getItems().stream()
			.filter(s -> s.getItem() == Items.FILLED_MAP && s.getCustomName() != null)
			.forEach(s -> {
				MapItemSavedData state = MapItem.getSavedData(s, client.level);
				if(state == null) MapStateCacher.loadMapStateByName(s, client.level);
//				else MapStateCacher.addMapStateByName(s, state);
			});
	}

	@Override public void onTickEnd(final Minecraft client){
		if(client.player == null) return;
		final AbstractContainerMenu sh = client.player.containerMenu;
		final int newSyncId = sh == null ? 0 : sh.containerId;
		if(newSyncId == syncId){
			if(Configs.Database.MAP_CACHE.getOptionListValue() != OptionMapStateCache.OFF){
				if(currentlyViewingContainer){
					slots = sh.slots;
					restoreWhenContentsArrive(client, sh);
				}
			}
			return;
		}
		syncId = newSyncId;
		if(newSyncId != 0){
//			Main.LOGGER.info("ContainerOpenCloseListener: container opened, syncId="+newSyncId+", name="+client.currentScreen.getTitle().toString());
			if(kbInvRestock != null && Configs.Generic.INV_RESTOCK_AUTO.getBooleanValue()) kbInvRestock.organizeThenRestock();

			if(Configs.Database.MAP_CACHE.getOptionListValue() != OptionMapStateCache.OFF){
				waitingForContents = currentlyViewingContainer = true;
				slots = sh.slots;
				currentlyViewingEchest = Configs.Database.MAP_CACHE_BY_EC_POS.getBooleanValue()
						&& screen(client).getTitle().getContents() instanceof TranslatableContents title && title.getKey().equals("container.enderchest");
				restoreWhenContentsArrive(client, sh);
			}
		}
		else{
//			Main.LOGGER.info("ContainerOpenCloseListener: container closed, wasViewingEchest="+currentlyViewingEchest);
			if(Configs.Database.MAP_CACHE.getOptionListValue() != OptionMapStateCache.OFF){
				if(currentlyViewingContainer){
					currentlyViewingContainer = false;
					if(currentlyViewingEchest){
						currentlyViewingEchest = false;
						if(!waitingForContents) MapStateCacher.saveMapStatesByPos(slots.stream().map(Slot::getItem), MapStateCacher.BY_PLAYER_EC);
					}
					else{
						if(Configs.Database.MAP_CACHE_BY_CONTAINER_POS.getBooleanValue() && !waitingForContents){
							MapStateCacher.saveMapStatesByPos(slots.stream().map(Slot::getItem), MapStateCacher.BY_CONTAINER);
						}
						if(Configs.Database.MAP_CACHE_BY_NAME.getBooleanValue()) slots.stream().map(Slot::getItem)
							.filter(s -> s.getItem() == Items.FILLED_MAP && s.getCustomName() != null)
							.forEach(s -> {
								MapItemSavedData state = MapItem.getSavedData(s, client.level);
								if(state != null) MapStateCacher.addMapStateByName(s, state);
//								else MapStateCacher.loadMapStateByName(s, client.world);
							});
					}
				}
			}
		}
	}
}