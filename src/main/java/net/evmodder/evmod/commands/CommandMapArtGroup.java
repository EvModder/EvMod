package net.evmodder.evmod.commands;

import static net.evmodder.evmod.compat.MinecraftCompat.copyToClipboard;
import static net.evmodder.evmod.compat.MinecraftCompat.showText;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import fi.dy.masa.malilib.util.StringUtils;
import net.evmodder.EvLib.util.FileIO;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.Main;
import net.evmodder.evmod.apis.MapGroupUtils;
import net.evmodder.evmod.apis.MapStateCacher;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

public class CommandMapArtGroup{
	private static final String DIR = "mapart_groups/";
	private static final String FILE_EXT = ".group";
	private static final String PREFIX = Main.MOD_ID+".command.mapartgroup.";
	private final int ERROR_COLOR = 16733525/*&c*/, CREATE_COLOR = 5635925/*&a*/, DONE_COLOR = 16755200/*&6*/;  // &2=43520
	private final String CONFIRM, CENSORED;
	private HashSet<UUID> activeGroup;
	private String activeGroupName;

	private enum Command{
		SET, CREATE, EXPAND, INSERT, COMPARE, RESET;

		final String translation;
		Command(){
			final String name = name().toLowerCase();
//			translation = Text.translatableWithFallback(PREFIX+"subcommand."+name, name).getString();
			translation = StringUtils.getTranslatedOrFallback(PREFIX+"subcommand."+name, name);
		}
	};

	interface TextListener{
		public void sendFeedback(Component message);
		public void sendError(Component message);
	}
	TextListener asTextListener(FabricClientCommandSource fccs){
		return new TextListener(){
			@Override public void sendFeedback(Component message){fccs.sendFeedback(message);}
			@Override public void sendError(Component message){fccs.sendError(message);}
		};
	}

	// Accessed by: MixinClientPacketListenerSeenMaps
	public static final byte[] loadGroupFile(final String name){
		return FileIO.loadFileBytes(new File(FileIO.DIR+DIR+name+FILE_EXT).exists() ? DIR+name+FILE_EXT : DIR+name);
	}
	// Accessed by: MixinClientPacketListenerSeenMaps
	public static final boolean saveGroupFile(final String name, final byte[] data){
		final int i = name.lastIndexOf('/');
		final String resolvedDirs = i == -1 ? "" : name.substring(0, i+1);
		final File dir = new File(FileIO.DIR+DIR+resolvedDirs);
		if(!dir.exists()) dir.mkdirs();
		return FileIO.saveFileBytes(DIR+name+FILE_EXT, data);
	}

	private final HashSet<UUID> getGroupIdsOrSendError(final TextListener source, final String... groups){
		final byte[][] data = new byte[groups.length][];
		for(int i=0; i<groups.length; ++i) data[i] = loadGroupFile(groups[i]);

		final String notFoundGroups = IntStream.range(0, groups.length).filter(i -> data[i] == null).mapToObj(i -> groups[i]).collect(Collectors.joining(","));
		if(!notFoundGroups.isEmpty()){
			Main.LOGGER.info("MapArtGroup file(s) not found: "+DIR+notFoundGroups);
			String plural = notFoundGroups.indexOf(',') !=- 1 ? "s" : "";
			source.sendError(Component.translatable(PREFIX+"notFound", plural, notFoundGroups).withColor(ERROR_COLOR));
//			source.sendError(Text.literal("MapArtGroup"+plural+" not found: "+notFoundGroups).withColor(ERROR_COLOR));
			return null;
		}
		final int[] numIds = new int[groups.length];
		int totalIds = 0;
		for(int i=0; i<groups.length; ++i) totalIds += (numIds[i] = data[i].length/16);
		final String corruptedGroups = IntStream.range(0, groups.length).filter(i -> numIds[i]==0 || numIds[i]*16 != data[i].length)
				.mapToObj(i -> groups[i]).collect(Collectors.joining(","));
		if(!corruptedGroups.isEmpty()){
			source.sendError(Component.translatable(PREFIX+"corrupted", corruptedGroups).withColor(ERROR_COLOR));
//			source.sendError(Text.literal("MapArtGroup file corrupted/unrecognized: "+corruptedGroups).withColor(ERROR_COLOR));
			return null;
		}
		HashSet<UUID> colorIds = new HashSet<>(totalIds);
		for(int i=0; i<groups.length; ++i){
			final ByteBuffer bb = ByteBuffer.wrap(data[i]);
			for(int j=0; j<numIds[i]; ++j) colorIds.add(new UUID(bb.getLong(), bb.getLong()));
		}
		return colorIds;
	}

	private int runCompareCommand(final TextListener source, final String[] group1, final String[] group2){
		if(group2 == null || group2.length == 0){
			source.sendError(Component.translatable(PREFIX+"compare.needsSecondGroup").withColor(ERROR_COLOR));
//			source.sendError(Text.literal("Specify a 2nd group to compare against").withColor(ERROR_COLOR));
			return 1;
		}
		HashSet<UUID> colorIds1 = getGroupIdsOrSendError(source, group1);
		if(colorIds1 == null) return 1;
		HashSet<UUID> colorIds2 = getGroupIdsOrSendError(source, group2);
		if(colorIds2 == null) return 1;

		List<UUID> in1Not2 = colorIds1.stream().filter(Predicate.not(colorIds2::contains)).toList();
		List<UUID> in2Not1 = colorIds2.stream().filter(Predicate.not(colorIds1::contains)).toList();

		String groupName1 = Arrays.stream(group1).collect(Collectors.joining(","));
		String groupName2 = Arrays.stream(group2).collect(Collectors.joining(","));

		if(in1Not2.isEmpty() && in2Not1.isEmpty()){
			source.sendError(Component.translatable(PREFIX+"compare.identical", groupName1, groupName2).withColor(DONE_COLOR));
//			source.sendFeedback(Text.literal("MapArtGroups "+groupName1+" and "+groupName2+" are identical").withColor(DONE_COLOR));
			return 1;
		}
		if(!in1Not2.isEmpty()){
			final ByteBuffer bb1 = ByteBuffer.allocate(in1Not2.size()*16);
			for(UUID uuid : in1Not2) bb1.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
			saveGroupFile("in_"+groupName1+"_NOT_IN_"+groupName2, bb1.array());  //TODO: comment out this line unless arg for write-to-file
			if(in2Not1.isEmpty()){
				colorIds1.removeIf(in1Not2::contains);
				MapGroupUtils.setCurrentGroup(activeGroup = colorIds1);
				activeGroupName = "in_"+groupName1+"_AND_IN_"+groupName2;
				source.sendError(Component.translatable(PREFIX+"compare.create", activeGroupName, colorIds1.size()).withColor(CREATE_COLOR));
//				source.sendFeedback(Text.literal("Created group '"+activeGroupName+"' and set as active (ids: "+colorIds1.size()+")").withColor(CREATE_COLOR));
				return 1;
			}
		}
		if(!in2Not1.isEmpty()){
			final ByteBuffer bb2 = ByteBuffer.allocate(in2Not1.size()*16);
			for(UUID uuid : in2Not1) bb2.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
			saveGroupFile("in_"+groupName2+"_NOT_IN_"+groupName1, bb2.array());  //TODO: comment out this line unless arg for write-to-file
//			if(in1Not2.isEmpty()){
			int colorIds2OriginalSize = colorIds2.size();
				colorIds2.removeIf(in2Not1::contains);
//				MapGroupUtils.setCurrentGroup(activeGroup = new HashSet<>(in2Not1));
//				activeGroupName = in2Not1Name;
//				source.sendFeedback(Text.literal("Created group '"+in2Not1Name+"' and set as active (ids: "+in2Not1.size()+")").withColor(CREATE_COLOR));
				MapGroupUtils.setCurrentGroup(activeGroup = colorIds2);
				if(in1Not2.isEmpty()){
					activeGroupName = "in_"+groupName2+"_AND_IN_"+groupName1;
					source.sendError(Component.translatable(PREFIX+"compare.create", activeGroupName, colorIds2.size()).withColor(CREATE_COLOR));
//					source.sendFeedback(Text.literal("Created group '"+activeGroupName+"' and set as active (ids: "+colorIds2.size()+")").withColor(CREATE_COLOR));
				}
				else{
					activeGroupName = "intersection_"+groupName1+"_and_"+groupName2;  // Set intersection
					source.sendError(Component.translatable(PREFIX+"compare.intersection",
							colorIds1.size(), in1Not2.size(), colorIds2OriginalSize, in2Not1.size(), colorIds2.size()).withColor(CREATE_COLOR));
//					source.sendFeedback(Text.literal("Using set-intersection as active group (ids: ("
//							+colorIds1.size()+"-"+in1Not2.size()+")+("+(colorIds2.size()+in2Not1.size())+"-"+in2Not1.size()+")="+colorIds2.size()+")")
//							.withColor(CREATE_COLOR));
				}
				return 1;
//			}
		}
//		HashSet<UUID> merged = new HashSet<UUID>(in1Not2.size()+in2Not1.size());
//		merged.addAll(in1Not2);
//		merged.addAll(in2Not1);
//		assert merged.size() == in1Not2.size() + in2Not1.size();
//		MapGroupUtils.setCurrentGroup(activeGroup = merged);
//		activeGroupName = "sym_diff_"+groupName1+"_and_"+groupName2; // Symmetric Difference
//		source.sendFeedback(Text.literal("Using Symmetric-Difference as active group "
//				+ "(ids: "+in1Not2.size()+"+"+in2Not1.size()+"="+merged.size()+")").withColor(CREATE_COLOR));
		return 1;
	}
	/*private int runCompareCommand(final TextListener source, final String[] group1, final String[] group2){
		if(group2 == null || group2.length == 0){
			source.sendError(Text.literal("Specify a 2nd group to compare against").withColor(ERROR_COLOR));
			return 1;
		}
		HashSet<UUID> colorIds1 = getGroupIdsOrSendError(source, group1);
		if(colorIds1 == null) return 1;
		HashSet<UUID> colorIds2 = getGroupIdsOrSendError(source, group2);
		if(colorIds2 == null) return 1;

		List<UUID> in1Not2 = colorIds1.stream().filter(Predicate.not(colorIds2::contains)).toList();
		List<UUID> in2Not1 = colorIds2.stream().filter(Predicate.not(colorIds1::contains)).toList();

		String groupName1 = Arrays.stream(group1).collect(Collectors.joining(","));
		String groupName2 = Arrays.stream(group2).collect(Collectors.joining(","));

		if(in1Not2.isEmpty() && in2Not1.isEmpty()){
			source.sendFeedback(Text.literal("MapArtGroups "+groupName1+" and "+groupName2+" are identical").withColor(DONE_COLOR));
			return 1;
		}
		if(!in1Not2.isEmpty()){
			final ByteBuffer bb1 = ByteBuffer.allocate(in1Not2.size()*16);
			for(UUID uuid : in1Not2) bb1.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
			final String in1Not2Name = "in_"+groupName1+"_NOT_IN_"+groupName2;
			FileIO.saveFileBytes(FILE_PATH+in1Not2Name, bb1.array());
			if(in2Not1.isEmpty()){
				MapGroupUtils.setCurrentGroup(activeGroup = new HashSet<>(in1Not2));
				activeGroupName = in1Not2Name;
				source.sendFeedback(Text.literal("Created group '"+in1Not2Name+"' and set as active (ids: "+in1Not2.size()+")").withColor(CREATE_COLOR));
				return 1;
			}
		}
		if(!in2Not1.isEmpty()){
			final ByteBuffer bb2 = ByteBuffer.allocate(in2Not1.size()*16);
			for(UUID uuid : in2Not1) bb2.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
			final String in2Not1Name = "in_"+groupName2+"_NOT_IN_"+groupName1;
			FileIO.saveFileBytes(FILE_PATH+in2Not1Name, bb2.array());
			if(in1Not2.isEmpty()){
				MapGroupUtils.setCurrentGroup(activeGroup = new HashSet<>(in2Not1));
				activeGroupName = in2Not1Name;
				source.sendFeedback(Text.literal("Created group '"+in2Not1Name+"' and set as active (ids: "+in2Not1.size()+")").withColor(CREATE_COLOR));
				return 1;
			}
		}
		HashSet<UUID> merged = new HashSet<UUID>(in1Not2.size()+in2Not1.size());
		merged.addAll(in1Not2);
		merged.addAll(in2Not1);
		assert merged.size() == in1Not2.size() + in2Not1.size();
		MapGroupUtils.setCurrentGroup(activeGroup = merged);
		activeGroupName = "sym_diff_"+groupName1+"_and_"+groupName2; // Symmetric Difference
		source.sendFeedback(Text.literal("Using Symmetric-Difference as active group "
				+ "(ids: "+in1Not2.size()+"+"+in2Not1.size()+"="+merged.size()+")").withColor(CREATE_COLOR));
		return 1;
	}*/
	// The loaded state of the filled map in the main hand, including one restored from the local cache (as /mahashcode)
	private static MapItemSavedData getHeldMapState(){
		final Minecraft client = Minecraft.getInstance();
		if(client.player == null) return null;
		final ItemStack held = client.player.getMainHandItem();
		return held.getItem() != Items.FILLED_MAP ? null : MapItem.getSavedData(held, client.level);
	}

	private int runCommand(final TextListener source, final Command cmd, final String[] groups, final String[] groups2){
		assert groups.length > 0;
		if(cmd == Command.COMPARE) return runCompareCommand(source, groups, groups2);

		final HashSet<UUID> mapsInGroup = cmd == Command.CREATE ? new HashSet<>() : getGroupIdsOrSendError(source, groups);
		if(mapsInGroup == null) return 1;
		if(groups.length != 1 && (cmd == Command.CREATE || cmd == Command.EXPAND || cmd == Command.INSERT)){
			source.sendError(Component.translatable(PREFIX+"create.needsName").withColor(CREATE_COLOR));
//			source.sendError(Text.literal("Command requires a single MapArtGroup name (no commas)").withColor(ERROR_COLOR));
			return 1;
		}
		if(cmd == Command.CREATE && loadGroupFile(groups[0]) != null && (groups2 == null || !CONFIRM.equalsIgnoreCase(groups2[0]))){
			source.sendError(Component.translatable(PREFIX+"create.alreadyExists", groups[0]).withColor(ERROR_COLOR));
//			source.sendError(Text.literal("MapArtGroup '"+groups[0]+"' already exists!").withColor(ERROR_COLOR));
//			source.sendFeedback(Text.literal("To overwrite it, add 'confirm' to the end of the command"));
			return 1;
		}
		final MapItemSavedData heldState = groups2 == null && cmd == Command.INSERT ? getHeldMapState() : null;
		if(groups2 != null){
			if(groups2.length != 1 || (cmd != Command.INSERT && (cmd != Command.CREATE || !CONFIRM.equalsIgnoreCase(groups2[0]))
					&& (cmd != Command.EXPAND || !CENSORED.equals(groups2[0])))){
				source.sendError(Component.translatable(PREFIX+"create.tooManyArgs").withColor(ERROR_COLOR));
//				source.sendError(Text.literal("Too many arguments provided").withColor(ERROR_COLOR));
				return 1;
			}
		}
		else if(cmd == Command.INSERT && heldState == null){
			source.sendError(Component.translatable(PREFIX+"insert.invalidArg").withColor(ERROR_COLOR));
//			source.sendError(Text.literal("Must provide a hashcode (UUID)").withColor(ERROR_COLOR));
			return 1;
		}
		final String newActiveGroup = String.join(",", groups);
		if(cmd == Command.CREATE || cmd == Command.EXPAND || cmd == Command.INSERT){
			final int oldSize = mapsInGroup.size();
			final Set<UUID> mapsToAdd;
			if(heldState != null) mapsToAdd = Set.of(MapGroupUtils.getIdForMapState(heldState));
			else if(cmd == Command.INSERT){
				try{mapsToAdd = Set.of(UUID.fromString(groups2[0]));}
				catch(IllegalArgumentException e){
					source.sendError(Component.translatable(PREFIX+"insert.invalidArg").withColor(ERROR_COLOR));
//					source.sendError(Text.literal("Must provide a hashcode (UUID)").withColor(ERROR_COLOR));
					return 1;
				}
			}
			else{
				mapsToAdd = MapGroupUtils.getLegitLoadedMaps(Minecraft.getInstance().player.level());
				if(cmd == Command.EXPAND && groups2 != null) mapsToAdd.addAll(MapGroupUtils.getCensoredMaps(Minecraft.getInstance().player.level()));  // expand's censored flag
			}

			if(mapsToAdd.isEmpty()){
				source.sendError(Component.translatable(PREFIX+"create.noMapsFound").withColor(ERROR_COLOR));
//				source.sendError(Text.literal("No maps found").withColor(ERROR_COLOR));
				if(cmd != Command.EXPAND) return 1;
			}
			else if(!mapsInGroup.addAll(mapsToAdd)/*mapsInGroup.size() == oldSize*/){
				assert mapsInGroup.size() == oldSize;
				final MutableComponent errorText = cmd == Command.INSERT
						? Component.translatable(PREFIX+"insert.noUpdate", newActiveGroup, mapsToAdd.iterator().next().toString())
						: Component.translatable(PREFIX+"create.noNewMapsFound", newActiveGroup);
				source.sendError(errorText.withColor(ERROR_COLOR));
//				source.sendError(Text.literal("No new maps found for group '"+newActiveGroup+"'").withColor(DONE_COLOR));
//				source.sendError(Text.literal("Group '"+newActiveGroup+"' already contains "+mapsToAdd.iterator().next()).withColor(DONE_COLOR));
				if(cmd != Command.EXPAND) return 1;
				// Otherwise: Fallthrough (set as current active group)
			}
			else{
				assert mapsInGroup.size() > oldSize;
				final ByteBuffer bb = ByteBuffer.allocate(mapsInGroup.size()*16);
				for(UUID uuid : mapsInGroup) bb.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
				saveGroupFile(groups[0], bb.array());
				source.sendFeedback(switch(cmd){
					case Command.CREATE -> Component.translatable(
							PREFIX+"create.newGroup",
							groups[0], mapsInGroup.size()).withColor(CREATE_COLOR);
					case Command.EXPAND -> Component.translatable(
							PREFIX+"create.expanded" + (newActiveGroup.equals(activeGroupName) ? "Group" : "OtherGroup"),
							groups[0], oldSize, mapsInGroup.size()).withColor(CREATE_COLOR);
					case Command.INSERT -> {
						final String hash = mapsToAdd.iterator().next().toString();
						if(heldState == null) yield Component.translatable(PREFIX+"insert.updated", hash, groups[0]).withColor(CREATE_COLOR);
						// The held map's hash, on hover and click-to-copy
						yield Component.translatable(PREFIX+(MapStateCacher.hasCacheMarker(heldState) ? "insert.updatedHeldCached" : "insert.updatedHeld"), groups[0])
								.withStyle(style -> style.withColor(CREATE_COLOR).withHoverEvent(showText(Component.literal(hash))).withClickEvent(copyToClipboard(hash)));
					}
					default -> throw new RuntimeException("Unreachable");
				});
//				source.sendFeedback(Text.literal((cmd == Command.CREATE ? "Created group" : "Expanded") + " '"+groups[0]
//						+"' (ids: "+ (oldSize==0 ? "" : oldSize+"\u2192") + mapsInGroup.size()+")"
//						+(newActiveGroup.equals(activeGroupName) ? "" : " and set as active.")
//						).withColor(CREATE_COLOR));
				if(cmd == Command.INSERT){  // Don't switch the active group, but keep it current if it includes this one
					if(activeGroup != null && activeGroupName != null && Arrays.asList(activeGroupName.split(",")).contains(groups[0])
							&& activeGroup.addAll(mapsToAdd)) MapGroupUtils.setCurrentGroup(activeGroup);
					return 1;
				}
			}
		}
		else if(newActiveGroup.equals(activeGroupName)){
			if(activeGroup.equals(mapsInGroup)){
				source.sendError(Component.translatable(PREFIX+"noUpdate", activeGroupName, activeGroup.size()).withColor(DONE_COLOR));
//				source.sendError(Text.literal("Active group: '"+activeGroupName+"' (ids: "+activeGroup.size()+")").withColor(DONE_COLOR));
				return 1;
			}
			else{
				source.sendFeedback(Component.translatable(PREFIX+"fileUpdate", activeGroupName, activeGroup.size(), mapsInGroup.size()).withColor(DONE_COLOR));
//				source.sendFeedback(Text.literal("Updated group from file: '"+activeGroupName
//						+"' (ids: "+activeGroup.size()+"\u2192"+mapsInGroup.size()+").").withColor(DONE_COLOR));
			}
		}
		else{
			source.sendFeedback(Component.translatable(PREFIX+"groupUpdate", newActiveGroup, mapsInGroup.size()).withColor(DONE_COLOR));
//			source.sendFeedback(Text.literal("Set active group: '"+newActiveGroup+"' (ids: "+mapsInGroup.size()+").").withColor(DONE_COLOR));
		}
		MapGroupUtils.setCurrentGroup(activeGroup = mapsInGroup);
		activeGroupName = newActiveGroup;
		return 1;
	}

	private CompletableFuture<Suggestions> getGroupNameSuggestions(CommandContext<?> ctx, SuggestionsBuilder builder, boolean newGroup){
		String groupArg = "";
		try{groupArg = ctx.getArgument("group2", String.class);} catch(IllegalArgumentException e){}
		if(groupArg.isEmpty()){
			try{groupArg = ctx.getArgument("group", String.class);} catch(IllegalArgumentException e){}
		}
		if(newGroup || !new File(FileIO.DIR+DIR).exists()){
			builder.suggest(groupArg.isEmpty() ? "test" : groupArg);
			return builder.buildFuture();
		}
		final String resolvedGroups, wipGroup;
		{
			final int i = groupArg.lastIndexOf(',')+1;
			if(i == 0){resolvedGroups = null; wipGroup = groupArg;}
			else{resolvedGroups = groupArg.substring(0, i); wipGroup = groupArg.substring(i);}
		}
		final String resolvedDirs, wipName;
		final Path dir;
		{
			final int i = wipGroup.lastIndexOf('/')+1;
			if(i == 0){resolvedDirs = null; wipName = wipGroup; dir = Paths.get(FileIO.DIR+DIR);}
			else{resolvedDirs = wipGroup.substring(0, i); wipName = wipGroup.substring(i); dir = Paths.get(FileIO.DIR+DIR+resolvedDirs);}
		}
		if(!dir.toFile().isDirectory()) return builder.buildFuture();

		Stream<String> names;
		try{names = Files.list(dir).map(p -> p.getFileName().toString() + (Files.isDirectory(p) ? "/" : ""));}
		catch(IOException e){e.printStackTrace(); return null;}
		names = names
				.filter(n -> n.endsWith(FILE_EXT) || n.endsWith("/") || n.indexOf('.') == -1)
				.filter(n -> n.startsWith(wipName))
				.map(n -> n.endsWith(FILE_EXT) ? n.substring(0, n.length()-FILE_EXT.length()) : n);
		if(resolvedDirs != null){
			Main.LOGGER.info("debug: resolvedDirs="+resolvedDirs);
			names = names.map(n -> resolvedDirs+n);
		}
		if(resolvedGroups != null){
			final String resolvedGroupsWithCommasAround = ","+resolvedGroups;
			Main.LOGGER.info("debug: resolvedGroups="+resolvedGroupsWithCommasAround);
			names = names.filter(n -> !resolvedGroupsWithCommasAround.contains(","+n+",")).map(n -> resolvedGroups+n);
		}
		names.forEach(builder::suggest);
		return builder.buildFuture();
	}

	// A subcommand that takes one group (or several, comma-separated)
	private LiteralArgumentBuilder<FabricClientCommandSource> oneGroupSubcommand(final Command cmd){
		return ClientCommands.literal(cmd.translation).then(
			ClientCommands.argument("group", SepStringArgumentType.word(' '))
			.suggests((ctx, builder) -> getGroupNameSuggestions(ctx, builder, /*newGroup=*/false))
			.executes(ctx -> runCommand(asTextListener(ctx.getSource()), cmd,
					ctx.getArgument("group", String.class).split("[,+]"), /*groups2=*/null))
		);
	}

	public CommandMapArtGroup(){
		CONFIRM = Component.translatableWithFallback(PREFIX+"create.confirm", "confirm").getString();
		CENSORED = Component.translatableWithFallback(PREFIX+"expand.censored", "censored").getString();
		final String defaultGroupName = Configs.Generic.MAPART_GROUP_DEFAULT.getStringValue();
		if(!defaultGroupName.isBlank()){
			Main.LOGGER.info("[MapArtGroup] Loading default group: "+defaultGroupName);
			runCommand(new TextListener(){
				// It seems this doesn't properly resolve Text->msg (it gives the raw json instead of the resolved string)
				// So I've commented it out for non-errors
				@Override public void sendFeedback(Component message){/*Main.LOGGER.info(message.getString());*/}
				@Override public void sendError(Component message){Main.LOGGER.warn(message.getString());}
			}, Command.SET, defaultGroupName.split("[,+]"), null);
		}
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, _) -> {
			dispatcher.register(
				ClientCommands.literal(getClass().getSimpleName().substring(7).toLowerCase())
				.executes(ctx->{
					ctx.getSource().sendError(Component.translatable(PREFIX+"missingSubcommand"));
//					ctx.getSource().sendError(Text.literal("Missing subcommand: set/create/expand/insert <g>, compare <g1> <g2>, or reset"));
					return 1;
				})
				.then(oneGroupSubcommand(Command.SET))
				.then(
					ClientCommands.literal(Command.COMPARE.translation)
					.then(
						ClientCommands.argument("group", SepStringArgumentType.word(' '))
						.suggests((ctx, builder) -> getGroupNameSuggestions(ctx, builder, /*newGroup=*/false))
						.then(
							ClientCommands.argument("group2", SepStringArgumentType.word(' '))
							.suggests((ctx, builder) -> getGroupNameSuggestions(ctx, builder, /*newGroup=*/false))
							.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.COMPARE,
									ctx.getArgument("group", String.class).split("[,+]"), ctx.getArgument("group2", String.class).split("[,+]")))
						)
					)
				)
				.then(
					ClientCommands.literal(Command.CREATE.translation)
					.then(
						ClientCommands.argument("group", SepStringArgumentType.word(' '))
						.suggests((ctx, builder) -> getGroupNameSuggestions(ctx, builder, /*newGroup=*/true))
						.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.CREATE,
								ctx.getArgument("group", String.class).split("[,+]"), /*groups2=*/null))
						.then(
							ClientCommands.argument("confirm", SepStringArgumentType.word(' '))
							.suggests((ctx, builder) -> {
								if(loadGroupFile(ctx.getArgument("group", String.class)) != null) builder.suggest(CONFIRM);
								return builder.buildFuture();
							})
							.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.CREATE,
									ctx.getArgument("group", String.class).split("[,+]"), ctx.getArgument("confirm", String.class).split("[,+]")))
						)
					)
				)
				.then(
					ClientCommands.literal(Command.EXPAND.translation)
					.then(
						ClientCommands.argument("group", SepStringArgumentType.word(' '))
						.suggests((ctx, builder) -> getGroupNameSuggestions(ctx, builder, /*newGroup=*/false))
						.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.EXPAND,
								ctx.getArgument("group", String.class).split("[,+]"), /*groups2=*/null))
						.then(
							ClientCommands.literal(CENSORED)  // Also add maps the server should have sent but did not
							.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.EXPAND,
									ctx.getArgument("group", String.class).split("[,+]"), new String[]{CENSORED}))
						)
					)
				)
				.then(
					ClientCommands.literal(Command.INSERT.translation)
					.then(
						ClientCommands.argument("group", SepStringArgumentType.word(' '))
						.suggests((ctx, builder) -> getGroupNameSuggestions(ctx, builder, /*newGroup=*/false))
						.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.INSERT,
								ctx.getArgument("group", String.class).split("[,+]"), /*groups2=*/null))
						.then(
							ClientCommands.argument("hash", SepStringArgumentType.word(' '))
							.suggests((_, builder) -> {
								final MapItemSavedData heldState = getHeldMapState();
								if(heldState != null) builder.suggest(MapGroupUtils.getIdForMapState(heldState).toString());
								return builder.buildFuture();
							})
							.executes(ctx -> runCommand(asTextListener(ctx.getSource()), Command.INSERT,
									ctx.getArgument("group", String.class).split("[,+]"), ctx.getArgument("hash", String.class).split("[,+]")))
						)
					)
				)
				.then(
					ClientCommands.literal(Command.RESET.translation)
					.executes(_ -> {MapGroupUtils.setCurrentGroup(activeGroup = null); activeGroupName = null; return 1;})
				)
			);
		});
	}
}