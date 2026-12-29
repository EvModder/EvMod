package net.evmodder.evmod.apis;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.config.OptionUnlockedMapHandling;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

public final class MapGroupUtils{
	private static int mapsInGroupHash;
	private static HashSet<UUID> currentMapGroup;
	// Accessed by: MixinClientPacketListenerMaps
	private static final HashSet<Integer> loadedMapIds = new HashSet<>();
	// Accessed by: MixinClientPacketListenerMaps
	private static final HashSet<Integer> nullMapIds = new HashSet<>();
	// Maps seen in the inventory or a frame (where the server sends an image) still showing a cached one
	private static final HashSet<Integer> censoredMapIds = new HashSet<>();

	// Accessed by: MixinClientPacketListenerSeenMaps
	// Weak keys let the JVM reclaim unused 16 KiB map pixel arrays.
	private static final WeakHashMap<byte[], UUID> stateToIdCache = new WeakHashMap<>(), unlockedStateToIdCache = new WeakHashMap<>();
	// Accessed by: MixinClientPacketListenerMaps
	@SuppressWarnings("unused") private static boolean markMapLoaded(int id){return loadedMapIds.add(id);}
	public static final void markMapMissing(int id){nullMapIds.add(id);}
	public static final void markMapAvailable(int id){nullMapIds.remove(id);}
	// Accessed by: UpdateInventoryContents, UpdateItemFrameContents
	public static final void markIfCensored(int id, MapItemSavedData state){if(MapStateCacher.hasCacheMarker(state)) censoredMapIds.add(id);}
	public static final void forgetSessionMaps(){
		loadedMapIds.clear();
		nullMapIds.clear();
		censoredMapIds.clear();
		stateToIdCache.clear();
		unlockedStateToIdCache.clear();
	}

	// Accessed by: MixinClientPacketListenerSeenMaps
	public static final UUID getCachedIdForMapStateOrNull(MapItemSavedData state){return (state.locked ? stateToIdCache : unlockedStateToIdCache).get(state.colors);}
//	private static final Random rand = new Random();
	public static final UUID getIdForMapState(MapItemSavedData state, boolean evict){
		UUID uuid;
		if(!evict){
			uuid = getCachedIdForMapStateOrNull(state);
			if(uuid != null) return uuid;
//			if(uuid != null && (state.locked || rand.nextFloat() < 0.99)) return uuid; // 1% chance of cache eviction for unlocked states
		}

		// Normalize all transparent colors
		for(int i=0; i<state.colors.length; ++i){
			if(1 <= state.colors[i] && state.colors[i] <= 3) state.colors[i] = 0;
		}

		uuid = UUID.nameUUIDFromBytes(state.colors);
		// set 1st bit = state.locked
		uuid = new UUID(MiscUtils.setLSB(uuid.getMostSignificantBits(), state.locked), uuid.getLeastSignificantBits());
		(state.locked ? stateToIdCache : unlockedStateToIdCache).put(state.colors, uuid);
		return uuid;
	}
	public static final UUID getIdForMapState(MapItemSavedData state){return getIdForMapState(state, /*evict*/false);}

	/*private static final int MAX_MAPS_IN_INV_AND_ECHEST = 64*27*(36+27); // 108864
	public static final HashSet<UUID> getLegitLoadedMaps(final ClientWorld world){ // Accessed by: CommandMapArtGroup
		final HashSet<UUID> loadedMaps = new HashSet<UUID>();
		MapState state;
		final boolean INCLUDE_UNLOCKED = Configs.Generic.MAPART_GROUP_INCLUDE_UNLOCKED.getBooleanValue();
		for(int i=0; (state=world.getMapState(new MapIdComponent(i))) != null || i < MAX_SEEN_MAP_ID; ++i){
			if(state != null && (INCLUDE_UNLOCKED || state.locked) && !MapStateCacher.hasCacheMarker(state)) loadedMaps.add(getIdForMapState(state));
		}
		return loadedMaps;
	}*/
	private static final Set<UUID> getGroupableMaps(final Set<Integer> mapIds, final Level world, final boolean cached){
		Stream<MapItemSavedData> states = mapIds.stream().map(i -> world.getMapData(new MapId(i)))
				.filter(Objects::nonNull).filter(s -> MapStateCacher.hasCacheMarker(s) == cached);
		if(Configs.Generic.MAPART_GROUP_UNLOCKED_HANDLING.getOptionListValue() == OptionUnlockedMapHandling.SKIP) states = states.filter(s -> s.locked);
		return states.map(MapGroupUtils::getIdForMapState).collect(Collectors.toCollection(HashSet::new));
	}
	public static final Set<UUID> getLegitLoadedMaps(final Level world){return getGroupableMaps(loadedMapIds, world, false);}  // Accessed by: CommandMapArtGroup
	// Maps the server should have sent this session but did not (they still show a cached image)
	public static final Set<UUID> getCensoredMaps(final Level world){return getGroupableMaps(censoredMapIds, world, true);}  // Accessed by: CommandMapArtGroup
	public static final void setCurrentGroup(HashSet<UUID> newGroup){
		currentMapGroup = newGroup;
		mapsInGroupHash = newGroup == null ? 0 : newGroup.hashCode();
	}
	public static final int getCurrentGroupHash(){return mapsInGroupHash;}  // Accessed by: highlight caches (tooltips, container names, item frames)

	/*public static final boolean isMapNotInCurrentGroup(final UUID colorsUUID){
		return currentMapGroup != null && !currentMapGroup.contains(colorsUUID);
	}*/
	public static final boolean shouldHighlightNotInCurrentGroup(final MapItemSavedData state){
		if(currentMapGroup == null) return false;
		if(!state.locked && Configs.Generic.MAPART_GROUP_UNLOCKED_HANDLING.getOptionListValue() == OptionUnlockedMapHandling.SKIP) return false;

		UUID uuid = getIdForMapState(state);
		if(currentMapGroup.contains(uuid)) return false;
		if( Configs.Generic.MAPART_GROUP_UNLOCKED_HANDLING.getOptionListValue() == OptionUnlockedMapHandling.UNIQUE) return true;
		uuid = new UUID(MiscUtils.toggleLSB(uuid.getMostSignificantBits()), uuid.getLeastSignificantBits());
		return !currentMapGroup.contains(uuid);
	}
	public static final boolean isConfirmedNull(int id){return nullMapIds.contains(id);}
}