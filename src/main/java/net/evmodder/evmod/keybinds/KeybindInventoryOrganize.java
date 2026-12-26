package net.evmodder.evmod.keybinds;

import static net.evmodder.evmod.compat.MinecraftCompat.screen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.Main;
import net.evmodder.evmod.apis.ClickUtils;
import net.evmodder.evmod.apis.ClickUtils.ActionType;
import net.evmodder.evmod.apis.ClickUtils.InvAction;
import net.evmodder.evmod.apis.InventoryTransferPlanner;
import net.evmodder.evmod.apis.InventoryTransferPlanner.WholeStackSwaps;
import net.evmodder.evmod.config.OptionInventoryRestockIf;
import net.evmodder.evmod.config.OptionInventoryRestockLeave;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

public final class KeybindInventoryOrganize{
	// TODO: move to config?
	final boolean CLEAN_UNUSED_HOTBAR_SLOTS = true, RESTOCK_ONLY_1_SLOT_PER_TYPE = true, DONT_RESTOCK_IF_ALREADY_IN_INV = true;

	record SlotAndItemName(int slot, Identifier name){
		@Override public boolean equals(Object o){
			return o != null && o instanceof SlotAndItemName s && slot == s.slot && /*id==null?s.id==null:*/name.equals(s.name);
		}
		@Override public int hashCode(){
			return name.hashCode() + slot;
		}
	}
	List<SlotAndItemName> layoutMap;

	private Identifier getName(ItemStack stack){
		return stack == null || stack.isEmpty() ? null : BuiltInRegistries.ITEM.getKey(stack.getItem());
	}
	private int findSlotWithItem(ItemStack[] slots, Identifier itemName, boolean[] skipSlots){
//		for(int slot=1; slot<=45; ++slot){
		for(int slot=slots.length-1; slot>=0; --slot){
			if(!skipSlots[slot] && itemName.equals(getName(slots[slot]))) return slot;
		}
		return -1;
	}

	private static boolean fitsSlot(ItemStack stack){return stack.getCount() <= stack.getMaxStackSize();}

	private void swapSlots(ItemStack[] slots, boolean[] emptySlots, int i, int j){
		final boolean tmpEmpty = emptySlots[i];
		emptySlots[i] = emptySlots[j];
		emptySlots[j] = tmpEmpty;
		final ItemStack tempStack = slots[i].copy();
		slots[i] = slots[j];
		slots[j] = tempStack;
	}

	// Player inventory only: crafting/armor/offhand -> inventory, or hotbar -> upper inventory.
	private int simulateShiftClick(ItemStack[] simSlots, boolean[] emptySlots, boolean includeHotbar, int i){
		final ItemStack stackToMove = simSlots[i];
		final int end = includeHotbar ? 45 : 36;
		// Vanilla merges existing stacks before considering any empty slots.
		if(stackToMove.isStackable()) for(int j=9; j<end; ++j){
			if(j == i || emptySlots[j]) continue;
			final ItemStack stackToFill = simSlots[j];
			if(stackToFill.getCount() == stackToFill.getMaxStackSize()) continue;
			if(!ItemStack.isSameItemSameComponents(stackToFill, stackToMove)) continue;
			final int amtToMove = Math.min(stackToFill.getMaxStackSize()-stackToFill.getCount(), stackToMove.getCount());
			stackToFill.setCount(stackToFill.getCount() + amtToMove);
			stackToMove.setCount(stackToMove.getCount() - amtToMove);
			if(stackToMove.getCount() == 0){
				emptySlots[i] = true;
				return 0;
			}
		}
		for(int j=9; j<end; ++j) if(j != i && emptySlots[j]){
			simSlots[j] = stackToMove.copy();
			simSlots[i] = ItemStack.EMPTY;
			emptySlots[j] = false;
			emptySlots[i] = true;
			return 0;
		}
		return stackToMove.getCount();
	}

	private final ItemStack getArmorSlot(Player player, int slot){
		return switch(slot){
			case 0 -> player.getItemBySlot(EquipmentSlot.HEAD);
			case 1 -> player.getItemBySlot(EquipmentSlot.CHEST);
			case 2 -> player.getItemBySlot(EquipmentSlot.LEGS);
			case 3 -> player.getItemBySlot(EquipmentSlot.FEET);
			default -> throw new RuntimeException("[InvOrganize]: not a valid armor slot: "+slot);
		};
	}

	// A container screen shows only these player slots; other layout slots would map onto container slots.
	private static boolean isMainOrHotbar(SlotAndItemName p){return p.slot >= 9 && p.slot <= 44;}

	public boolean[] checkDoneSlots(ItemStack[] slots, boolean[] doneSlots, boolean isInvScreen){
		//HashSet<Integer> plannedSlots = new HashSet<>();
		final boolean[] plannedSlots = Arrays.copyOf(doneSlots, doneSlots.length);
		for(SlotAndItemName p : layoutMap){
			if(!isInvScreen && !isMainOrHotbar(p)) continue;
			final int dstSlot = p.slot == -106 ? 45 : p.slot + (isInvScreen ? 0 : slots.length-45);
//			Main.LOGGER.info("checkDoneSlots(): checking dstSlot: "+dstSlot+" (item: "+p.b().getPath()+")");
			if(plannedSlots[dstSlot]) continue;
			if(p.name.equals(getName(slots[dstSlot]))){
				plannedSlots[dstSlot] = doneSlots[dstSlot] = true;
//				Main.LOGGER.info("checkDoneSlots(): done slot: "+dstSlot+" (item: "+p.b().getPath()+")");
			}
			else{
				final int srcSlot = findSlotWithItem(slots, p.name, plannedSlots);
				if(srcSlot == -1){
//					Main.LOGGER.info("checkDoneSlots(): cant find "+p.b().getPath()+" for slot "+dstSlot);
					continue;
				}
				plannedSlots[dstSlot] = plannedSlots[srcSlot] = true;
//				Main.LOGGER.info("checkDoneSlots(): planned slots: "+srcSlot+"->"+dstSlot+" (item: "+p.b().getPath()+")");
				//fakeSwapSlots(srcSlot, dstSlot);
			}
		}
		return plannedSlots;
	}

	private int depth;  // TODO: instead of running up to 3 times, just sort things properly the first time
	/** @return whether any clicks were started */
	public boolean organizeInventory(final boolean RESTOCK_ONLY, Runnable onComplete){
		//Main.LOGGER.info("InvOrganize: keybind pressed");
		if(ClickUtils.hasOngoingClicks()) return false;

		Minecraft client = Minecraft.getInstance();
		if(!(screen(client) instanceof AbstractContainerScreen hs)){
			Main.LOGGER.warn("InvOrganize: not in InventoryScreen");
			return false;
		}
		if(hs.getMenu().slots.size() < 46){
//			Main.LOGGER.warn("InvOrganize: Inventory too small to restock from (due to limitations in current code)");
			return false;
		}
		final boolean isInvScreen = screen(client) instanceof InventoryScreen;

		ItemStack[] simSlots = new ItemStack[hs.getMenu().slots.size()];
		boolean[] emptySlots = new boolean[simSlots.length];
		boolean[] doneSlots = new boolean[simSlots.length];
		for(int i=0; i<simSlots.length; ++i){
			simSlots[i] = hs.getMenu().getSlot(i).getItem().copy();
			emptySlots[i] = simSlots[i].isEmpty();
		}
		final int HOTBAR_START = isInvScreen ? 36 : simSlots.length-9;
		final int MAIN_INV_START = isInvScreen ? 9 : simSlots.length-36;

		// In restock mode, don't bother sorting anything in the player's inventory
//		if(RESTOCK_MODE) for(int i=MAIN_INV_START; i<simSlots.length; ++i) doneSlots[i] = true;

//		Main.LOGGER.info("InvOrganize: "+layoutMap.size()+" mappings, isInvScreen="+isInvScreen+", numSlots="+simSlots.length
//				+", hotbarStart="+HOTBAR_START+", invStart="+MAIN_INV_START);

		ArrayDeque<InvAction> clicks = new ArrayDeque<>();

		// Clear crafting inputs before sorting the player's inventory.
		if(!RESTOCK_ONLY && isInvScreen && depth == 0){
			for(int i=1; i<=4; ++i) if(!emptySlots[i]){
				final int originalCount = simSlots[i].getCount();
				if(simulateShiftClick(simSlots, emptySlots, /*includeHotbar=*/true, i) < originalCount)
					clicks.add(new InvAction(i, 0, ActionType.SHIFT_CLICK));
			}
		}
		if(isInvScreen) doneSlots[0] = true;  // The crafting result is not an independently movable stack.
		checkDoneSlots(simSlots, doneSlots, isInvScreen);
		boolean[] plannedSlots;
		if(isInvScreen){
			plannedSlots = Arrays.copyOf(doneSlots, doneSlots.length);
			// Equip armor
			for(SlotAndItemName p : layoutMap){
				final int dstSlot = p.slot == -106 ? 45 : p.slot;
				if(plannedSlots[dstSlot]) continue;
				if(p.name.equals(getName(simSlots[dstSlot]))){
					plannedSlots[dstSlot] = doneSlots[dstSlot] = true;
					continue;
				}
				else{
					final int srcSlot = findSlotWithItem(simSlots, p.name, plannedSlots);
					if(srcSlot == -1) continue;
					plannedSlots[dstSlot] = plannedSlots[srcSlot] = true;
				}

				if(dstSlot < 5 || dstSlot > 8) continue;  // Skip non-armor slots
				final int srcSlot = findSlotWithItem(simSlots, p.name, doneSlots);
				if(srcSlot == -1) continue;
				if(!simSlots[dstSlot].isEmpty()){
					if(simulateShiftClick(simSlots, emptySlots, /*includeHotbar=*/true, p.slot) != 0){
						Main.LOGGER.warn("InvOrganize: Unable to unequip incorrect armor - no room in inventory!");
						return false;
					}
					//client.player.sendMessage(Text.literal("Click: Unequipping armor"), false);
					clicks.add(new InvAction(p.slot, 0, ActionType.SHIFT_CLICK));
				}
				//client.player.sendMessage(Text.literal("Click: "+dstSlot+" Equipping armor"), false);
				clicks.add(new InvAction(srcSlot, 0, ActionType.SHIFT_CLICK));
				swapSlots(simSlots, emptySlots, srcSlot, dstSlot);
				doneSlots[dstSlot] = true;
				plannedSlots[srcSlot] = false;
			}
			checkDoneSlots(simSlots, doneSlots, isInvScreen);
		}

		if(!RESTOCK_ONLY){
			// Sort items which are starting FROM the hotbar
			plannedSlots = Arrays.copyOf(doneSlots, doneSlots.length);
			for(SlotAndItemName p : layoutMap){
				if(!isInvScreen && !isMainOrHotbar(p)) continue;
				final int dstSlot = p.slot == -106 ? 45 : p.slot + MAIN_INV_START-9;
//				if(dstSlot >= 36) usedHotbarAndOffhandSlots[dstSlot-36] = true;
				if(plannedSlots[dstSlot]) continue;
				if(p.name.equals(getName(simSlots[dstSlot]))){
					plannedSlots[dstSlot] = doneSlots[dstSlot] = true;
					continue;
				}
				else{
					final int srcSlot = findSlotWithItem(simSlots, p.name, plannedSlots);
					if(srcSlot == -1) continue;
					plannedSlots[dstSlot] = plannedSlots[srcSlot] = true;
				}

				final int srcSlot = findSlotWithItem(simSlots, p.name, doneSlots);
				//if(srcSlot == -1) continue;
				if(srcSlot < HOTBAR_START) continue;  // We want items coming FROM hotbar/offhand
//				client.player.sendMessage(Text.literal("Click: "+srcSlot+"->"+dstSlot+", Hotbar->Anywhere (sorting)"), false);
				if(isInvScreen && srcSlot == 45) clicks.add(new InvAction(dstSlot, 40, ActionType.HOTBAR_SWAP));
				else clicks.add(new InvAction(dstSlot, srcSlot-HOTBAR_START, ActionType.HOTBAR_SWAP));

				swapSlots(simSlots, emptySlots, srcSlot, dstSlot);
				doneSlots[dstSlot] = true;
				plannedSlots[srcSlot] = false;
			}
			checkDoneSlots(simSlots, doneSlots, isInvScreen);
		}

		// Remove junk from hotbar slots
		if(CLEAN_UNUSED_HOTBAR_SLOTS && isInvScreen){
			for(int i=HOTBAR_START; i<simSlots.length; ++i) if(!doneSlots[i] && !emptySlots[i]/* && !usedHotbarAndOffhandSlots[i-HOTBAR_START]*/){
				final int originalCount = simSlots[i].getCount();
				if(simulateShiftClick(simSlots, emptySlots, /*includeHotbar=*/i == 45, i) < originalCount){
//					client.player.sendMessage(Text.literal("Click: "+i+" Hotbar->UpperInv (cleaning)"), false);
					clicks.add(new InvAction(i, 0, ActionType.SHIFT_CLICK));
				}
			}
			checkDoneSlots(simSlots, doneSlots, isInvScreen);
		}

		// Stuff for Container->Inventory restock logic:
		boolean CAN_RESTOCK_FROM_CONTAINER = true;
		final boolean LEAVE_ONE;
		final HashSet<Item> alreadyRestockedItems;
		final HashMap<Item, Integer> countainerCounts;
		final HashSet<Item> itemsInInv;
		if(isInvScreen){alreadyRestockedItems = null; countainerCounts = null; itemsInInv = null; LEAVE_ONE = false;}
		else{
			final OptionInventoryRestockIf limits = (OptionInventoryRestockIf)Configs.Generic.INV_RESTOCK_IF.getOptionListValue();
			final OptionInventoryRestockLeave leave = (OptionInventoryRestockLeave)Configs.Generic.INV_RESTOCK_LEAVE.getOptionListValue();
			LEAVE_ONE = leave == OptionInventoryRestockLeave.ONE_ITEM || leave == OptionInventoryRestockLeave.ONE_STACK;

			if(!RESTOCK_ONLY_1_SLOT_PER_TYPE) alreadyRestockedItems = null;
			else{
				alreadyRestockedItems = new HashSet<>();
				for(SlotAndItemName p : layoutMap){
					if(!isMainOrHotbar(p)) continue;
					final ItemStack stack = simSlots[p.slot + simSlots.length-45];
					if(p.name.equals(getName(stack))) alreadyRestockedItems.add(stack.getItem());
				}
			}
			if(LEAVE_ONE || limits == OptionInventoryRestockIf.ONE_TYPE){
				countainerCounts = new HashMap<>();
				for(int i=0; i<MAIN_INV_START; ++i){
					Integer occ = countainerCounts.get(simSlots[i].getItem());
					countainerCounts.put(simSlots[i].getItem(), occ == null ? 1 : occ+1);
				}
				if(limits == OptionInventoryRestockIf.ONE_TYPE && countainerCounts.size() > 1){
					CAN_RESTOCK_FROM_CONTAINER = false;
				}
//				Main.LOGGER.info("InvOrganize: countainerCounts="+countainerCounts);
			}
			else countainerCounts = null;
			if(limits == OptionInventoryRestockIf.RESUPPLY){
				HashSet<Identifier> itemNamesInInv = new HashSet<>();
				layoutMap.stream().map(SlotAndItemName::name).forEach(itemNamesInInv::add);
				CAN_RESTOCK_FROM_CONTAINER &= IntStream.range(0, MAIN_INV_START).allMatch(i -> itemNamesInInv.contains(getName(simSlots[i])));
			}
			if(!DONT_RESTOCK_IF_ALREADY_IN_INV) itemsInInv = null;
			else{
				itemsInInv = new HashSet<>();
				for(int i=MAIN_INV_START; i<simSlots.length; ++i) itemsInInv.add(simSlots[i].getItem());
//				Main.LOGGER.info("InvOrganize: itemsInInv="+itemsInInv);
			}
		}

		// Sort upper-inventory items
		final WholeStackSwaps wholeSwaps = new WholeStackSwaps(simSlots.length, HOTBAR_START, isInvScreen ? 45 : -1);
		plannedSlots = Arrays.copyOf(doneSlots, doneSlots.length);
		int hb = -1; for(int i=0; i<9; ++i) if(emptySlots[i+HOTBAR_START]){hb = i; break;}  // Find usable hb slot
		if(hb == -1 && isInvScreen) hb = 40;
		if(hb != -1) for(SlotAndItemName p : layoutMap){
			if(!isInvScreen && !isMainOrHotbar(p)) continue;
			final int dstSlot = p.slot== -106 ? 45 : p.slot + MAIN_INV_START-9;
			if(plannedSlots[dstSlot]) continue;
			if(RESTOCK_ONLY && !simSlots[dstSlot].isEmpty()) continue;
			if(p.name.equals(getName(simSlots[dstSlot]))){
				plannedSlots[dstSlot] = doneSlots[dstSlot] = true;
				continue;
			}
			else{
				final int srcSlot = findSlotWithItem(simSlots, p.name, plannedSlots);
				if(srcSlot == -1) continue;
				plannedSlots[dstSlot] = plannedSlots[srcSlot] = true;
			}

			if(dstSlot >= HOTBAR_START) continue;  // Sort items going INTO hotbar/offhand last
			if(dstSlot < MAIN_INV_START){  // Armor slot that got missed during armor sort section! Likely not in an invScreen
				assert !isInvScreen;
				continue;
			}
			final int srcSlot = findSlotWithItem(simSlots, p.name, doneSlots);
			if(srcSlot == -1 || doneSlots[srcSlot]) continue;
			if(RESTOCK_ONLY && srcSlot >= MAIN_INV_START) continue;
			if(!CAN_RESTOCK_FROM_CONTAINER && srcSlot < MAIN_INV_START) continue;
			if(RESTOCK_ONLY_1_SLOT_PER_TYPE && !isInvScreen && srcSlot < MAIN_INV_START && alreadyRestockedItems.contains(simSlots[srcSlot].getItem())) continue;
			if(DONT_RESTOCK_IF_ALREADY_IN_INV && !isInvScreen && srcSlot < MAIN_INV_START && itemsInInv.contains(simSlots[srcSlot].getItem())) continue;
			if(srcSlot < MAIN_INV_START && LEAVE_ONE){  // Avoid taking 100% of any item type from src container
				Integer occ = countainerCounts.get(simSlots[srcSlot].getItem());
				assert occ != null && occ > 0;
				if(occ > 1) countainerCounts.put(simSlots[srcSlot].getItem(), occ-1);
				else{
//					final int count = simSlots[srcSlot].getCount();
//					if(count < 2) continue;
//					clicks.add(new ClickEvent(srcSlot, count <= 3 ? 1 : 0, SlotActionType.PICKUP));
//					if(count > 3) clicks.add(new ClickEvent(srcSlot, 1, SlotActionType.PICKUP));
//					clicks.add(new ClickEvent(dstSlot, 0, SlotActionType.PICKUP));
//					simSlots[srcSlot].setCount(count/2);
//					doneSlots[dstSlot] = true;
					continue;
				}
			}
//			client.player.sendMessage(Text.literal("Click: "+srcSlot+"->"+dstSlot+" UpperInv->Hotbar->UpperInv"), false);
			final int temporarySlot = hb == 40 ? 45 : hb+HOTBAR_START;
			// Restricted container slots and oversized stacks do not swap whole: click those out as-is.
			if(srcSlot >= MAIN_INV_START && fitsSlot(simSlots[srcSlot]) && fitsSlot(simSlots[dstSlot]) && fitsSlot(simSlots[temporarySlot])){
				wholeSwaps.swap(srcSlot, dstSlot);
			}
			else{
				wholeSwaps.flush(clicks, hb);
				InventoryTransferPlanner.swapStacks(clicks, srcSlot, dstSlot,
						isInvScreen && srcSlot == 45 ? 40 : srcSlot >= HOTBAR_START ? srcSlot-HOTBAR_START : -1,
						-1, hb, !emptySlots[dstSlot] || !emptySlots[temporarySlot]);
			}
			swapSlots(simSlots, emptySlots, srcSlot, dstSlot);
			if(RESTOCK_ONLY_1_SLOT_PER_TYPE && !isInvScreen) alreadyRestockedItems.add(simSlots[dstSlot].getItem());
			doneSlots[dstSlot] = true;
			plannedSlots[srcSlot] = false;
		}

		// Fill hotbar slots
		for(SlotAndItemName p : layoutMap){
			if(!isInvScreen && !isMainOrHotbar(p)) continue;
			final int dstSlot = p.slot == -106 ? 45 : p.slot + MAIN_INV_START-9;
			if(doneSlots[dstSlot]) continue;
			if(RESTOCK_ONLY && !simSlots[dstSlot].isEmpty()) continue;
			//if(needEarlier.contains(p.b().getPath())) continue;
			if(p.name.equals(getName(simSlots[dstSlot]))){doneSlots[dstSlot]=true; continue;}
			//needEarlier.add(p.b().getPath());

			if(dstSlot < HOTBAR_START) continue;  // items going INTO hotbar/offhand
			final int srcSlot = findSlotWithItem(simSlots, p.name, doneSlots);
			if(srcSlot == -1 || doneSlots[srcSlot]) continue;
			if(RESTOCK_ONLY && srcSlot >= MAIN_INV_START) continue;
			if(!CAN_RESTOCK_FROM_CONTAINER && srcSlot < MAIN_INV_START) continue;
			if(RESTOCK_ONLY_1_SLOT_PER_TYPE && !isInvScreen && srcSlot < MAIN_INV_START && alreadyRestockedItems.contains(simSlots[srcSlot].getItem())) continue;
			if(DONT_RESTOCK_IF_ALREADY_IN_INV && !isInvScreen && srcSlot < MAIN_INV_START && itemsInInv.contains(simSlots[srcSlot].getItem())) continue;
			if(srcSlot < MAIN_INV_START && LEAVE_ONE){  // Avoid taking 100% of any item type from src container
				Integer occ = countainerCounts.get(simSlots[srcSlot].getItem());
				assert occ != null && occ > 0;
				if(occ > 1) countainerCounts.put(simSlots[srcSlot].getItem(), occ-1);
				else{
//					final int count = simSlots[srcSlot].getCount();
//					if(count < 2) continue;
//					clicks.add(new ClickEvent(srcSlot, count <= 3 ? 1 : 0, SlotActionType.PICKUP));
//					if(count > 3) clicks.add(new ClickEvent(srcSlot, 1, SlotActionType.PICKUP));
//					clicks.add(new ClickEvent(dstSlot, 0, SlotActionType.PICKUP));
//					simSlots[srcSlot].setCount(count/2);
//					doneSlots[dstSlot] = true;
					continue;
				}
			}
//			client.player.sendMessage(Text.literal("Click: "+srcSlot+"->"+dstSlot+" UpperInv->Hotbar"), false);
			if(srcSlot >= MAIN_INV_START && fitsSlot(simSlots[srcSlot]) && fitsSlot(simSlots[dstSlot])) wholeSwaps.swap(srcSlot, dstSlot);
			else{
				wholeSwaps.flush(clicks, hb);
				clicks.add(new InvAction(srcSlot, isInvScreen && dstSlot == 45 ? 40 : dstSlot-HOTBAR_START, ActionType.HOTBAR_SWAP));
			}

			swapSlots(simSlots, emptySlots, srcSlot, dstSlot);
			if(RESTOCK_ONLY_1_SLOT_PER_TYPE && !isInvScreen) alreadyRestockedItems.add(simSlots[dstSlot].getItem());
			doneSlots[dstSlot] = true;
			//needEarlier.remove(p.b().getPath());
		}
		wholeSwaps.flush(clicks, hb);  // Upper-inventory and hotbar swaps are minimized together.

		// Handle leftover armor for container -> inventory
		if(!isInvScreen && CAN_RESTOCK_FROM_CONTAINER) for(SlotAndItemName p : layoutMap){
			if(p.slot < 5 || p.slot > 8) continue;
			if(!getArmorSlot(client.player, p.slot-5).isEmpty()) continue;
			final int srcSlot = findSlotWithItem(simSlots, p.name, doneSlots);
			if(srcSlot == -1 || srcSlot >= MAIN_INV_START) continue;
			if(srcSlot < MAIN_INV_START && LEAVE_ONE){  // Avoid taking 100% of any item type from src container
				Integer occ = countainerCounts.get(simSlots[srcSlot].getItem());
				assert occ != null && occ > 0;
				if(occ > 1) countainerCounts.put(simSlots[srcSlot].getItem(), occ-1);
				else{
//					final int count = simSlots[srcSlot].getCount();
//					if(count < 2) continue; // Most armor is unstackable and will continue here, but carved_pumpkins can be handled below
//					if(count <= 3) clicks.add(new ClickEvent(srcSlot, 1, SlotActionType.PICKUP)); // Pickup half (leaving one)
//					else{
//						clicks.add(new ClickEvent(srcSlot, 0, SlotActionType.PICKUP)); // Pickup all
//						clicks.add(new ClickEvent(srcSlot, 1, SlotActionType.PICKUP)); // Put back one
//					}
//					clicks.add(new ClickEvent(srcSlot, 0, SlotActionType.QUICK_MOVE)); // Shift-click the one
//					clicks.add(new ClickEvent(srcSlot, 0, SlotActionType.PICKUP)); // Put back rest
					continue;
				}
			}
//			client.player.sendMessage(Text.literal("Click: "+srcSlot+" Container->Inventory (armor slot unavailable)"), false);
			clicks.add(new InvAction(srcSlot, 0, ActionType.SHIFT_CLICK));
		}

		final int numClicks = clicks.size();
		if(numClicks == 0){
			depth = 0;
//			Main.LOGGER.info("InvOrganize: no clicks required");
			if(onComplete != null) onComplete.run();
			return false;
		}
		ClickUtils.executeClicks(/*canProceed=*/_->true,
//				_0->{
//					//client.player.sendMessage(Text.literal("click "+c.slotId()+" "+c.button()+" "+c.actionType()), false);
//					return true;
//				},
				()->{
//					client.player.sendMessage(Text.literal("InvOrganize: done! clicks required: "+numClicks), false);
					Main.LOGGER.info("InvOrganize: done! clicks required: "+numClicks);
					if(++depth <= 3 && !RESTOCK_ONLY) organizeInventory(false, onComplete);  // Try running again in case of straggler items
					else{
						depth = 0;
						if(onComplete != null) onComplete.run();
					}
				}, clicks);
		return true;
	}

	private static SlotAndItemName parseRule(String rule){
		final String value = rule.replaceAll("\\s", "");
		final int colon = value.indexOf(':');
		if(colon < 0 || value.startsWith("#")) return null;  // Preserve legacy note rows.
		final int slot;
		try{slot = Integer.parseInt(value.substring(0, colon));}
		catch(NumberFormatException e){throw new IllegalArgumentException("Invalid slot: "+value);}
		if(slot != -106 && (slot < 1 || slot > 45)) throw new IllegalArgumentException("Slot must be between 1 and 45 (or -106: offhand)");
		final Identifier id = Identifier.tryParse(value.substring(colon+1));
		if(id == null || !BuiltInRegistries.ITEM.containsKey(id)) throw new IllegalArgumentException("Unknown item: "+value.substring(colon+1));
		return new SlotAndItemName(slot, id);
	}

	public void refreshLayout(List<String> strings){
		final List<SlotAndItemName> parsed = new ArrayList<>();
		for(String rule : strings){
			try{
				final SlotAndItemName entry = parseRule(rule);
				if(entry != null) parsed.add(entry);
			}
			catch(IllegalArgumentException e){Main.LOGGER.warn("InvOrganize: Skipping rule: {}", e.getMessage());}
		}
		layoutMap = List.copyOf(parsed);
	}

	public KeybindInventoryOrganize(List<String> strings){
		refreshLayout(strings);
//		new Keybind(keybind_name, ()->organizeInventory(false, null), HandledScreen.class::isInstance, isFirstRegistered ? GLFW.GLFW_KEY_E : -1);
//		isFirstRegistered = false;
	}
}