package net.evmodder.evmod.keybinds;

import static net.evmodder.evmod.compat.MinecraftCompat.screen;

import java.util.ArrayDeque;
import java.util.List;
import java.util.stream.IntStream;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.apis.ClickUtils;
import net.evmodder.evmod.apis.ClickUtils.ActionType;
import net.evmodder.evmod.apis.ClickUtils.InvAction;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.Holder;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantment;

// Enchanting has no output slot: previews and the enchanted input are server-owned.
final class EnchantingRestock{
	private static final int MAX_APPROVALS = 128, MAX_LAPIS_COST = 3;
	private record Approval(ItemStack input, int button, int requiredLevel, int clue, int clueLevel){
		boolean matches(EnchantmentMenu menu){
			return ItemStack.isSameItemSameComponents(input, menu.getSlot(0).getItem())
					&& menu.costs[button] == requiredLevel && menu.enchantClue[button] == clue
					&& menu.levelClue[button] == clueLevel;
		}
	}
	private enum Stage{PREVIEW, RESULT}
	private static final class Run{
		final EnchantmentMenu menu;
		final ItemStack input;
		final boolean bulk;
		final List<Approval> approvals;
		Stage stage = Stage.PREVIEW;
		int dataMask;
		int levelsLeft;
		Approval selected;
		boolean resultConfirmed, seedConfirmed;
		Run(EnchantmentMenu menu, ItemStack input, boolean bulk, List<Approval> approvals){
			this.menu = menu; this.input = input.copyWithCount(1); this.bulk = bulk; this.approvals = approvals;
		}
	}
	private final ArrayDeque<Approval> approvals = new ArrayDeque<>();
	private Approval manualApproval;
	private EnchantmentMenu manualMenu;
	private Run run;

	void cancel(){run = null; manualApproval = null; manualMenu = null;}

	EnchantingRestock(){
		// Clue IDs belong to the connection's enchantment registry.
		ClientPlayConnectionEvents.DISCONNECT.register((_, client)->client.executeIfPossible(()->{
			cancel(); approvals.clear();
		}));
	}

	private static boolean canPay(Minecraft client, EnchantmentMenu menu, int button){
		return client.player.getAbilities().instabuild || client.player.experienceLevel >= Math.max(menu.costs[button], button+1)
				&& menu.getSlot(1).getItem().is(Items.LAPIS_LAZULI) && menu.getSlot(1).getItem().getCount() >= button+1;
	}

	void onButton(int containerId, int button){
		if(ClickUtils.isThisClickBotted()) return;
		cancel();
		final Minecraft client = Minecraft.getInstance();
		if(client.player == null || !(client.player.containerMenu instanceof EnchantmentMenu menu)
				|| menu.containerId != containerId || button < 0 || button > 2
				|| !menu.getSlot(0).getItem().isEnchantable() || menu.costs[button] <= 0
				|| menu.enchantClue[button] < 0 || menu.levelClue[button] <= 0
				|| !canPay(client, menu, button)) return;
		manualMenu = menu;
		manualApproval = new Approval(menu.getSlot(0).getItem().copyWithCount(1), button,
				menu.costs[button], menu.enchantClue[button], menu.levelClue[button]);
	}

	private static boolean enchanted(ItemStack input, ItemStack output){
		return !output.isEmpty() && (input.is(Items.BOOK) ? output.is(Items.ENCHANTED_BOOK)
				: ItemStack.isSameItem(input, output) && output.isEnchanted());
	}
	private static boolean approvedOutput(Minecraft client, Approval approval, ItemStack output){
		if(client.level == null || !enchanted(approval.input, output)) return false;
		final Holder<Enchantment> enchantment = client.level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
				.asHolderIdMap().byId(approval.clue);
		return enchantment != null && EnchantmentHelper.getEnchantmentsForCrafting(output).getLevel(enchantment) == approval.clueLevel;
	}

	void onSlotUpdate(int containerId, int slot, ItemStack stack){
		if(slot != 0) return;
		final Minecraft client = Minecraft.getInstance();
		if(client.player == null) return;
		if(manualApproval != null && manualMenu == client.player.containerMenu && manualMenu.containerId == containerId
				&& approvedOutput(client, manualApproval, stack)){
			approvals.addFirst(manualApproval);
			while(approvals.size() > MAX_APPROVALS) approvals.removeLast();
			manualApproval = null;
			manualMenu = null;
		}
		if(run != null && run.menu == client.player.containerMenu && run.menu.containerId == containerId
				&& run.stage == Stage.RESULT && approvedOutput(client, run.selected, stack)) run.resultConfirmed = true;
	}

	void onData(int containerId, int id){
		if(run == null || Minecraft.getInstance().player == null || run.menu != Minecraft.getInstance().player.containerMenu
				|| run.menu.containerId != containerId || id < 0 || id >= 10) return;
		if(run.stage == Stage.PREVIEW) run.dataMask |= 1 << id;
		else if(id == 3) run.seedConfirmed = true;
	}

	private static int source(Minecraft client, EnchantmentMenu menu, ItemStack input){
		return IntStream.range(2, menu.slots.size()).filter(i -> {
			final Slot slot = menu.getSlot(i);
			return slot.container == client.player.getInventory() && ItemStack.isSameItemSameComponents(input, slot.getItem());
		}).findFirst().orElse(-1);
	}

	private boolean active(Minecraft client, Run task){
		return run == task && client.player != null && client.gameMode != null && client.player.containerMenu == task.menu
				&& screen(client) instanceof AbstractContainerScreen<?> gui && gui.getMenu() == task.menu;
	}
	private static int availableLevels(Minecraft client, Run task){
		return client.player.getAbilities().instabuild ? Integer.MAX_VALUE : Math.min(client.player.experienceLevel, task.levelsLeft);
	}

	private void move(Minecraft client, Run task, int slot, ItemStack expected, Runnable complete){
		final ArrayDeque<InvAction> clicks = new ArrayDeque<>();
		clicks.add(new InvAction(slot, 0, ActionType.SHIFT_CLICK));
		ClickUtils.executeClicks(_->{
			if(active(client, task) && task.menu.getCarried().isEmpty()
					&& ItemStack.matches(expected, task.menu.getSlot(slot).getItem())) return true;
			clicks.clear(); run = null; return false;
		}, ()->{if(active(client, task)) complete.run();}, clicks);
	}

	private void prepareNext(Minecraft client, Run task){
		final ItemStack current = task.menu.getSlot(0).getItem();
		if(!current.isEmpty()){
			if(!enchanted(task.input, current)){run = null; return;}
			move(client, task, 0, current.copy(), ()->{
				if(!task.menu.getSlot(0).hasItem()) prepareNext(client, task);
				else run = null;  // No inventory space: never loop on an unsuccessful quick move.
			});
			return;
		}
		final List<Approval> matching = task.approvals;
		if(matching.isEmpty() || matching.stream()
				.noneMatch(a -> availableLevels(client, task) >= Math.max(a.requiredLevel, a.button+1))){run = null; return;}
		if(!client.player.getAbilities().instabuild){
			final int minimumLapis = matching.stream().mapToInt(a -> a.button+1).min().orElse(1);
			final int lapis = task.menu.getGoldCount()+IntStream.range(2, task.menu.slots.size())
					.mapToObj(i -> task.menu.getSlot(i).getItem()).filter(stack -> stack.is(Items.LAPIS_LAZULI)).mapToInt(ItemStack::getCount).sum();
			if(lapis < minimumLapis){run = null; return;}
		}
		final int itemSlot = source(client, task.menu, task.input);
		if(itemSlot < 0){run = null; return;}
		task.stage = Stage.PREVIEW;
		task.dataMask = 0;
		task.resultConfirmed = task.seedConfirmed = false;
		move(client, task, itemSlot, task.menu.getSlot(itemSlot).getItem().copy(), ()->{
			if(!ItemStack.isSameItemSameComponents(task.input, task.menu.getSlot(0).getItem())) run = null;
		});
	}

	private List<Approval> forInput(ItemStack input){
		return approvals.stream().filter(a -> ItemStack.isSameItemSameComponents(a.input, input)).toList();
	}
	void start(Minecraft client, EnchantmentMenu menu, boolean bulk){
		if(run != null){cancel(); return;}
		if(approvals.isEmpty()) return;
		ItemStack input = menu.getSlot(0).getItem();
		if(!input.isEmpty() && !input.isEnchantable()){
			if(!bulk) return;
			input = ItemStack.EMPTY;
		}
		if(input.isEmpty()){
			for(Approval approval : approvals){
				if((!menu.getSlot(0).hasItem() || enchanted(approval.input, menu.getSlot(0).getItem()))
						&& source(client, menu, approval.input) >= 0){input = approval.input; break;}
				if(!Configs.Hotkeys.CRAFT_RESTOCK_SMART.getBooleanValue()) break;
			}
		}
		final List<Approval> matching = forInput(input);
		if(input.isEmpty() || matching.isEmpty()) return;
		run = new Run(menu, input, bulk, matching);
		run.levelsLeft = client.player.experienceLevel;
		if(ItemStack.isSameItemSameComponents(input, menu.getSlot(0).getItem())){
			run.dataMask = (1 << 10)-1;  // Already displayed previews; no insertion is pending.
		}
		else prepareNext(client, run);
	}

	private static boolean selectPreview(Run task){
		final List<Approval> matching = task.approvals;
		Approval approval = null;
		// Resolve every higher approved tier before considering a lower-tier seed reroll.
		for(int tier=2; tier>=0 && approval == null; --tier){
			final int button = tier;
			if(matching.stream().noneMatch(a -> a.button == button)) continue;
			if((task.dataMask & (1 << tier)) != 0 && task.menu.costs[tier] == 0) continue;
			final int fields = (1 << tier) | (1 << (tier+4)) | (1 << (tier+7));
			if((task.dataMask & fields) != fields) return false;
			approval = matching.stream().filter(a -> a.button == button && a.matches(task.menu)).findFirst().orElse(null);
		}
		task.selected = approval;
		return true;
	}

	void tick(Minecraft client){
		if(manualMenu != null && (client.player == null || client.player.containerMenu != manualMenu)){
			manualMenu = null; manualApproval = null;
		}
		final Run task = run;
		if(task == null) return;
		if(!active(client, task)){cancel(); return;}
		if(ClickUtils.hasOngoingClicks()) return;
		if(task.stage == Stage.RESULT){
			if(task.resultConfirmed && task.seedConfirmed){
				// The item/seed packets can arrive before the corresponding player-XP packet.
				task.levelsLeft -= task.selected.button+1;
				task.resultConfirmed = false;
				if(task.bulk) prepareNext(client, task);
				else run = null;
			}
			return;
		}
		if(!ItemStack.isSameItemSameComponents(task.input, task.menu.getSlot(0).getItem())){run = null; return;}
		// Lapis is an input too: restock it even when no preview matches and the player enchants by hand.
		if(!client.player.getAbilities().instabuild && task.menu.getGoldCount() < MAX_LAPIS_COST){
			final int lapis = source(client, task.menu, new ItemStack(Items.LAPIS_LAZULI));
			if(lapis >= 0){
				final int before = task.menu.getGoldCount();
				move(client, task, lapis, task.menu.getSlot(lapis).getItem().copy(), ()->{
					if(task.menu.getGoldCount() <= before) run = null;
				});
				return;
			}
		}
		if(!selectPreview(task)) return;
		final Approval approval = task.selected;
		if(approval == null){run = null; return;}
		final int tier = approval.button;
		if(!client.player.getAbilities().instabuild && (task.menu.getGoldCount() < tier+1
				|| availableLevels(client, task) < Math.max(approval.requiredLevel, tier+1))){run = null; return;}
		if(!task.bulk){run = null; return;}  // TAB prepares the inputs; the modifier authorizes enchanting.
		final Approval selected = approval;
		final ArrayDeque<InvAction> clicks = new ArrayDeque<>();
		clicks.add(new InvAction(-1, tier, ActionType.MENU_BUTTON));
		ClickUtils.executeClicks(_->{
			if(!active(client, task) || !task.menu.getCarried().isEmpty() || !selectPreview(task) || task.selected != selected
					|| availableLevels(client, task) < Math.max(selected.requiredLevel, tier+1)
					|| !canPay(client, task.menu, tier) || !task.menu.clickMenuButton(client.player, tier)){
				clicks.clear(); run = null; return false;
			}
			task.stage = Stage.RESULT;
			task.selected = selected;
			task.levelsLeft = availableLevels(client, task);
			task.resultConfirmed = task.seedConfirmed = false;
			return true;
		}, ()->{}, clicks);
	}
}