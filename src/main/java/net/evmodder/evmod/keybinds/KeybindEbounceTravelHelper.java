package net.evmodder.evmod.keybinds;

import static net.evmodder.evmod.compat.MinecraftCompat.screen;
import static net.evmodder.evmod.compat.MinecraftCompat.sendOverlay;
import static net.evmodder.evmod.compat.MinecraftCompat.sendSystem;
import static net.evmodder.evmod.compat.MinecraftCompat.selectSlot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Queue;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.Main;
import net.evmodder.evmod.mixin.AccessorLocalPlayer;
import net.evmodder.evmod.apis.ClickUtils;
import net.evmodder.evmod.apis.ClickUtils.ActionType;
import net.evmodder.evmod.apis.ClickUtils.InvAction;
import net.evmodder.evmod.apis.PlayerUnload;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CartographyTableBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.inventory.InventoryMenu;

public final class KeybindEbounceTravelHelper{
	private boolean isEnabled;
	private boolean glideDetected;
	private int targetY, stableTicks, nonFlyingTicks, mismatchY, mismatchTicks;
	private double travelX, travelZ, lockHeadingX, lockHeadingZ, cruiseSpeed;
	private Minecraft client;
	private final KeybindEjectJunk ejectJunk;
	private boolean inventoryFullWarned;

	private boolean hasRightClickFunction(Block block) {
		return block instanceof CraftingTableBlock
				|| block instanceof AnvilBlock
				|| block instanceof LoomBlock
				|| block instanceof CartographyTableBlock
				|| block instanceof GrindstoneBlock
				|| block instanceof StonecutterBlock
				|| block instanceof ButtonBlock
				|| block instanceof BasePressurePlateBlock
				|| block instanceof BaseEntityBlock
				|| block instanceof BedBlock
				|| block instanceof FenceGateBlock
				|| block instanceof DoorBlock
				|| block instanceof NoteBlock
				|| block instanceof TrapDoorBlock;
	}

	private Direction getPlaceSide(BlockPos blockPos) {
		Vec3 lookVec = Vec3.atCenterOf(blockPos).subtract(client.player.getEyePosition());
		double bestRelevancy = -Double.MAX_VALUE;
		Direction bestSide = null;

		for(Direction side : Direction.values()){
			BlockPos neighbor = blockPos.relative(side);
			BlockState state = client.level.getBlockState(neighbor);

			// Check if neighbour isn't empty
			if(state.isAir() || (!client.player.isShiftKeyDown() && hasRightClickFunction(state.getBlock()))) continue;

			// Check if neighbour is a fluid
			if(!state.getFluidState().isEmpty()) continue;

			double relevancy = side.getAxis().choose(lookVec.x(), lookVec.y(), lookVec.z()) * side.getAxisDirection().getStep();
			if(relevancy > bestRelevancy){
				bestRelevancy = relevancy;
				bestSide = side;
			}
		}

		return bestSide;
	}

	private boolean placeBlock(BlockPos bp, InteractionHand hand){
		Vec3 hitPos = Vec3.atCenterOf(bp);

		Direction side = getPlaceSide(bp);
		if(side == null) return false;
		BlockPos neighbour = bp.relative(side);
		hitPos = hitPos.add(side.getStepX() * 0.5, side.getStepY() * 0.5, side.getStepZ() * 0.5);
		BlockHitResult bhr = new BlockHitResult(hitPos, side.getOpposite(), neighbour, false);

		InteractionResult result = client.gameMode.useItemOn(client.player, hand, bhr);
		if(!result.consumesAction()) return false;

		return true;
	}

	private boolean canPlaceBlock(BlockPos blockPos){
		if (blockPos == null) return false;

		// Check y level
		if(!Level.isInSpawnableBounds(blockPos)) return false;

		// Check if current block is replaceable
		if (!client.level.getBlockState(blockPos).canBeReplaced()) return false;

		// Check if intersects entities
		return /*!checkEntities || */client.level.isUnobstructed(Blocks.NETHERRACK.defaultBlockState(), blockPos, CollisionContext.empty());
	}

	private boolean selectBlocksInHotbar(String path){
		if(client.player.getMainHandItem().getItem() instanceof BlockItem) return false;
		int i=0;
		for(; i<9; ++i){
			Item item = client.player.getInventory().getItem(i).getItem();
			if(client.player.getInventory().getSelectedSlot() == i || item instanceof BlockItem == false) continue;
			if(path == null || BuiltInRegistries.ITEM.getKey(item).getPath().equals(path)) break;
		}
		if(i == 9){
			sendOverlay(client.player, Component.literal("(!) No blocks in hotbar"));
			return false;
		}
		selectSlot(client.player.getInventory(), i);
		client.getConnection().send(new ServerboundSetCarriedItemPacket(i));
		sendOverlay(client.player, Component.literal("Selected hotbar blocks"));
//		Main.LOGGER.info("Selected hotbar blocks");
		return true;
	}

	private final double aheadDist = 0.9, placeRange=2;
	private boolean fillHighwayHole(String useBlock, double headingX, double headingZ){
		boolean holdingBlock = true;
		Item mainHandItem = client.player.getMainHandItem().getItem();
		Item offHandItem = client.player.getOffhandItem().getItem();
		InteractionHand hand = (mainHandItem == null || mainHandItem instanceof BlockItem == false) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
		if(hand == InteractionHand.OFF_HAND && (offHandItem == null || offHandItem instanceof BlockItem == false)) holdingBlock = false;
		//param: Class<? extends Block> useBlock
//		Block block = ((BlockItem)client.player.getStackInHand(hand).getItem()).getBlock();
//		if(!useBlock.isInstance(block)) return false;

		Vec3 vec = client.player.position().add(client.player.getDeltaMovement()).add(0, -0.75, 0);

		Vec3 pos = client.player.position();
		if(aheadDist != 0 && !client.level.getBlockState(client.player.blockPosition().below())
				.getCollisionShape(client.level, client.player.blockPosition()).isEmpty()) {
			pos = pos.add(headingX*aheadDist, 0, headingZ*aheadDist);
		}
		BlockPos.MutableBlockPos bp = new BlockPos.MutableBlockPos();
		bp.set(pos.x, vec.y, pos.z);
		if(client.options.keyShift.isDown() && !client.options.keyJump.isDown() && client.player.getY() + vec.y > -1){
			bp.setY(bp.getY() - 1);
		}
		if(bp.getY() >= client.player.blockPosition().getY()){
			bp.setY(client.player.blockPosition().getY() - 1);
		}
		BlockPos targetBlock = bp.immutable();

		if(getPlaceSide(bp) == null){
			pos = client.player.position();
			pos = pos.add(0, -0.98f, 0);
			pos.add(client.player.getDeltaMovement());

			ArrayList<BlockPos> blockPosArray = new ArrayList<>();
			for(int x = (int)(client.player.getX() - placeRange); x < client.player.getX() + placeRange; ++x){
				for (int z = (int)(client.player.getZ() - placeRange); z < client.player.getZ() + placeRange; ++z){
					for (int y = (int)Math.max(client.level.getMinY(), client.player.getY() - placeRange);
							y < Math.min(client.level.getHeight(), client.player.getY() + placeRange); ++y)
					{
						bp.set(x, y, z);
						if(getPlaceSide(bp) == null) continue;
						if(!canPlaceBlock(bp)) continue;
						//if(client.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(bp.offset(getClosestPlaceSide(bp)))) > 36) continue;
						blockPosArray.add(bp.immutable());
					}
				}
			}
			if(blockPosArray.isEmpty()) return false;
			blockPosArray.sort(Comparator.comparingDouble((blockPos) -> blockPos.distSqr(targetBlock)));
			bp.set(blockPosArray.getFirst());
		}
		if(!client.level.getBlockState(bp).canBeReplaced()) return false;
		if(!holdingBlock) selectBlocksInHotbar(useBlock);
		String path = BuiltInRegistries.ITEM.getKey(client.player.getItemInHand(hand).getItem()).getPath();
		if(useBlock != null && !path.equals(useBlock)){
			sendOverlay(client.player, Component.literal("(!) Missing block: "+useBlock));
			//return false;
		}
		return placeBlock(bp, hand);
	}

	private Vec3 getEyesPos(){
		float eyeHeight = client.player.getEyeHeight(client.player.getPose());
		return client.player.position().add(0, eyeHeight, 0);
	}
	private Direction getBlockBreakingSide(BlockPos bp){
		Vec3 eyes = getEyesPos();
		Direction[] sides = Direction.values();

		BlockState state = client.level.getBlockState(bp);
		VoxelShape shape = state.getShape(client.level, bp);
		if(shape.isEmpty()) return null;

		AABB box = shape.bounds();
		Vec3 halfSize = new Vec3(box.maxX - box.minX, box.maxY - box.minY, box.maxZ - box.minZ).scale(0.5);
		Vec3 center = Vec3.atLowerCornerOf(bp).add(box.getCenter());

		Vec3[] hitVecs = new Vec3[sides.length];
		for(int i=0; i<sides.length; ++i){
			Vec3i dirVec = sides[i].getUnitVec3i();
			Vec3 relHitVec = new Vec3(halfSize.x * dirVec.getX(), halfSize.y * dirVec.getY(), halfSize.z * dirVec.getZ());
			hitVecs[i] = center.add(relHitVec);
		}
		double distanceSqToCenter = eyes.distanceToSqr(center);
		double[] distancesSq = new double[sides.length];
		boolean[] linesOfSight = new boolean[sides.length];

		for(int i=0; i<sides.length; ++i){
			distancesSq[i] = eyes.distanceToSqr(hitVecs[i]);
			if(distancesSq[i] >= distanceSqToCenter) continue;
			ClipContext context = new ClipContext(eyes, hitVecs[i], ClipContext.Block.COLLIDER,
					ClipContext.Fluid.NONE, client.player);
			linesOfSight[i] = client.level.clip(context).getType() == HitResult.Type.MISS;
		}
		Direction side = sides[0];
		for(int i=1; i<sides.length; ++i){
			int bestSide = side.ordinal();
			// prefer sides with LOS
			if(!linesOfSight[bestSide] && linesOfSight[i]){
				side = sides[i];
				continue;
			}
			if(linesOfSight[bestSide] && !linesOfSight[i]) continue;

			// then pick the closest side
			if(distancesSq[i] < distancesSq[bestSide]) side = sides[i];
		}
		return side;
	}

	private boolean selectPickaxeInHotbar(BlockState bs){
//		if(client.player.getMainHandStack().getItem() instanceof PickaxeItem) return false;
		int bestI=client.player.getInventory().getSelectedSlot();
		float bestSpeed=0;
		for(int i=0; i<9; ++i){
			float speed = client.player.getInventory().getItem(i).getDestroySpeed(bs);
			if(speed > bestSpeed){bestSpeed=speed; bestI=i;}
		}
		if(bestSpeed == 0){
			sendOverlay(client.player, Component.literal("(!) No matching tool in hotbar"));
			return false;
		}
		if(bestI == client.player.getInventory().getSelectedSlot()){
			sendOverlay(client.player, Component.literal("Best tool in hotbar already selected"));
			return false;
		}
		selectSlot(client.player.getInventory(), bestI);
		client.getConnection().send(new ServerboundSetCarriedItemPacket(bestI));
		sendOverlay(client.player, Component.literal("Selected hotbar pickaxe"));
//		Main.LOGGER.info("Selected hotbar pickaxe");
		return true;
	}
	private int isMining;
	private boolean putOutFireAndMineObstacles(double headingX, double headingZ){
		BlockPos bp = client.player.blockPosition();
		if(bp.getY() == targetY+1) bp = bp.relative(Direction.DOWN);

		int dx = (int)Math.round(headingX);
		int dz = (int)Math.round(headingZ);
		final boolean diag = dx != 0 && dz != 0;
		for(int i=0; i<(diag ? 1 : 3); ++i){
			BlockPos aheadPos = bp.offset(i*dx, 0, i*dz);
			if(client.level.getBlockState(aheadPos).getBlock() instanceof BaseFireBlock){
				client.gameMode.continueDestroyBlock(aheadPos, getBlockBreakingSide(aheadPos));
				sendOverlay(client.player, Component.literal("Put out a fire"));
				return true;
			}
		}
		// Don't try to mine blocks if the player isn't stuck
		if(client.player.xo != client.player.getX() || client.player.zo != client.player.getZ()) return false;

		ArrayList<BlockPos> mineSpots = new ArrayList<>();
		Vec3 pos = client.player.position();
		if(pos.y() > targetY) pos = new Vec3(pos.x, targetY, pos.z);
		if(dx != 0){
			mineSpots.add(bp.offset(dx, 0, 0));
			if(diag) mineSpots.add(bp.offset(dx, 0, Math.round(pos.z()) > pos.z() ? 1 : -1));
			else if(pos.z()+.3 > Math.floor(pos.z())+1) mineSpots.add(bp.offset(dx, 0, 1));
			else if(pos.z()-.3 < Math.floor(pos.z())) mineSpots.add(bp.offset(dx, 0, -1));
		}
		if(dz != 0){
			mineSpots.add(bp.offset(0, 0, dz));
			if(diag) mineSpots.add(bp.offset(Math.round(pos.x()) > pos.x() ? 1 : -1, 0, dz));
			else if(pos.x()+.3 > Math.floor(pos.x())+1) mineSpots.add(bp.offset(1, 0, dz));
			else if(pos.x()-.3 < Math.floor(pos.x())) mineSpots.add(bp.offset(-1, 0, dz));
		}
		mineSpots.add(bp);
		if(diag) mineSpots.add(bp.offset(dx, 0, dz));

		BlockState bs = null;
		for(BlockPos bpDig : mineSpots){
			boolean foundDig = false;
			for(int i=0; i<3; ++i){
				if(i==1) bpDig = bpDig.offset(0, 2, 0);
				else if(i==2) bpDig = bpDig.offset(0, -1, 0);
				bs = client.level.getBlockState(bpDig);
				if(bs.getBlock() != Blocks.BEDROCK && !bs.getCollisionShape(client.level, bpDig).isEmpty()){foundDig = true; break;}
			}
			if(foundDig == false) continue;
			// Same as above, but goes 0->1->2 instead of 0->2->1
//			int i=0;
//			for(; i<3 && client.world.getBlockState(bpDig).getCollisionShape(client.world, client.player.getBlockPos()).isEmpty(); ++i)
//				bpDig = bpDig.add(0, 1, 0);
//			if(i == 3) continue;

			if(selectPickaxeInHotbar(bs)) return true;
			if(isMining == 0) isMining = 4;
			//if(client.player.getMainHandStack().getItem() instanceof PickaxeItem) return false;
			client.gameMode.continueDestroyBlock(bpDig, getBlockBreakingSide(bpDig));
			sendOverlay(client.player, Component.literal("Mining: ").copy().append(bs.getBlock().getName())
//					.append(" yaw:"+client.player.getYaw()+", dirX:"+dir.x+",dirZ:"+dir.z+", xyz: ")
//					.append(bp.getX()+","+bp.getY()+","+bp.getZ())
					);
//			Main.LOGGER.info("Mining block: "+client.world.getBlockState(bp).getBlock().getName().getLiteralString());
			return true;
		}
		if(isMining > 0){
			if(--isMining == 0){
				selectBlocksInHotbar(null);
				sendOverlay(client.player, Component.literal("Mined: ").copy().append(bs.getBlock().getName()));
			}
			return true;  // Wait a bit before declaring it done
		}
		return false;
	}

	private boolean isGliding(){
		// Recast/durability swappers can replace the chest item while the player is still gliding.
		return !client.player.onGround() && (client.player.isFallFlying() || client.player.getPose() == Pose.FALL_FLYING);
	}

	private boolean canSweep(InventoryMenu menu){
		final Screen gui = screen(client);
		return (gui == null || gui instanceof InventoryScreen || gui instanceof ChatScreen)
				&& client.player.containerMenu == menu && menu.getCarried().isEmpty();
	}

	private boolean manageInventory(){
		final InventoryMenu menu = client.player.inventoryMenu;
		if(!canSweep(menu)) return false;
		if(ClickUtils.hasOngoingClicks()) return true;
		int empty = 0;
		for(int i=9; i<45; ++i) if(menu.getSlot(i).getItem().isEmpty()) ++empty;
		if(empty != 0) inventoryFullWarned = false;
		if(empty > Configs.Hotkeys.EBOUNCE_EMPTY_SLOTS.getIntegerValue()) return false;

		// Detect the category before selecting drops; retain it across sweeps, like manual ejection.
		for(int i=9; i<36; ++i) ejectJunk.shouldEject(menu.getSlot(i).getItem());
		Queue<InvAction> drops = null;
		final Queue<ItemStack> expected = new ArrayDeque<>();
		for(int i=9; i<36; ++i){
			final ItemStack stack = menu.getSlot(i).getItem();
			if(!ejectJunk.shouldEject(stack)) continue;
			if(drops == null) drops = new ArrayDeque<>();
			drops.add(new InvAction(i, 1, ActionType.THROW));
			expected.add(stack.copy());
		}
		if(drops == null){
			if(empty == 0 && !inventoryFullWarned && Configs.Hotkeys.EBOUNCE_FULL_ALERT.getBooleanValue()){
				inventoryFullWarned = true;
				final Component message = Component.translatable(Main.MOD_ID+".ebounce.inventoryFull").withColor(0xFFAA00);
				sendOverlay(client.player, message);
				sendSystem(client.player, message);
				client.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1, 1);
			}
			return false;
		}
		final Queue<InvAction> clicks = drops;
		ClickUtils.executeClicks(action -> {
			if(isEnabled && client.player != null && canSweep(menu)
					&& isGliding()
					&& Configs.Hotkeys.EBOUNCE_EJECT_JUNK.getBooleanValue()
					&& ItemStack.matches(menu.getSlot(action.slot()).getItem(), expected.remove())) return true;
			clicks.clear();  // Stop if a planned stack changed, rather than dropping its replacement.
			return false;
		}, ()->{}, clicks);
		return true;
	}

	private static Component statusMessage(String status, int color){
		return Component.literal("eBounce Helper: ").withColor(0xFFFFFF).append(Component.literal(status).withColor(color));
	}

	private void resetFlight(){
		inventoryFullWarned = false;
		glideDetected = false;
		stableTicks = nonFlyingTicks = isMining = mismatchTicks = 0;
		travelX = travelZ = 0;
	}

	// A lock taken mid-hop can be one block off; re-lock only while still cruising level along the locked heading.
	// Holes, lost momentum, and drops through the floor (more than one block) keep the warning instead.
	private boolean relockAfterSteadyMismatch(int y, double distanceSq){
		if(y != mismatchY){mismatchY = y; mismatchTicks = 0;}
		final boolean cruising = Math.abs(y - targetY) == 1 && distanceSq >= 0.01
				&& Math.sqrt(distanceSq) >= 0.7*cruiseSpeed
				&& travelX*lockHeadingX + travelZ*lockHeadingZ >= 0.92388;  // Within 22.5 degrees.
		if(!cruising){mismatchTicks = 0; return false;}
		if(++mismatchTicks < 20) return false;
		targetY = y;
		mismatchTicks = 0;
		sendOverlay(client.player, statusMessage("re-locked Y to "+y, 0xAAFF55));
		return true;
	}

	private void registerClientTickListener(){
		PlayerUnload.register(_ -> resetFlight());
		ClientTickEvents.START_CLIENT_TICK.register((Minecraft _) -> {
			if(!isEnabled || client.player == null || client.level == null || client.isPaused()) return;
			// Brief gaps between glides are normal during launch and recasts.
			final boolean flying = isGliding();
			if(!flying){
				// A long detour invalidates the old terrain baseline, not the user's armed toggle.
				if(nonFlyingTicks < 40 && ++nonFlyingTicks == 40){
					glideDetected = false;
					stableTicks = isMining = mismatchTicks = 0;
					travelX = travelZ = 0;
				}
				return;
			}
			nonFlyingTicks = 0;
			if(!glideDetected){
				glideDetected = true;
				sendOverlay(client.player, statusMessage("enabled", 0x55FF55));
			}
			// Keep the incoming heading when stopped at an obstacle; free-look does not change it.
			final double dx = client.player.getX()-client.player.xo, dz = client.player.getZ()-client.player.zo;
			final double distanceSq = dx*dx+dz*dz;
			if(distanceSq >= 0.01){
				final double distance = Math.sqrt(distanceSq);
				travelX = dx/distance;
				travelZ = dz/distance;
			}
			if(Configs.Hotkeys.EBOUNCE_EJECT_JUNK.getBooleanValue() && manageInventory()) return;
			if(travelX == 0 && travelZ == 0) return;

			// Lock the terrain-work height only after several moving ticks at the same block Y.
			final int y = client.player.getBlockY();
			if(stableTicks < 5){
				if(y != targetY){targetY = y; stableTicks = 0;}
				if(client.player.xo == client.player.getX() && client.player.zo == client.player.getZ()){stableTicks = 0; return;}
				if(++stableTicks < 5) return;
				lockHeadingX = travelX;
				lockHeadingZ = travelZ;
				cruiseSpeed = Math.sqrt(distanceSq);
				mismatchTicks = 0;
			}
			if(y != targetY){
				if(!relockAfterSteadyMismatch(y, distanceSq)) sendOverlay(client.player, Component.literal("Y-height has changed!"));
				return;
			}
			mismatchTicks = 0;
			// Track cruising speed at the locked height, so a re-lock can tell lost momentum apart.
			if(distanceSq >= 0.01) cruiseSpeed = 0.9*cruiseSpeed + 0.1*Math.sqrt(distanceSq);

			double headingX = travelX, headingZ = travelZ;
			if(distanceSq < 0.01){
				// When blocked, use the player's last reported facing only if it agrees with the incoming path.
				final Vec3 facing = Vec3.directionFromRotation(0, ((AccessorLocalPlayer)client.player).getLastReportedYaw());
				if(facing.x*travelX + facing.z*travelZ >= 0.92388){  // Within 22.5 degrees (half a highway direction).
					headingX = facing.x;
					headingZ = facing.z;
				}
			}
			if(fillHighwayHole(y == 119 ? null : "obsidian", headingX, headingZ)){
				sendOverlay(client.player, Component.literal("Filled a hole"));
//				Main.LOGGER.info("Filled a hole");
				return;
			}
			if(putOutFireAndMineObstacles(headingX, headingZ)) return;
		});
	}

	public void updateEnabled(boolean enable){
		if(enable == isEnabled) return;
		if(client == null){
			client = Minecraft.getInstance();
			registerClientTickListener();
		}
		isEnabled = enable;
		resetFlight();
		if(client.player == null) return;
		final Component message = statusMessage(enable ? "armed" : "disabled", enable ? 0xAAFF55 : 0xFF5555);
		sendSystem(client.player, message);
		sendOverlay(client.player, message);  // Replace any stale helper status in the actionbar.
	}

	public KeybindEbounceTravelHelper(KeybindEjectJunk ejectJunk){
		this.ejectJunk = ejectJunk;
//		new Keybind("ebounce_travel_helper", this::toggle, null, GLFW.GLFW_KEY_A);
	}
}