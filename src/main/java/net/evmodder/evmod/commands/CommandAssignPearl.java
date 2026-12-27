package net.evmodder.evmod.commands;

import static net.evmodder.evmod.apis.MojangProfileLookupConstants.UUID_404;
import static net.evmodder.evmod.apis.MojangProfileLookupConstants.UUID_LOADING;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.evmodder.evmod.apis.EpearlLookupFabric;
import net.evmodder.evmod.apis.MiscUtils;
import net.evmodder.evmod.apis.MojangProfileLookup;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.phys.AABB;

public class CommandAssignPearl{
	private final EpearlLookupFabric epearlLookup;


//	private int assignPearl(CommandContext<FabricClientCommandSource> ctx, Command cmd){
//		assert cmd == Command.DB_PEARL_STORE_BY_UUID || cmd == Command.DB_PEARL_STORE_BY_WYXZ;
//		final Entity player = ctx.getSource().getPlayer();
//		final Box box = player.getBoundingBox().expand(8, 6, 8);
//		List<EnderPearlEntity> epearls =  player.getWorld().getEntitiesByType(EntityType.ENDER_PEARL, box, e->{
//			return MiscUtils.isLookingAt(e, player) && !epearlLookup.isLoadedOwnerName(epearlLookup.getOwnerName(e));
//		});
//		if(epearls.isEmpty()){
//			ctx.getSource().sendError(Text.literal("Unable to detect target unassigned epearl"));
//			return 1;
//		}
//		if(epearls.size() > 1){
//			ctx.getSource().sendError(Text.literal("Warning: Command does not currently work with multiple (stacked) epearls"));
//		}
//		final Entity epearl = epearls.getFirst();
//		final UUID key = cmd == Command.DB_PEARL_STORE_BY_UUID ? epearl.getUuid()
//				: new UUID(Double.doubleToRawLongBits(epearl.getX()), Double.doubleToRawLongBits(epearl.getZ()));
//
//		final String name = ctx.getArgument("name", String.class);
////		ctx.getSource().sendFeedback(Text.literal("Fetching UUID for name: "+name+"..."));
//		MojangProfileLookup.uuidLookup.get(name, (uuid)->{
//			if(uuid == MojangProfileLookup.UUID_404){
//				ctx.getSource().sendError(Text.literal("Invalid player name"));
//				return;
//			}
////			ctx.getSource().sendFeedback(Text.literal("Sending DB update for epearl: "+key+" -> "+uuid));
//			final PearlDataClient pdc = new PearlDataClient(uuid, epearl.getBlockX(), epearl.getBlockY(), epearl.getBlockZ());
//			else{
//				remoteSender.sendBotMessage(cmd, /*udp=*/true, /*timeout=*/3000, PacketCodec.toByteArray(key, uuid), (reply)->{
//					if(reply != null && reply.length == 1){
//						if(reply[0] == -1/*aka (byte)255*/) ctx.getSource().sendFeedback(Text.literal("Added pearl owner to remote DB!").withColor(16755200));
//						else ctx.getSource().sendError(Text.literal("Remote DB already contains pearl owner").withColor(16755200));
//	
//					}
//					else ctx.getSource().sendError(Text.literal("Unexpected response from RMS for "+cmd+": "+reply).withColor(16733525));
//				});
//			}
//		});
//		return 1;
//	}

	private final int assignPearl(CommandContext<FabricClientCommandSource> ctx){
		if(epearlLookup.isDisabled()){
			ctx.getSource().sendError(Component.literal("Enable pearl lookup by UUID or XZ first."));
			return 1;
		}
		final Entity player = ctx.getSource().getPlayer();
		final AABB box = player.getBoundingBox().inflate(8, 6, 8);
		final List<ThrownEnderpearl> epearls = player.level().getEntities(EntityTypes.ENDER_PEARL, box, e -> MiscUtils.isLookingAt(e, player));
		if(epearls.isEmpty()){
			ctx.getSource().sendError(Component.literal("No matching pearl in sight."));
			return 1;
		}

		final String name = ctx.getArgument("name", String.class);
//		ctx.getSource().sendFeedback(Text.literal("Fetching UUID for name: "+name+"..."));
		final Minecraft client = Minecraft.getInstance();
		MojangProfileLookup.uuidLookup.get(name.toLowerCase(Locale.ROOT), uuid->client.execute(()->{
			if(uuid == UUID_404){
				ctx.getSource().sendError(Component.literal("Could not resolve player: "+name));
				return;
			}
			if(epearlLookup.isDisabled() || player != client.player){
				ctx.getSource().sendError(Component.literal("Pearl lookup or player changed. Try again."));
				return;
			}
			// Validate the entire stack before assigning any pearl. The sight cone can include another chamber.
			final ThrownEnderpearl first = epearls.getFirst();
			final List<ThrownEnderpearl> unassigned = new ArrayList<>();
			double minY = first.getY(), maxY = minY;
			for(final ThrownEnderpearl pearl : epearls){
				if(pearl.isRemoved() || pearl.level() != client.level){
					ctx.getSource().sendError(Component.literal("Pearl disappeared. Try again."));
					return;
				}
				minY = Math.min(minY, pearl.getY());
				maxY = Math.max(maxY, pearl.getY());
				if(pearl.getBlockX() != first.getBlockX() || pearl.getBlockZ() != first.getBlockZ() || maxY-minY > 1){
					ctx.getSource().sendError(Component.literal("Aim at just one pearl stack."));
					return;
				}
				final UUID owner = epearlLookup.ownerForAssignment(pearl);
				if(owner == UUID_404) unassigned.add(pearl);
				else if(owner == UUID_LOADING){
					ctx.getSource().sendError(Component.literal("Pearl lookup pending. Try again shortly."));
					return;
				}
				else if(!uuid.equals(owner)){
					ctx.getSource().sendError(Component.literal("Nothing assigned: another owner in sight."));
					return;
				}
			}
			if(unassigned.isEmpty()){
				ctx.getSource().sendFeedback(Component.literal("Already assigned to "+name));
				return;
			}
			unassigned.forEach(pearl -> epearlLookup.assignPearlOwner(pearl, uuid));
			if(epearls.size() > 1) ctx.getSource().sendFeedback(Component.literal(
					"Stack: assigned "+unassigned.size()+" of "+epearls.size()+" pearls to "+name).withStyle(ChatFormatting.YELLOW));
			else ctx.getSource().sendFeedback(Component.literal("Assigned owner for epearl: "+first.getStringUUID()+" <- "+name));
		}));
		return 1;
	}

	public CommandAssignPearl(EpearlLookupFabric epl){
		epearlLookup = epl;
		ClientCommandRegistrationCallback.EVENT.register(
			(dispatcher, _) -> dispatcher.register(
				ClientCommands.literal("assignpearl").then(
					ClientCommands.argument("name", /*EntityArgumentType.players()*/StringArgumentType.word())
					.executes(this::assignPearl)
				)
			)
		);
	}
}