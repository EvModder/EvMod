package net.evmodder.evmod.keybinds;

import static net.evmodder.evmod.compat.MinecraftCompat.craftingRemainder;
import static net.evmodder.evmod.compat.MinecraftCompat.screen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.Main;
import net.evmodder.evmod.apis.ClickUtils;
import net.evmodder.evmod.apis.ClickUtils.ActionType;
import net.evmodder.evmod.apis.ClickUtils.InvAction;
import net.evmodder.evmod.apis.InventoryTransferPlanner;
import net.evmodder.evmod.apis.TickListener;
import net.evmodder.evmod.mixin.AccessorAnvilScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.core.Holder;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.StackedContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.ItemCombinerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;

public final class KeybindCraftingRestock implements TickListener{
	public interface AnvilNameController{
		void evmod$clearNameProtection();
	}

	private static final class Source{
		final int slot, hotbarButton;
		int count;
		Source(int slot, int count, int hotbarButton){this.slot = slot; this.count = count; this.hotbarButton = hotbarButton;}
	}
	private record QuickMove(int destination, int remaining){}
	private record OneClickMove(Source source, boolean hotbarSwap, int consumed){}
	private record Layout(int resultSlot, int[] inputSlots){}
	private record Ingredient(int slot, ItemStack stack){}
	private record Amount(ItemStack type, int count){}
	private record Transfer(int source, int destination, int sourceCount, int destinationCount, int maxStackSize, int amount,
			int hotbarButton){}
	// Server-predicted inventory contents (in Inventory order) and grid stacks after a recipe book placement.
	private record Placement(List<Slot> storage, ItemStack[] contents, List<ItemStack> grid, boolean changesGrid){}
	// A recipe book placement (entry set; sent unless the grid already holds it), or clicks.
	private record GridFill(RecipeDisplayEntry entry, boolean place, boolean useMaxItems, int placedCount, ArrayDeque<InvAction> clicks){}
	private record CachedRecipe(Class<? extends AbstractContainerMenu> menuClass, int resultSlot,
			List<Ingredient> ingredients, ItemStack result, int selectionButton, String anvilName, String anvilInputName, int anvilCost,
			boolean craftAll, boolean dropOutput){
		ItemStack keptResult(){return dropOutput ? ItemStack.EMPTY : result;}  // Dropped output needs no inventory space.
	}
	private static final int MAX_RECIPES_PER_MENU = 32, MAX_GRINDSTONE_RECIPES = 256;
	private static final class PendingCraft{
		final CachedRecipe recipe;
		final int containerId, initialStateId;
		final boolean requiresServerConfirmation;
		final boolean bulk;
		final RecipeDisplayEntry recipeBookEntry;  // Null when restocked with clicks.
		final int placedCount;  // Per grid slot; 0 if unknown.
		boolean serverConfirmed;
		int fitWaitTicks;

		PendingCraft(CachedRecipe recipe, int containerId, int initialStateId,
				boolean requiresServerConfirmation, boolean bulk, RecipeDisplayEntry recipeBookEntry, int placedCount){
			this.recipe = recipe;
			this.containerId = containerId;
			this.initialStateId = initialStateId;
			this.requiresServerConfirmation = requiresServerConfirmation;
			this.bulk = bulk;
			this.recipeBookEntry = recipeBookEntry;
			this.placedCount = placedCount;
		}
	}
	private static final class PendingBulkRepeat{
		final CachedRecipe recipe;
		final int containerId, initialStateId;
		final List<Ingredient> inputsBefore;
		boolean clickSent, serverConfirmed;

		PendingBulkRepeat(CachedRecipe recipe, AbstractContainerMenu menu){
			this.recipe = recipe;
			containerId = menu.containerId;
			initialStateId = menu.getStateId();
			inputsBefore = recipe.ingredients.stream()
					.map(ingredient -> new Ingredient(ingredient.slot, menu.getSlot(ingredient.slot).getItem().copy())).toList();
		}

		boolean inputChanged(int slot, ItemStack stack){
			return inputsBefore.stream().anyMatch(ingredient -> ingredient.slot == slot && !ItemStack.matches(ingredient.stack, stack));
		}
		boolean inputChanged(AbstractContainerMenu menu){
			return inputsBefore.stream().anyMatch(ingredient -> ingredient.slot >= menu.slots.size()
					|| !ItemStack.matches(ingredient.stack, menu.getSlot(ingredient.slot).getItem()));
		}
		// The server only sends slots the client mispredicted, so wait for the local view instead:
		// every input the take consumes (cleared, or shrunk for material repairs) must have changed.
		boolean allConsumedInputsChanged(AbstractContainerMenu menu){
			return inputsBefore.stream().allMatch(ingredient -> ingredient.stack.isEmpty()
					|| !ItemStack.matches(ingredient.stack, menu.getSlot(ingredient.slot).getItem()));
		}
		// Craft-all takes one of each input per craft until the smallest runs out; the client predicts only one craft,
		// so this waits for the server's corrections when it made more.
		boolean craftAllConsumed(AbstractContainerMenu menu){
			final int crafts = inputsBefore.stream().filter(ingredient -> !ingredient.stack.isEmpty())
					.mapToInt(ingredient -> ingredient.stack.getCount()).min().orElse(0);
			return inputsBefore.stream().allMatch(ingredient -> {
				if(ingredient.stack.isEmpty()) return true;
				final ItemStack stack = menu.getSlot(ingredient.slot).getItem();
				final int left = ingredient.stack.getCount()-crafts;
				return left == 0 ? !ItemStack.isSameItemSameComponents(ingredient.stack, stack)  // Used up, or replaced by its remainder.
						: ItemStack.isSameItemSameComponents(ingredient.stack, stack) && stack.getCount() == left;
			});
		}
	}

	private final Map<Class<? extends AbstractContainerMenu>, ArrayDeque<CachedRecipe>> recipeHistories =
			new HashMap<>();
	private PendingCraft pendingCraft;
	private PendingBulkRepeat pendingBulkRepeat;
	private final EnchantingRestock enchanting = new EnchantingRestock();

	public KeybindCraftingRestock(){TickListener.register(this);}

	private static final boolean willCraftItem(ContainerInput action){
		return switch(action){
			case PICKUP, QUICK_MOVE, SWAP, THROW -> true;
			default -> false;
		};
	}

	private static final Layout getLayout(AbstractContainerMenu menu){
		if(menu instanceof InventoryMenu) return new Layout(InventoryMenu.RESULT_SLOT,
				IntStream.range(InventoryMenu.CRAFT_SLOT_START, InventoryMenu.CRAFT_SLOT_END).toArray());
		if(menu instanceof CraftingMenu) return new Layout(CraftingMenu.RESULT_SLOT, IntStream.range(1, 10).toArray());
		if(menu instanceof ItemCombinerMenu itemCombiner){
			final int resultSlot = itemCombiner.getResultSlot();
			return new Layout(resultSlot, IntStream.range(0, resultSlot).toArray());
		}
		if(menu instanceof GrindstoneMenu) return new Layout(GrindstoneMenu.RESULT_SLOT,
				new int[]{GrindstoneMenu.INPUT_SLOT, GrindstoneMenu.ADDITIONAL_SLOT});
		if(menu instanceof StonecutterMenu) return new Layout(StonecutterMenu.RESULT_SLOT, new int[]{StonecutterMenu.INPUT_SLOT});
//		if(menu instanceof CartographyTableMenu) return new Layout(CartographyTableMenu.RESULT_SLOT,
//				new int[]{CartographyTableMenu.MAP_SLOT, CartographyTableMenu.ADDITIONAL_SLOT});
//		if(menu instanceof LoomMenu) return new Layout(/*resultSlot=*/3, new int[]{/*banner=*/0, /*dye=*/1, /*pattern=*/2});
		return null;
	}

	private static final int getSelectionButton(AbstractContainerMenu menu){
		if(menu instanceof StonecutterMenu stonecutter) return stonecutter.getSelectedRecipeIndex();
//		if(menu instanceof LoomMenu loom) return loom.getSelectedBannerPatternIndex();
		return -1;
	}

	private static final String getCustomName(ItemStack stack){
		return stack.getCustomName() == null ? null : stack.getCustomName().tryCollapseToString();
	}
	private static final boolean hasSameInputs(CachedRecipe a, CachedRecipe b){
		if(a.selectionButton != b.selectionButton || a.ingredients.size() != b.ingredients.size()) return false;
		for(int i=0; i<a.ingredients.size(); ++i){
			final Ingredient x = a.ingredients.get(i), y = b.ingredients.get(i);
			if(x.slot != y.slot || !ItemStack.isSameItemSameComponents(x.stack, y.stack)) return false;
		}
		return true;
	}
	private final void cacheRecipe(CachedRecipe recipe){
		final ArrayDeque<CachedRecipe> history = recipeHistories.computeIfAbsent(recipe.menuClass, _->new ArrayDeque<>());
		history.removeIf(older -> hasSameInputs(older, recipe));  // The newest operation on the same inputs supersedes older ones.
		history.addFirst(recipe);
		final int limit = recipe.menuClass == GrindstoneMenu.class ? MAX_GRINDSTONE_RECIPES : MAX_RECIPES_PER_MENU;
		while(history.size() > limit) history.removeLast();
	}
	private static final int namingCost(String inputName, String resultName){return Objects.equals(inputName, resultName) ? 0 : 1;}
	private static final boolean isAnvilRename(CachedRecipe recipe){return recipe.ingredients.get(AnvilMenu.ADDITIONAL_SLOT).stack.isEmpty();}
	// Rename-only takes keep the repair cost, so one before or after another anvil operation that also renames is
	// redundant: the earlier input with the newer name gives the same item, for no more levels than that operation.
	private final CachedRecipe flattenAnvilRename(CachedRecipe recipe){
		if(recipe.menuClass != AnvilMenu.class) return null;
		final ArrayDeque<CachedRecipe> history = recipeHistories.get(AnvilMenu.class);
		if(history == null) return null;
		final boolean rename = isAnvilRename(recipe);
		final ItemStack input = recipe.ingredients.get(AnvilMenu.INPUT_SLOT).stack;
		for(CachedRecipe earlier : history){
			if(!ItemStack.isSameItemSameComponents(earlier.result, input) || (!rename && !isAnvilRename(earlier))) continue;
			final Ingredient firstInput = earlier.ingredients.get(AnvilMenu.INPUT_SLOT);
			if(ItemStack.isSameItemSameComponents(firstInput.stack, recipe.result)) continue;  // Renamed back: no anvil output.
			final CachedRecipe other = rename ? earlier : recipe;
			// Combining without a rename stays separate: renaming in the same operation would cost more XP.
			if(namingCost(other.anvilInputName, other.anvilName) == 0) continue;
			final int cost = other.anvilCost - 1 + namingCost(earlier.anvilInputName, recipe.anvilName);
			return new CachedRecipe(recipe.menuClass, recipe.resultSlot,
					List.of(firstInput, other.ingredients.get(AnvilMenu.ADDITIONAL_SLOT)), recipe.result,
					recipe.selectionButton, recipe.anvilName, earlier.anvilInputName, cost, recipe.craftAll, recipe.dropOutput);
		}
		return null;
	}

	// Accessed by: MixinMultiPlayerGameModeCrafting
	@SuppressWarnings("unused") private final void checkIfCraftAction(AbstractContainerMenu menu, int slot, int button, ContainerInput action, boolean automated){
		if(automated) return;  // Automation repeats an approved recipe; it must never approve an accidental output.
		pendingCraft = null; pendingBulkRepeat = null; enchanting.cancel();
		if(menu == null || !willCraftItem(action)) return;
		final Layout layout = getLayout(menu);
		if(layout == null || slot != layout.resultSlot || !menu.getSlot(slot).hasItem()) return;

		final List<Ingredient> ingredients = IntStream.of(layout.inputSlots)
				.mapToObj(i -> new Ingredient(i, menu.getSlot(i).getItem().copy())).toList();
		final ItemStack result = menu.getSlot(layout.resultSlot).getItem();
		final String anvilName, anvilInputName;
		final int anvilCost;
		if(menu instanceof AnvilMenu anvil){
			anvilName = getCustomName(result);
			anvilInputName = getCustomName(menu.getSlot(AnvilMenu.INPUT_SLOT).getItem());
			anvilCost = anvil.getCost();
		}
		else{anvilName = anvilInputName = null; anvilCost = 0;}

		// Shift-click and Ctrl+Q craft all; Q and Ctrl+Q drop the output. Bulk replays the same take.
		final boolean craftAll = action == ContainerInput.QUICK_MOVE || (action == ContainerInput.THROW && button == 1);
		final CachedRecipe recipe = new CachedRecipe(menu.getClass(), layout.resultSlot, ingredients, result.copy(),
				getSelectionButton(menu), anvilName, anvilInputName, anvilCost, craftAll, action == ContainerInput.THROW);
		final CachedRecipe flattened = flattenAnvilRename(recipe);
		cacheRecipe(recipe);
		if(flattened != null) cacheRecipe(flattened);  // Most recent; replaces an earlier operation on the same inputs.
		Main.LOGGER.info("CraftRestock: Cached "+menu.getClass().getSimpleName()+" recipe");
	}

	private static final boolean isSameMenu(CachedRecipe recipe, AbstractContainerMenu menu){return recipe.menuClass == menu.getClass();}
	private static final boolean isCraftingGrid(Class<?> menuClass){
		return InventoryMenu.class.isAssignableFrom(menuClass) || CraftingMenu.class.isAssignableFrom(menuClass);
	}
	private static final boolean canAffordBulk(CachedRecipe recipe, Minecraft client){
		return recipe.anvilCost == 0 || client.player.getAbilities().instabuild
				|| client.player.experienceLevel >= recipe.anvilCost;
	}

	private static final List<Ingredient> getMissingIngredients(CachedRecipe recipe, AbstractContainerMenu menu){
		final List<Ingredient> missing = new ArrayList<>();
		for(Ingredient ingredient : recipe.ingredients){
			if(ingredient.slot < 0 || ingredient.slot >= menu.slots.size()) return null;
			final Slot slot = menu.getSlot(ingredient.slot);
			if(ingredient.stack.isEmpty()){
				if(slot.hasItem()) return null;
			}
			else if(!slot.hasItem()){
				if(!slot.mayPlace(ingredient.stack)) return null;
				missing.add(ingredient);
			}
			else if(!ItemStack.isSameItemSameComponents(ingredient.stack, slot.getItem())) return null;
		}
		return missing;
	}

	private static final class IngredientGroup{
		final ItemStack stack;
		final List<Integer> destinations = new ArrayList<>();
		IngredientGroup(ItemStack stack){this.stack = stack;}
	}
	private static final List<IngredientGroup> groupIngredients(List<Ingredient> missing){
		final List<IngredientGroup> groups = new ArrayList<>();
		for(Ingredient ingredient : missing){
			IngredientGroup matchingGroup = null;
			for(IngredientGroup group : groups){
				if(ItemStack.isSameItemSameComponents(group.stack, ingredient.stack)){matchingGroup = group; break;}
			}
			if(matchingGroup == null){matchingGroup = new IngredientGroup(ingredient.stack); groups.add(matchingGroup);}
			matchingGroup.destinations.add(ingredient.slot);
		}
		return groups;
	}

	// Main inventory and hotbar: where inputs come from and where quick-moved results go.
	private static final List<Slot> storageSlots(AbstractContainerMenu menu, Inventory inventory){
		return menu.slots.stream().filter(slot -> slot.container == inventory && slot.getContainerSlot() < Inventory.INVENTORY_SIZE).toList();
	}
	private static final int hotbarButton(Slot slot){
		return Inventory.isHotbarSlot(slot.getContainerSlot()) ? slot.getContainerSlot() : -1;
	}
	private static final List<Source> findSources(AbstractContainerMenu menu, Inventory inventory, ItemStack needed){
		return storageSlots(menu, inventory).stream()
				.filter(slot -> !slot.getItem().isEmpty() && ItemStack.isSameItemSameComponents(needed, slot.getItem()))
				.map(slot -> new Source(slot.index, slot.getItem().getCount(), hotbarButton(slot)))
				.sorted(Comparator.comparingInt((Source source)->source.count).reversed()).toList();
	}
	private static final boolean canRestock(CachedRecipe recipe, AbstractContainerMenu menu, Inventory inventory){
		final List<Ingredient> missing = getMissingIngredients(recipe, menu);
		if(missing == null) return false;
		for(IngredientGroup group : groupIngredients(missing)){
			if(findSources(menu, inventory, group.stack).stream().mapToInt(source -> source.count).sum()
					< group.destinations.size()) return false;
		}
		return true;
	}
	private static final boolean supportsQuickMoveToInputs(AbstractContainerMenu menu){
		return menu instanceof CraftingMenu || menu instanceof ItemCombinerMenu
				|| menu instanceof GrindstoneMenu || menu instanceof StonecutterMenu;
	}
	private static final QuickMove planQuickMove(AbstractContainerMenu menu, CachedRecipe recipe,
			Map<Integer, ItemStack> plannedInputs, ItemStack source, boolean apply){
		if(!supportsQuickMoveToInputs(menu)) return null;
		int remaining = source.getCount();
		if(source.isStackable()){
			for(Ingredient ingredient : recipe.ingredients){
				final ItemStack target = plannedInputs.get(ingredient.slot);
				if(target.isEmpty() || !ItemStack.isSameItemSameComponents(source, target)) continue;
				final int moved = Math.min(remaining, menu.getSlot(ingredient.slot).getMaxStackSize(target)-target.getCount());
				if(moved > 0){
					remaining -= moved;
					if(apply) target.grow(moved);
				}
				if(remaining == 0) return new QuickMove(/*destination=*/-1, 0);
			}
		}

		for(Ingredient ingredient : recipe.ingredients){
			final Slot slot = menu.getSlot(ingredient.slot);
			if(!plannedInputs.get(ingredient.slot).isEmpty() || !slot.mayPlace(source)) continue;
			final int moved = Math.min(remaining, slot.getMaxStackSize(source));
			if(apply){
				final ItemStack movedStack = source.copy();
				movedStack.setCount(moved);
				plannedInputs.put(ingredient.slot, movedStack);
			}
			return new QuickMove(ingredient.slot, remaining-moved);
		}
		return new QuickMove(/*destination=*/-1, remaining);
	}
	private static final OneClickMove findOneClickMove(AbstractContainerMenu menu, CachedRecipe recipe,
			Map<Integer, ItemStack> plannedInputs, ItemStack stack, List<Source> sources, int destination, int destinationsLeft){
		final int total = sources.stream().mapToInt(source -> source.count).sum();
		OneClickMove best = null;
		for(Source source : sources){
			if(source.count == 0) continue;
			if(source.hotbarButton >= 0 && total-source.count >= destinationsLeft-1
					&& (best == null || source.count <= best.consumed)){
				best = new OneClickMove(source, /*hotbarSwap=*/true, source.count);
			}

			final ItemStack sourceStack = stack.copy();
			sourceStack.setCount(source.count);
			final QuickMove quickMove = planQuickMove(menu, recipe, plannedInputs, sourceStack, /*apply=*/false);
			if(quickMove == null || quickMove.destination != destination) continue;
			final int consumed = source.count-quickMove.remaining;
			if(total-consumed >= destinationsLeft-1 && (best == null || consumed < best.consumed)){
				best = new OneClickMove(source, /*hotbarSwap=*/false, consumed);
			}
		}
		return best;
	}

	private static final ArrayDeque<InvAction> planRestock(AbstractContainerMenu menu, Inventory inventory,
			CachedRecipe recipe, List<Ingredient> missing){
		final ArrayDeque<InvAction> clicks = new ArrayDeque<>();
		final Map<Integer, ItemStack> plannedInputs = new HashMap<>();
		for(Ingredient ingredient : recipe.ingredients){
			plannedInputs.put(ingredient.slot, menu.getSlot(ingredient.slot).getItem().copy());
		}
		for(IngredientGroup group : groupIngredients(missing)){
			final List<Source> sources = findSources(menu, inventory, group.stack);
			final int required = group.destinations.size();
			if(sources.stream().mapToInt(source -> source.count).sum() < required){
				Main.LOGGER.info("CraftRestock: Unable to find enough of "+group.stack.getHoverName().getString());
				return null;
			}

			final ArrayDeque<Integer> destinations = new ArrayDeque<>(group.destinations);
			while(!destinations.isEmpty()){
				final int destination = destinations.getFirst();
				final OneClickMove oneClick = findOneClickMove(
						menu, recipe, plannedInputs, group.stack, sources, destination, destinations.size());
				if(oneClick != null){
					final Source source = oneClick.source;
					if(oneClick.hotbarSwap){
						clicks.add(new InvAction(destination, source.hotbarButton, ActionType.HOTBAR_SWAP));
						final ItemStack moved = group.stack.copy();
						moved.setCount(source.count);
						plannedInputs.put(destination, moved);
						source.count = 0;
					}
					else{
						clicks.add(new InvAction(source.slot, 0, ActionType.SHIFT_CLICK));
						final ItemStack sourceStack = group.stack.copy();
						sourceStack.setCount(source.count);
						source.count = planQuickMove(menu, recipe, plannedInputs, sourceStack, /*apply=*/true).remaining;
					}
					destinations.removeFirst();
					continue;
				}

				final Source source = sources.stream().filter(candidate -> candidate.count > 0)
						.max(Comparator.comparingInt(candidate -> candidate.count)).orElseThrow();
				final int assign = Math.min(source.count, destinations.size());
				final int pickedUp = destinations.size() > 1 && Math.ceilDiv(source.count, 2) == assign ? assign : source.count;
				InventoryTransferPlanner.pickupAmount(clicks, source.slot, source.count, pickedUp);
				if(destinations.size() == 1){
					clicks.add(new InvAction(destination, 0, ActionType.CLICK));
					final ItemStack moved = group.stack.copy();
					moved.setCount(source.count);
					plannedInputs.put(destination, moved);
					destinations.removeFirst();
					source.count = 0;
				}
				else{
					for(int i=0; i<assign; ++i){
						final int assignedDestination = destinations.removeFirst();
						clicks.add(new InvAction(assignedDestination, 1, ActionType.CLICK));
						final ItemStack moved = group.stack.copy();
						moved.setCount(1);
						plannedInputs.put(assignedDestination, moved);
					}
					source.count -= assign;
					if(pickedUp > assign) clicks.add(new InvAction(source.slot, 0, ActionType.CLICK));
				}
			}
		}
		return clicks;
	}

	private final boolean updateAnvilName(AnvilScreen screen, String name){
		final EditBox nameField = ((AccessorAnvilScreen)screen).getNameField();
		if(name.equals(nameField.getValue())) return false;
		nameField.setValue(name);
		nameField.moveCursorToStart(false);
		nameField.moveCursorToEnd(false);
		return true;
	}

	private static final boolean hasExpectedInputs(CachedRecipe recipe, AbstractContainerMenu menu){
		final List<Ingredient> missing = getMissingIngredients(recipe, menu);
		return missing != null && missing.isEmpty();
	}

	private final void finishRestock(Minecraft client, AbstractContainerMenu expectedMenu, CachedRecipe recipe,
			boolean craftAfter, boolean bulk, boolean restocked){
		if(client.player == null || client.gameMode == null || !(screen(client) instanceof AbstractContainerScreen<?> handledScreen)) return;
		final AbstractContainerMenu menu = handledScreen.getMenu();
		if(menu != expectedMenu || !menu.getCarried().isEmpty() || !hasExpectedInputs(recipe, menu)) return;

		boolean changedSelection = false;
		if(recipe.selectionButton >= 0 && getSelectionButton(menu) != recipe.selectionButton
				&& menu.clickMenuButton(client.player, recipe.selectionButton)){
			client.gameMode.handleInventoryButtonClick(menu.containerId, recipe.selectionButton);
			changedSelection = true;
		}

		boolean changedAnvilName = false;
		if(!Objects.equals(recipe.anvilName, recipe.anvilInputName) && handledScreen instanceof AnvilScreen anvilScreen){
			changedAnvilName = updateAnvilName(anvilScreen, recipe.anvilName == null ? "" : recipe.anvilName);  // Blank removes the name.
		}

		if(craftAfter) pendingCraft = new PendingCraft(recipe, menu.containerId, menu.getStateId(),
				restocked || changedSelection || changedAnvilName, bulk, /*recipeBookEntry=*/null, /*placedCount=*/0);
	}

	// Fills matching stacks, then empty slots, as quick-move and Inventory.add do. Returns how many did not fit.
	private static final int insert(List<Slot> storage, ItemStack[] contents, ItemStack type, int count){
		for(int pass=0; pass<2 && count>0; ++pass){
			for(int i=0; i<contents.length && count>0; ++i){
				if(pass == 0 ? contents[i].isEmpty() || !ItemStack.isSameItemSameComponents(contents[i], type) : !contents[i].isEmpty()) continue;
				if(pass == 1) contents[i] = type.copyWithCount(0);
				final int moved = Math.max(0, Math.min(count, storage.get(i).getMaxStackSize(type)-contents[i].getCount()));
				contents[i].grow(moved);
				count -= moved;
			}
		}
		return count;
	}
	private static final boolean fitsInInventory(List<Slot> storage, ItemStack[] contents, List<Amount> outputs){
		final ItemStack[] after = Arrays.stream(contents).map(ItemStack::copy).toArray(ItemStack[]::new);
		return outputs.stream().allMatch(output -> output.type.isEmpty() || insert(storage, after, output.type, output.count) <= 0);
	}
	// Vanilla drops craft-all output that does not fit. Crafting remainders, and inputs left in the grid, also come back.
	private static final boolean fitsAfterCraftAll(List<Slot> storage, ItemStack[] contents, ItemStack result, List<ItemStack> grid){
		final int crafts = grid.stream().mapToInt(ItemStack::getCount).min().orElse(0);
		final List<Amount> outputs = new ArrayList<>(List.of(new Amount(result, result.getCount()*crafts)));
		for(ItemStack input : grid){
			final ItemStack remainder = craftingRemainder(input);
			outputs.add(new Amount(remainder, remainder.getCount()*crafts));
			outputs.add(new Amount(input, input.getCount()-crafts));
		}
		return fitsInInventory(storage, contents, outputs);
	}
	private static final List<ItemStack> gridStacks(AbstractContainerMenu menu){
		return IntStream.of(getLayout(menu).inputSlots).mapToObj(slot -> menu.getSlot(slot).getItem()).filter(stack -> !stack.isEmpty()).toList();
	}
	private static final boolean craftAllFits(AbstractContainerMenu menu, Inventory inventory, ItemStack result){
		final List<Slot> storage = storageSlots(menu, inventory);
		return fitsAfterCraftAll(storage, storage.stream().map(Slot::getItem).toArray(ItemStack[]::new), result, gridStacks(menu));
	}
	// As StackedItemContents.accountSimpleStack, which the server uses to place recipes: plain items only.
	private static final StackedContents<Holder<Item>> stackedContents(List<ItemStack> stacks){
		final StackedContents<Holder<Item>> contents = new StackedContents<>();
		for(ItemStack stack : stacks) if(!stack.isEmpty() && Inventory.isUsableForCrafting(stack)){
			contents.account(stack.getItem().builtInRegistryHolder(), Math.min(stack.getMaxStackSize(), stack.getCount()));
		}
		return contents;
	}
	private static final boolean matchesRecipe(List<? extends StackedContents.IngredientInfo<Holder<Item>>> requirements, List<ItemStack> grid){
		return grid.size() == requirements.size() && stackedContents(grid).tryPick(requirements, 1, null);
	}
	private static final boolean fitsGrid(RecipeDisplay display, int size){
		return display instanceof ShapedCraftingRecipeDisplay shaped ? shaped.width() <= size && shaped.height() <= size
				: display instanceof ShapelessCraftingRecipeDisplay shapeless && shapeless.ingredients().size() <= size*size;
	}
	// The client recipe book holds the unlocked recipes; one that makes the same result from these inputs can place them.
	private static final RecipeDisplayEntry findRecipeBookEntry(Minecraft client, AbstractContainerMenu menu, CachedRecipe recipe){
		final List<ItemStack> inputs = recipe.ingredients.stream().map(Ingredient::stack).filter(stack -> !stack.isEmpty()).toList();
		final int gridSize = menu instanceof InventoryMenu ? 2 : 3;
		final ContextMap context = SlotDisplayContext.fromLevel(client.level);
		return client.player.getRecipeBook().getCollections().stream().flatMap(collection -> collection.getRecipes().stream())
				.filter(entry -> entry.craftingRequirements().filter(requirements -> requirements.size() == inputs.size()
						&& fitsGrid(entry.display(), gridSize)
						&& entry.resultItems(context).stream().anyMatch(result -> ItemStack.matches(result, recipe.result))
						&& matchesRecipe(requirements, inputs)).isPresent())
				.findFirst().orElse(null);
	}
	// Mirrors ServerPlaceRecipe: return the grid to the inventory, then fill each input with the same count from the first
	// matching inventory slots. The server may pick other item variants, but not other counts. Null if it would place nothing.
	private static final Placement predictPlacement(AbstractContainerMenu menu, Inventory inventory, RecipeDisplayEntry entry, boolean useMaxItems){
		final List<? extends StackedContents.IngredientInfo<Holder<Item>>> requirements = entry.craftingRequirements().orElseThrow();
		final List<Slot> storage = storageSlots(menu, inventory).stream().sorted(Comparator.comparingInt(Slot::getContainerSlot)).toList();
		final ItemStack[] contents = storage.stream().map(slot -> slot.getItem().copy()).toArray(ItemStack[]::new);
		final List<ItemStack> grid = gridStacks(menu);
		final StackedContents<Holder<Item>> available = stackedContents(Arrays.asList(contents));
		for(ItemStack stack : grid) if(Inventory.isUsableForCrafting(stack)){
			available.account(stack.getItem().builtInRegistryHolder(), Math.min(stack.getMaxStackSize(), stack.getCount()));
		}
		final int biggest = available.tryPickAll(requirements, Integer.MAX_VALUE, null);
		if(biggest == 0) return null;  // The server would clear the grid.
		final boolean placed = matchesRecipe(requirements, grid);
		if(placed && grid.stream().anyMatch(stack -> Math.min(biggest, stack.getMaxStackSize()) < stack.getCount()+1)){
			return new Placement(storage, contents, grid, /*changesGrid=*/false);
		}
		final int requested = useMaxItems ? biggest : placed ? grid.stream().mapToInt(ItemStack::getCount).min().orElse(0)+1 : 1;
		final List<Holder<Item>> items = new ArrayList<>();
		if(!available.tryPick(requirements, requested, items::add)) return null;
		final int amount = items.stream().mapToInt(item -> item.value().getDefaultMaxStackSize()).reduce(requested, Math::min);
		if(amount != requested){
			items.clear();
			if(!available.tryPick(requirements, amount, items::add)) return null;
		}
		for(ItemStack stack : grid) if(insert(storage, contents, stack, stack.getCount()) > 0) return null;  // The server refuses to clear it.
		final List<ItemStack> placedGrid = new ArrayList<>();
		for(Holder<Item> item : items){
			ItemStack target = ItemStack.EMPTY;
			int left = amount;
			for(int i=0; i<contents.length && left>0; ++i){
				final ItemStack stack = contents[i];
				if(stack.isEmpty() || !stack.is(item) || !Inventory.isUsableForCrafting(stack)
						|| (!target.isEmpty() && !ItemStack.isSameItemSameComponents(target, stack))) continue;
				final int taken = Math.min(left, stack.getCount());
				if(target.isEmpty()) target = stack.copyWithCount(0);
				target.grow(taken);
				stack.shrink(taken);
				left -= taken;
			}
			if(left > 0) return null;  // The server would leave that input short.
			placedGrid.add(target);
		}
		return new Placement(storage, contents, placedGrid, /*changesGrid=*/true);
	}
	// As many as the inputs and stack sizes allow, like a recipe book shift-click.
	private static final int maxCrafts(AbstractContainerMenu menu, Inventory inventory, CachedRecipe recipe){
		int crafts = Integer.MAX_VALUE;
		for(IngredientGroup group : groupIngredients(recipe.ingredients.stream().filter(ingredient -> !ingredient.stack.isEmpty()).toList())){
			int available = findSources(menu, inventory, group.stack).stream().mapToInt(source -> source.count).sum();
			for(int slot : group.destinations){
				available += menu.getSlot(slot).getItem().getCount();
				crafts = Math.min(crafts, menu.getSlot(slot).getMaxStackSize(group.stack));
			}
			crafts = Math.min(crafts, available/group.destinations.size());
		}
		return crafts;
	}
	// Tops every input up to `crafts`, from the largest or the smallest stacks first, if all craft-all makes then fits.
	private static final List<Transfer> allocateCraftAll(AbstractContainerMenu menu, Inventory inventory, CachedRecipe recipe,
			int crafts, boolean smallestFirst){
		final List<Slot> storage = storageSlots(menu, inventory);
		final ItemStack[] contents = storage.stream().map(slot -> slot.getItem().copy()).toArray(ItemStack[]::new);
		final List<ItemStack> grid = new ArrayList<>();
		final List<Transfer> transfers = new ArrayList<>();
		for(Ingredient ingredient : recipe.ingredients){
			if(ingredient.stack.isEmpty()) continue;
			final Slot gridSlot = menu.getSlot(ingredient.slot);
			final int maxStackSize = gridSlot.getMaxStackSize(ingredient.stack);
			if(crafts > maxStackSize) return null;
			int count = gridSlot.getItem().getCount();
			final List<Integer> sources = IntStream.range(0, contents.length).filter(s -> !contents[s].isEmpty()
					&& contents[s].getCount() <= maxStackSize && ItemStack.isSameItemSameComponents(contents[s], ingredient.stack))
					.boxed().sorted(Comparator.comparingInt(s -> smallestFirst ? contents[s].getCount() : -contents[s].getCount())).toList();
			for(int source : sources){
				if(count >= crafts) break;
				final int amount = Math.min(crafts-count, contents[source].getCount());
				final Slot slot = storage.get(source);
				transfers.add(new Transfer(slot.index, ingredient.slot, contents[source].getCount(), count, maxStackSize, amount,
						hotbarButton(slot)));
				contents[source].shrink(amount);
				count += amount;
			}
			if(count < crafts) return null;
			grid.add(ingredient.stack.copyWithCount(count));
		}
		return fitsAfterCraftAll(storage, contents, recipe.keptResult(), grid) ? transfers : null;
	}
	// Whole stacks take the fewest clicks; draining the smallest stacks first frees the most slots.
	private static final ArrayDeque<InvAction> planCraftAll(AbstractContainerMenu menu, Inventory inventory, CachedRecipe recipe, int crafts){
		return Stream.of(false, true).map(smallestFirst -> allocateCraftAll(menu, inventory, recipe, crafts, smallestFirst))
				.filter(Objects::nonNull).map(transfers -> {
					final ArrayDeque<InvAction> clicks = new ArrayDeque<>();
					for(Transfer transfer : transfers) InventoryTransferPlanner.transferAmount(clicks, transfer.source, transfer.destination,
							transfer.sourceCount, transfer.destinationCount, transfer.maxStackSize, transfer.amount, transfer.hotbarButton,
							/*destinationHotbarButton=*/-1, List.of());
					return clicks;
				}).min(Comparator.comparingInt(ArrayDeque::size)).orElse(null);
	}
	// The server fills a recipe book placement with any item each ingredient accepts (birch planks for oak): the book is
	// only used while every such item at hand is one the recording used.
	private static final boolean hasOnlyRecordedVariants(AbstractContainerMenu menu, Inventory inventory, RecipeDisplayEntry entry, CachedRecipe recipe){
		final List<? extends StackedContents.IngredientInfo<Holder<Item>>> requirements = entry.craftingRequirements().orElseThrow();
		return Stream.concat(storageSlots(menu, inventory).stream().map(Slot::getItem), gridStacks(menu).stream())
				.filter(stack -> !stack.isEmpty() && requirements.stream().anyMatch(requirement -> requirement.acceptsItem(stack.getItem().builtInRegistryHolder())))
				.allMatch(stack -> recipe.ingredients.stream().anyMatch(ingredient -> ingredient.stack.is(stack.getItem())));
	}
	// Fills the grid as the recording did: a craft-all take gets as many sets as the inputs allow, any other take one set.
	// Prefers one recipe book packet over clicks. Null if impossible, or if crafting (or, for craft-all, ever) would overflow
	// the inventory: a smaller craft-all is not worth the extra clicks.
	private static final GridFill planGridFill(Minecraft client, AbstractContainerMenu menu, CachedRecipe recipe, boolean craft){
		final Inventory inventory = client.player.getInventory();
		final RecipeDisplayEntry entry = findRecipeBookEntry(client, menu, recipe);
		if(entry != null && hasOnlyRecordedVariants(menu, inventory, entry, recipe)){
			final List<ItemStack> grid = gridStacks(menu);
			if(!recipe.craftAll && matchesRecipe(entry.craftingRequirements().orElseThrow(), grid)){
				// Shift-clicking the result crafts until the smallest input runs out.
				if(craft && (grid.stream().mapToInt(ItemStack::getCount).min().orElse(0) != 1
						|| !craftAllFits(menu, inventory, recipe.keptResult()))) return null;
				return new GridFill(entry, /*place=*/false, /*useMaxItems=*/false, /*placedCount=*/0, null);
			}
			final Placement placement = predictPlacement(menu, inventory, entry, recipe.craftAll);
			if(placement == null || ((craft || recipe.craftAll)
					&& !fitsAfterCraftAll(placement.storage, placement.contents, recipe.keptResult(), placement.grid))) return null;
			return new GridFill(entry, placement.changesGrid, recipe.craftAll, placement.changesGrid ? placement.grid.get(0).getCount() : 0, null);
		}
		final List<Ingredient> missing = getMissingIngredients(recipe, menu);
		if(missing == null) return null;
		if(recipe.craftAll || craft){
			final int crafts = recipe.craftAll ? maxCrafts(menu, inventory, recipe) : 1;
			if(crafts == 0 || (!recipe.craftAll && missing.isEmpty()
					&& gridStacks(menu).stream().mapToInt(ItemStack::getCount).min().orElse(0) > 1)) return null;  // Would craft more than one.
			final ArrayDeque<InvAction> clicks = planCraftAll(menu, inventory, recipe, crafts);
			return clicks == null ? null : new GridFill(null, false, false, 0, clicks);
		}
		final ArrayDeque<InvAction> clicks = missing.isEmpty() ? new ArrayDeque<>() : planRestock(menu, inventory, recipe, missing);
		return clicks == null ? null : new GridFill(null, false, false, 0, clicks);
	}
	private static final boolean isSafeAnvilMove(AbstractContainerMenu menu, CachedRecipe recipe, Inventory inventory, InvAction click){
		if(getMissingIngredients(recipe, menu) == null) return false;
		final ItemStack carried = menu.getCarried();
		if(click.action() == ActionType.HOTBAR_SWAP){
			return carried.isEmpty() && recipe.ingredients.stream().anyMatch(ingredient -> ingredient.slot == click.slot()
					&& !menu.getSlot(click.slot()).hasItem()
					&& ItemStack.isSameItemSameComponents(ingredient.stack, inventory.getItem(click.button())));
		}
		if(click.action() == ActionType.SHIFT_CLICK){
			if(!carried.isEmpty()) return false;
			final ItemStack source = menu.getSlot(click.slot()).getItem();
			final Map<Integer, ItemStack> inputs = recipe.ingredients.stream()
					.collect(Collectors.toMap(Ingredient::slot, ingredient -> menu.getSlot(ingredient.slot).getItem().copy(), (_, later) -> later));
			final QuickMove move = planQuickMove(menu, recipe, inputs, source, /*apply=*/false);
			return move != null && recipe.ingredients.stream().anyMatch(ingredient -> ingredient.slot == move.destination
					&& ItemStack.isSameItemSameComponents(ingredient.stack, source));
		}
		if(click.action() != ActionType.CLICK) return false;
		if(click.slot() < recipe.resultSlot) return !carried.isEmpty() && recipe.ingredients.stream().anyMatch(
				ingredient -> ingredient.slot == click.slot() && !menu.getSlot(click.slot()).hasItem()
				&& ItemStack.isSameItemSameComponents(ingredient.stack, carried));
		final ItemStack source = menu.getSlot(click.slot()).getItem();
		return carried.isEmpty() ? recipe.ingredients.stream().anyMatch(ingredient -> !menu.getSlot(ingredient.slot).hasItem()
				&& ItemStack.isSameItemSameComponents(ingredient.stack, source))
				: source.isEmpty() || ItemStack.isSameItemSameComponents(carried, source);
	}

	private final void restock(Minecraft client, AbstractContainerScreen<?> handledScreen, CachedRecipe recipe,
			boolean craftAfter, boolean bulk){
		final AbstractContainerMenu menu = handledScreen.getMenu();
		if(!isSameMenu(recipe, menu) || !menu.getCarried().isEmpty()) return;

		final ArrayDeque<InvAction> clicks;
		if(isCraftingGrid(menu.getClass())){
			final GridFill fill = planGridFill(client, menu, recipe, /*craft=*/craftAfter);
			if(fill == null){Main.LOGGER.info("CraftRestock: Missing inputs, or the output would not fit"); return;}
			if(fill.entry != null){
				if(fill.place) client.gameMode.handlePlaceRecipe(menu.containerId, fill.entry.id(), fill.useMaxItems);
				if(craftAfter) pendingCraft = new PendingCraft(recipe, menu.containerId, menu.getStateId(),
						/*requiresServerConfirmation=*/fill.place, bulk, fill.entry, fill.placedCount);
				return;
			}
			clicks = fill.clicks;
		}
		else{
			final List<Ingredient> missing = getMissingIngredients(recipe, menu);
			if(missing == null){Main.LOGGER.info("CraftRestock: Current inputs conflict with cached recipe"); return;}
			if(missing.isEmpty()){finishRestock(client, menu, recipe, craftAfter, bulk, /*restocked=*/false); return;}
			clicks = planRestock(menu, client.player.getInventory(), recipe, missing);
			if(clicks == null) return;
		}
		if(clicks.isEmpty()){finishRestock(client, menu, recipe, craftAfter, bulk, /*restocked=*/false); return;}
		final boolean[] cancelled = {false};
		ClickUtils.executeClicks(/*canProceed=*/click->{
			if(client.player != null && client.player.containerMenu == menu && screen(client) == handledScreen
					&& (!(menu instanceof AnvilMenu) || isSafeAnvilMove(menu, recipe, client.player.getInventory(), click))) return true;
			cancelled[0] = true;
			clicks.clear();
			return false;
		}, ()->{
			if(!cancelled[0]) client.execute(()->finishRestock(client, menu, recipe, craftAfter, bulk, /*restocked=*/true));
		}, clicks);
	}

	private final CachedRecipe selectRecipe(Minecraft client, AbstractContainerMenu menu, boolean bulk){
		final ArrayDeque<CachedRecipe> history = recipeHistories.get(menu.getClass());
		if(history == null || history.isEmpty()) return null;
		if(!Configs.Hotkeys.CRAFT_RESTOCK_SMART.getBooleanValue()) return history.getFirst();
		final boolean craftingGrid = isCraftingGrid(menu.getClass());
		return history.stream().filter(recipe -> craftingGrid ? planGridFill(client, menu, recipe, bulk) != null
				: canRestock(recipe, menu, client.player.getInventory())).findFirst().orElse(null);
	}

	public final void restockInputSlots(){
		final Minecraft client = Minecraft.getInstance();
		if(client.player == null || client.gameMode == null || ClickUtils.hasOngoingClicks()) return;
		if(!(screen(client) instanceof AbstractContainerScreen<?> handledScreen)) return;
		final AbstractContainerMenu menu = handledScreen.getMenu();
		if(!menu.getCarried().isEmpty()) return;
		if(menu instanceof EnchantmentMenu enchantmentMenu){
			pendingCraft = null; pendingBulkRepeat = null;
			enchanting.start(client, enchantmentMenu, Configs.Hotkeys.CRAFT_BULK_MODIFIER.getKeybind().isKeybindHeld());
			return;
		}
		if(pendingCraft != null || pendingBulkRepeat != null) return;
		final boolean bulk = Configs.Hotkeys.CRAFT_BULK_MODIFIER.getKeybind().isKeybindHeld();
		final CachedRecipe recipe = selectRecipe(client, menu, bulk);
		if(recipe == null) return;
		if(bulk && !canAffordBulk(recipe, client)) return;
		restock(client, handledScreen, recipe, /*craftAfter=*/bulk, bulk);
	}

	private static final boolean isExpectedResult(PendingCraft craft, ItemStack result){
		return !result.isEmpty() && ItemStack.isSameItemSameComponents(craft.recipe.result, result);
	}

	private final void confirmBulkRepeat(int containerId, int stateId, int slot, ItemStack stack){
		final PendingBulkRepeat repeat = pendingBulkRepeat;
		if(repeat == null || !repeat.clickSent || repeat.containerId != containerId || repeat.initialStateId == stateId) return;
		// The server always sends the crafting result once the grid changes, even if the client predicted it.
		if(repeat.inputChanged(slot, stack) || (isCraftingGrid(repeat.recipe.menuClass)
				&& slot == repeat.recipe.resultSlot && stack.isEmpty())) repeat.serverConfirmed = true;
	}
	// Accessed by: MixinClientPacketListenerCrafting
	@SuppressWarnings("unused") private final void onServerSlotUpdate(int containerId, int stateId, int slot, ItemStack result){
		enchanting.onSlotUpdate(containerId, slot, result);
		final PendingCraft craft = pendingCraft;
		if(craft != null && craft.requiresServerConfirmation && craft.containerId == containerId
				&& craft.initialStateId != stateId && craft.recipe.resultSlot == slot
				&& isExpectedResult(craft, result)) craft.serverConfirmed = true;
		confirmBulkRepeat(containerId, stateId, slot, result);
	}

	// Accessed by: MixinClientPacketListenerCrafting
	@SuppressWarnings("unused") private final void onServerContainerContent(){
		final Minecraft client = Minecraft.getInstance();
		final PendingCraft craft = pendingCraft;
		if(client.player == null) return;
		final AbstractContainerMenu menu = client.player.containerMenu;
		if(menu instanceof EnchantmentMenu) enchanting.onSlotUpdate(menu.containerId, 0, menu.getSlot(0).getItem());
		if(craft != null && craft.requiresServerConfirmation && craft.recipe.menuClass == menu.getClass()
				&& craft.containerId == menu.containerId && craft.initialStateId != menu.getStateId()
				&& craft.recipe.resultSlot < menu.slots.size()
				&& isExpectedResult(craft, menu.getSlot(craft.recipe.resultSlot).getItem())) craft.serverConfirmed = true;
		final PendingBulkRepeat repeat = pendingBulkRepeat;
		if(repeat != null && repeat.clickSent && repeat.recipe.menuClass == menu.getClass()
				&& repeat.containerId == menu.containerId
				&& repeat.initialStateId != menu.getStateId() && repeat.inputChanged(menu)) repeat.serverConfirmed = true;
	}

	private static final boolean hasPlacedInputs(PendingCraft craft, AbstractContainerMenu menu){
		if(craft.recipeBookEntry == null) return hasExpectedInputs(craft.recipe, menu);
		// The server picks the item variants and layout; only the count per slot is known.
		final List<ItemStack> grid = gridStacks(menu);
		return matchesRecipe(craft.recipeBookEntry.craftingRequirements().orElseThrow(), grid)
				&& (craft.placedCount == 0 || grid.stream().allMatch(stack -> stack.getCount() == craft.placedCount));
	}

	private final void craftWhenReady(Minecraft client){
		final PendingCraft craft = pendingCraft;
		if(craft == null || ClickUtils.hasOngoingClicks()) return;
		if(client.player == null || !(screen(client) instanceof AbstractContainerScreen<?> handledScreen)){
			pendingCraft = null; return;
		}
		final AbstractContainerMenu menu = handledScreen.getMenu();
		if(craft.recipe.menuClass != menu.getClass() || craft.containerId != menu.containerId
				|| craft.recipe.resultSlot >= menu.slots.size()){
			pendingCraft = null; return;
		}
		final ItemStack result = menu.getSlot(craft.recipe.resultSlot).getItem();
		if((craft.requiresServerConfirmation && !craft.serverConfirmed) || !isExpectedResult(craft, result)
				|| !menu.getCarried().isEmpty() || !hasPlacedInputs(craft, menu)) return;
		final boolean craftingGrid = isCraftingGrid(menu.getClass());
		if(craftingGrid && !craftAllFits(menu, client.player.getInventory(), craft.recipe.keptResult())){
			// The server syncs a recipe book placement's grid before the inventory slots it drained.
			if(++craft.fitWaitTicks < 20) return;
			pendingCraft = null;
			Main.LOGGER.info("CraftRestock: Output would not fit in inventory");
			return;
		}

		pendingCraft = null;
		// A craft-one recipe makes one per keypress.
		if(craft.bulk && (!craftingGrid || craft.recipe.craftAll)) pendingBulkRepeat = new PendingBulkRepeat(craft.recipe, menu);
		final InvAction take = craftingGrid && craft.recipe.dropOutput
				? new InvAction(craft.recipe.resultSlot, craft.recipe.craftAll ? 1 : 0, ActionType.THROW)
				: new InvAction(craft.recipe.resultSlot, 0, ActionType.SHIFT_CLICK);
		final ArrayDeque<InvAction> clicks = new ArrayDeque<>(List.of(take));
		ClickUtils.executeClicks(/*canProceed=*/_->{
			if(client.player == null || client.player.containerMenu != menu || screen(client) != handledScreen
					|| !menu.getCarried().isEmpty() || !hasPlacedInputs(craft, menu)
					|| !isExpectedResult(craft, menu.getSlot(craft.recipe.resultSlot).getItem()) || !canAffordBulk(craft.recipe, client)
					|| (craftingGrid && !craftAllFits(menu, client.player.getInventory(), craft.recipe.keptResult()))){
				pendingBulkRepeat = null;
				clicks.clear();
				return false;
			}
			if(pendingBulkRepeat != null) pendingBulkRepeat.clickSent = true;
			return true;
		}, ()->{}, clicks);
	}

	private final void repeatBulkWhenReady(Minecraft client){
		final PendingBulkRepeat repeat = pendingBulkRepeat;
		if(repeat == null) return;
		// Checked before the confirmation: a repeat whose screen closed must not wait for a later container with the same ID.
		if(client.player == null || !(screen(client) instanceof AbstractContainerScreen<?> handledScreen)){
			pendingBulkRepeat = null; return;
		}
		final AbstractContainerMenu menu = handledScreen.getMenu();
		if(repeat.recipe.menuClass != menu.getClass() || repeat.containerId != menu.containerId){
			pendingBulkRepeat = null; return;
		}
		if(!repeat.serverConfirmed || ClickUtils.hasOngoingClicks()) return;
		if(!canAffordBulk(repeat.recipe, client)){pendingBulkRepeat = null; return;}
		if(menu instanceof AnvilMenu && (!menu.getCarried().isEmpty() || !repeat.allConsumedInputsChanged(menu))) return;
		if(isCraftingGrid(menu.getClass()) && (!menu.getCarried().isEmpty() || !repeat.craftAllConsumed(menu))) return;

		pendingBulkRepeat = null;
		restock(client, handledScreen, repeat.recipe, /*craftAfter=*/true, /*bulk=*/true);
	}

	@Override public final void onTickEnd(Minecraft client){
		enchanting.tick(client);
		craftWhenReady(client);
		repeatBulkWhenReady(client);
	}

	// Accessed by: MixinMultiPlayerGameModeCrafting
	@SuppressWarnings("unused") private void onEnchantButton(int containerId, int button){enchanting.onButton(containerId, button);}

	// The server skips slots the client predicted correctly, but always syncs a changed anvil cost (after any slot fixes).
	// Cost reaching the recipe's level means the server computed the result; cost returning to 0 means it processed the take.
	private final void confirmAnvilCost(int containerId){
		final Minecraft client = Minecraft.getInstance();
		if(client.player == null || !(client.player.containerMenu instanceof AnvilMenu anvil) || anvil.containerId != containerId) return;
		final PendingCraft craft = pendingCraft;
		if(craft != null && craft.requiresServerConfirmation && craft.containerId == containerId
				&& anvil.getCost() == craft.recipe.anvilCost
				&& isExpectedResult(craft, anvil.getSlot(craft.recipe.resultSlot).getItem())) craft.serverConfirmed = true;
		final PendingBulkRepeat repeat = pendingBulkRepeat;
		if(repeat != null && repeat.clickSent && repeat.containerId == containerId && anvil.getCost() == 0) repeat.serverConfirmed = true;
	}

	// Accessed by: MixinClientPacketListenerCrafting
	@SuppressWarnings("unused") private void onContainerData(int containerId, int id){
		enchanting.onData(containerId, id);
		confirmAnvilCost(containerId);
	}
}