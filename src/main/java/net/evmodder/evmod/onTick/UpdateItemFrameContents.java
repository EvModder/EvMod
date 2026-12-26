package net.evmodder.evmod.onTick;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.apis.MapGroupUtils;
import net.evmodder.evmod.apis.MapStateCacher;
import net.evmodder.evmod.apis.TickListener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.Vec3;

public final class UpdateItemFrameContents implements TickListener{
	private record XYZD(int x, int y, int z, int d, int w){}
	private static final HashMap<XYZD, UUID> hangLocsReverse = new HashMap<>();  // XYZD -> colorsId
	// Accessed by: MixinItemFrameRenderer
	private static final HashMap<UUID, HashSet<XYZD>> iFrameMapGroup = new HashMap<>();  // colorsId -> {HangLocs}
	private static int lastGroupInvHash, numLoadedIfes;
	private static ClientLevel lastLevel;
	// What each frame held when last scanned: frames never move, so one with the same stack, locked image and tracking is skipped.
	private record Scanned(ItemStack stack, MapId mapId, MapItemSavedData state, boolean tracked, UUID colorsId){}
	private static final Int2ObjectOpenHashMap<Scanned> scannedFrames = new Int2ObjectOpenHashMap<>();  // Entity ID -> contents

	public enum Highlight{INV_OR_NESTED_INV, NOT_IN_CURR_GROUP, CENSORED, MULTI_HUNG, UNLOCKED_OR_UNNAMED};  // Accessed by: MixinItemFrameRenderer
	// Accessed by: MixinItemFrameRenderer, MixinUpdateItemFrameContentsTracking
	private static final HashMap<Integer, Highlight> highlightedIFrames = new HashMap<>();
	// Accessed by: MixinItemFrameRenderer, MixinUpdateItemFrameContentsTracking
	private static final HashMap<Integer, Boolean> hasLabelCache = new HashMap<>();
	// Accessed by: MixinItemFrameRenderer, MixinUpdateItemFrameContentsTracking
	private static final HashMap<Integer, Component> displayNameCache = new HashMap<>();

	// Accessed by: MixinItemFrameRenderer, MixinUpdateItemFrameContentsTracking
	@SuppressWarnings("unused") private static Vec3 clientRotationNormalized;

	// Accessed by: MixinItemFrameRenderer
	public static final boolean isHungMultiplePlaces(final UUID colorsId){
		final HashSet<XYZD> l = iFrameMapGroup.get(colorsId);
//		if(l != null && Configs.Generic.MAX_IFRAME_TRACKING_DIST_SQ > 0){
//			l.removeIf(xyzd -> MinecraftClient.getInstance().player.squaredDistanceTo(xyzd.x, xyzd.y, xyzd.z) > Configs.Generic.MAX_IFRAME_TRACKING_DIST_SQ);
//			if(l.size() == 0) iFrameMapGroup.remove(colorsId);
//		}
		return l != null && l.size() > 1;
	}

	public static final boolean isInItemFrame(final UUID colorsId){
		final HashSet<XYZD> l = iFrameMapGroup.get(colorsId);
//		if(l != null && Configs.Generic.MAX_IFRAME_TRACKING_DIST_SQ > 0){
//			l.removeIf(xyzd -> MinecraftClient.getInstance().player.squaredDistanceTo(xyzd.x, xyzd.y, xyzd.z) > Configs.Generic.MAX_IFRAME_TRACKING_DIST_SQ);
//			if(l.size() == 0) iFrameMapGroup.remove(colorsId);
//		}
		return l != null && l.size() > 0;
	}
	public static final boolean mixedOnDisplayAndNotOnDisplay(final List<UUID> colorIds){
		return !iFrameMapGroup.isEmpty()
				&& colorIds.stream().anyMatch(UpdateItemFrameContents::isInItemFrame)
				&& colorIds.stream().anyMatch(Predicate.not(UpdateItemFrameContents::isInItemFrame));
		// Equivalent, but worse performance:
//		return nonFillerIds.stream().map(ItemFrameHighlightUpdater::isInItemFrame).distinct().count() > 1;
	}

	private static final boolean scanIFrameContents(final List<ItemFrame> ifes, final double trackingDistSq, final Vec3 centerPos){
		boolean anyMapGroupUpdate = false;
		if(scannedFrames.size() > 2*ifes.size()+64){  // Forget frames that have since unloaded
			final IntOpenHashSet loaded = new IntOpenHashSet(ifes.size());
			ifes.forEach(ife -> loaded.add(ife.getId()));
			scannedFrames.keySet().retainAll(loaded);
		}
		for(final ItemFrame ife : ifes){
			final ItemStack stack = ife.getItem();
			assert stack != null;
			final Scanned last = scannedFrames.get(ife.getId());
			final MapId mapId = last != null && last.stack == stack ? last.mapId : stack.get(DataComponents.MAP_ID);
			final MapItemSavedData state = mapId == null ? null : ife.level().getMapData(mapId);
			final boolean tracked = trackingDistSq == 0 || centerPos.distanceToSqr(ife.getBlockX(), ife.getBlockY(), ife.getBlockZ()) <= trackingDistSq;
			// Compared inline: mixins on this method need colorsId to be its only UUID local.
			if(last != null && last.stack == stack && last.state == state && last.tracked == tracked && (state == null || (state.locked
					&& last.colorsId == MapGroupUtils.getCachedIdForMapStateOrNull(state)))) continue;
			if(mapId != null){
				if(state == null) MapGroupUtils.markMapMissing(mapId.id());
				else{MapGroupUtils.markMapAvailable(mapId.id()); MapGroupUtils.markIfCensored(mapId.id(), state);}
			}
			final UUID colorsId = state == null ? null : MapGroupUtils.getIdForMapState(state);
			scannedFrames.put(ife.getId(), new Scanned(stack, mapId, state, tracked, colorsId));
			final XYZD xyzd = new XYZD(ife.getBlockX(), ife.getBlockY(), ife.getBlockZ(), ife.getNearestViewDirection().ordinal(), ife.level().hashCode());
			final UUID oldColorsIdForXYZD = colorsId != null ? hangLocsReverse.put(xyzd, colorsId) : hangLocsReverse.remove(xyzd);
			if(colorsId != null){
				if(tracked){
					anyMapGroupUpdate |= iFrameMapGroup.computeIfAbsent(colorsId, (UUID _) -> new HashSet<XYZD>()).add(xyzd);
				}
				else if(oldColorsIdForXYZD == null) anyMapGroupUpdate = true;  // New maps still need highlights and notifications beyond tracking range.
//				if(oldColorsIdForXYZ == null) Main.LOGGER.info("IFHU: Added map at xyzd");
			}
			if(oldColorsIdForXYZD != null && (!oldColorsIdForXYZD.equals(colorsId) || (last != null && last.tracked && !tracked))){
//				Main.LOGGER.info("IFHU: "+(colorsId == null ? "Removed" : "Replaced")+" map at xyzd");
				anyMapGroupUpdate = true;
				final HashSet<XYZD> oldLocs = iFrameMapGroup.get(oldColorsIdForXYZD);
				if(oldLocs != null && oldLocs.remove(xyzd) && oldLocs.isEmpty()) iFrameMapGroup.remove(oldColorsIdForXYZD);
			}
		}
		return anyMapGroupUpdate;
	}
	// Accessed by: MixinUpdateItemFrameContentsTracking, MixinUpdateItemFrameContentsNotifications
	private static final boolean updateIframeHighlights(final List<ItemFrame> ifes){
		boolean anyHighlightUpdate = false;
		for(final ItemFrame ife : ifes){
			final XYZD xyzd = new XYZD(ife.getBlockX(), ife.getBlockY(), ife.getBlockZ(), ife.getNearestViewDirection().ordinal(), ife.level().hashCode());
			final UUID colorsId = hangLocsReverse.get(xyzd);
			if(colorsId == null) continue;

			final ItemStack stack = ife.getItem();
			final MapItemSavedData state = MapItem.getSavedData(ife.getItem(), ife.level());
			if(state == null) continue;  // Can happen in creative worlds!

			final Highlight highlight;
			if(UpdateInventoryContents.isInInventory(colorsId) || UpdateInventoryContents.isNestedInInventory(colorsId))
				highlight = Highlight.INV_OR_NESTED_INV;
			else if(MapGroupUtils.shouldHighlightNotInCurrentGroup(state)){
				highlight = Highlight.NOT_IN_CURR_GROUP;
			}
			else if(MapStateCacher.hasCacheMarker(state)) highlight = Highlight.CENSORED;  // The server sends hung maps' states
			else if(isHungMultiplePlaces(colorsId)) highlight = Highlight.MULTI_HUNG;
			else if(!state.locked || stack.getCustomName() == null) highlight = Highlight.UNLOCKED_OR_UNNAMED;
			else{
				anyHighlightUpdate |= (highlightedIFrames.remove(ife.getId()) != null);
				continue;
			}
			anyHighlightUpdate |= (highlightedIFrames.put(ife.getId(), highlight) != highlight);
		}
		return anyHighlightUpdate;
	}

	@Override public final void onTickStart(final Minecraft client){
		if(client.level == null){lastLevel = null; return;}  // Don't keep the old level alive on the menu screen
		if(client.level != lastLevel){  // New session or dimension: earlier hang locations and entity IDs no longer apply
			lastLevel = client.level;
			hangLocsReverse.clear(); iFrameMapGroup.clear();
			highlightedIFrames.clear(); hasLabelCache.clear(); displayNameCache.clear();
			scannedFrames.clear();
		}

//		final boolean anyHangLocUpdate = client.world.getEntitiesByClass(ItemFrameEntity.class,
//			client.player.getBoundingBox().expand(200, 200, 200), _0->true).stream().anyMatch(ife -> updateItemFrameEntity(client, ife));

//		client.world.getEntities().forEach(e -> {if(e instanceof ItemFrameEntity ife) updateItemFrameEntity(client, ife);});
//		client.world.getEntitiesByClass(ItemFrameEntity.class, client.player.getBoundingBox().expand(200, 200, 200), _0->true)
//					.forEach(ife -> updateItemFrameEntity(client, ife));

		final List<ItemFrame> ifes = client.level.getEntitiesOfClass(ItemFrame.class, client.player.getBoundingBox().inflate(200, 200, 200), _->true);

		final double TRACKING_DIST_SQ = Configs.Generic.MAX_IFRAME_TRACKING_DIST_SQ;
		final Vec3 playerPos = /*TRACKING_DIST_SQ == 0 ? null : */client.player.position();
		boolean anyMapGroupUpdate = false;
		if(TRACKING_DIST_SQ > 0 && (ifes.size() != numLoadedIfes || TRACKING_DIST_SQ < 32)){
			// Untrack maps which have gone out of range for iFrameMapGroup (for isInIFrame, isMultiHung)
//			iFrameMapGroup.entrySet().removeIf(e -> {
			for(final var it = iFrameMapGroup.entrySet().iterator(); it.hasNext();) {
				final var e = it.next();
				anyMapGroupUpdate |= e.getValue().removeIf(xyzd -> client.player.distanceToSqr(xyzd.x, xyzd.y, xyzd.z) > TRACKING_DIST_SQ);
				if(e.getValue().isEmpty()) it.remove();
			}
//			});
		}
		// Updates iFrameMapGroup, highlightedIFrames, hangLocsReverse, & anyTrackedIFrameUpdate
		anyMapGroupUpdate |= scanIFrameContents(ifes,TRACKING_DIST_SQ, playerPos);

		final int currGroupInvHash = MapGroupUtils.getCurrentGroupHash() + UpdateInventoryContents.getMapsInInvHash()
				+ MapStateCacher.getCachedStatesReplaced();
		try{
			if(!anyMapGroupUpdate && currGroupInvHash == lastGroupInvHash) return;
		}
		finally{
			lastGroupInvHash = currGroupInvHash;
			numLoadedIfes = ifes.size();
		}

//		Main.LOGGER.info("IframeHighlighter: Recomputing highlight cache, due to "+(anyMapGroupUpdate?"hung iframe update":"inv update"));
	}
}