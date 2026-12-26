package net.evmodder.evmod.apis;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.evmodder.EvLib.util.FileIO;
import net.evmodder.evmod.Configs;
import net.evmodder.evmod.Main;
import net.evmodder.evmod.config.OptionMapStateCache;
import net.evmodder.evmod.listeners.BlockClickListener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapDecoration;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

public class MapStateCacher{
	// Server address -> cache
	private static HashMap<String, HashMap<Integer, MapStateSerializable>> byId;
	private static HashMap<String, HashMap<String, MapStateSerializable>> byName;
	private static HashMap<String, HashSet<String>> unusableNames;
	private static HashMap<String, HashMap</*hash=*/UUID, List<MapStateSerializable>>> bySlot;
	private static final HashSet<String> dirtyNames = new HashSet<>(), dirtyIds = new HashSet<>();
	private static final HashSet<String> unreadableFiles = new HashSet<>();  // Server/cache files that exist but did not load; never overwritten

	private static final String DIR = "map_cache/";

	public static final String BY_ID = "map_ids",
			BY_NAME = "item_names",
			BY_PLAYER_INV = "player_invs",
			BY_PLAYER_EC = "player_ecs",
			BY_CONTAINER = "containers";

//	public static final byte CACHED_MARKER_SCALE = (byte)128;
	private static MapDecoration cacheMarker(){
		return new MapDecoration(MapDecorationTypes.BLUE_MARKER, /*x=*/(byte)-1, /*z=*/(byte)-1, /*rot=*/(byte)-1, Optional.empty());
	}
	// Visually identical, distinct by reference. A name match is only a preview, not evidence for a slot.
	private static final MapDecoration CACHE_MARKER = cacheMarker(), NAME_MARKER = cacheMarker();
	private static MapDecoration onlyDecoration(MapItemSavedData state){
		Iterator<MapDecoration> iter = state.getDecorations().iterator();
		if(!iter.hasNext()) return null;
		final MapDecoration first = iter.next();
		return iter.hasNext() ? null : first;
	}
	public static final boolean hasCacheMarker(MapItemSavedData state){
		final MapDecoration marker = onlyDecoration(state);
		return marker == CACHE_MARKER || marker == NAME_MARKER;
	}
	private static boolean needsSlotImage(MapItemSavedData state){
		return state == null || onlyDecoration(state) == NAME_MARKER;
	}
	// Counts server states replacing cached ones. Highlight caches key on it: the image, and so every other key, usually stays the same
	private static int cachedStatesReplaced;
	public static final int getCachedStatesReplaced(){return cachedStatesReplaced;}
	public static final void markCachedStateReplaced(){++cachedStatesReplaced;}  // Accessed by: MixinClientPacketListenerMapCache

	private static final record MapStateSerializable(byte scale, boolean locked, String dimRegistry, String dimValue, byte[] colors) implements Serializable{
		private static final long serialVersionUID = 2713495820097984925L;

		public static final MapStateSerializable fromMapState(MapItemSavedData ms){
			return ms == null/* || ms.colors == null*/ ? null :
				new MapStateSerializable(ms.scale, ms.locked,
						ms.dimension == null ? null : ms.dimension.registry().toString(),
						ms.dimension == null ? null : ms.dimension.identifier().toString(),
						ms.locked ? ms.colors : ms.colors.clone());  // An unlocked map is redrawn in place; a cached image must not change
		}
		public final MapItemSavedData toMapState(MapDecoration marker){
			final ResourceKey<Level> dimension;
			if(dimRegistry != null){
				final Identifier registryId = Identifier.parse(dimRegistry), valueId = Identifier.parse(dimValue);
				dimension = ResourceKey.create(ResourceKey.createRegistryKey(registryId), valueId);
			}
			else dimension = null;
			final MapItemSavedData ms = MapItemSavedData.createForClient(scale, locked, dimension);
			ms.colors = colors;
			ms.addClientSideDecorations(List.of(marker));
			return ms;
		}

		@Override public boolean equals(Object o){
			return o != null && o instanceof MapStateSerializable mss && mss.scale == scale && mss.locked == locked
					&& (mss.dimRegistry == null ? dimRegistry == null : mss.dimRegistry.equals(dimRegistry))
					&& Arrays.equals(mss.colors, colors);
		}
	}

	private static final UUID getIdForPlayer(boolean invOrEc){
		Minecraft client = Minecraft.getInstance();
		if(client.player == null) return null;
		Entity e = Minecraft.getInstance().player;
		if(e == null) return null;
		UUID uuid = e.getUUID();
		// set 1st bit, 0= is inv, 1= is ec
		return new UUID(MiscUtils.setLSB(uuid.getMostSignificantBits(), !invOrEc), uuid.getLeastSignificantBits());
	}

	private static final String slotKey(String server, String cache){return server+'/'+cache;}

	private static final HashMap<?, ?> getInMemCachePerServer(String server, String cache){
		switch(cache){
			case BY_ID: return byId == null ? null : byId.get(server);
			case BY_NAME: return byName == null ? null : byName.get(server);
			case BY_PLAYER_INV:
			case BY_PLAYER_EC:
			case BY_CONTAINER:
				return bySlot == null ? null : bySlot.get(slotKey(server, cache));
			default:
				throw new RuntimeException("MapStateCacher: Unknown cache type in getInMemCachePerServer()! "+cache);
		}
	}

	private static final Object getInMemCacheSpecific(String server, String cache){
		HashMap<UUID, List<MapStateSerializable>> subCache;
		switch(cache){
			case BY_ID: return byId == null ? null : byId.get(server);  // Same as getInMemCacheServer()
			case BY_NAME: return byName == null ? null : byName.get(server);  // Same as getInMemCacheServer()
			case BY_PLAYER_INV:
				return bySlot == null ? null : (subCache=bySlot.get(slotKey(server, cache))) == null ? null : subCache.get(getIdForPlayer(true));
			case BY_PLAYER_EC:
				return bySlot == null ? null : (subCache=bySlot.get(slotKey(server, cache))) == null ? null : subCache.get(getIdForPlayer(false));
			case BY_CONTAINER:
				return bySlot == null ? null : (subCache=bySlot.get(slotKey(server, cache))) == null ? null : subCache.get(BlockClickListener.lastClickedBlockHash);
			default:
				throw new RuntimeException("MapStateCacher: Unknown cache type in getInMemCacheSpecific()! "+cache);
		}
	}

	/** Writes {@code cache} to its file, or deletes the file when the cache is empty. Gives up, leaving the file as it
	 * was, as soon as {@code superseded} turns true. */
	private static final boolean writeCacheFile(String server, String filename, HashMap<?, ?> cache, BooleanSupplier superseded){
		if(cache.isEmpty()) return new File(FileIO.DIR+filename).delete();
		final File dir = new File(FileIO.DIR+DIR+server);
		if(!dir.isDirectory()){Main.LOGGER.info("MapStateCacher: Creating dir '"+DIR+server+"'"); dir.mkdirs();}
		// Write a temporary file and swap it in, so an interrupted save (e.g. the game exiting) leaves the old file intact.
		final File file = new File(FileIO.DIR+filename), tmp = new File(FileIO.DIR+filename+".tmp");
		// The file stream is its own resource: when a superseded write aborts, the object stream's close() throws before closing it.
		try(FileOutputStream fos = new FileOutputStream(tmp); ObjectOutputStream oos = new ObjectOutputStream(new BufferedOutputStream(fos){
			@Override public void write(byte[] bytes, int off, int len) throws IOException{
				if(superseded.getAsBoolean()) throw new InterruptedIOException();
				super.write(bytes, off, len);
			}
		})){
			oos.writeObject(cache);
		}
		catch(InterruptedIOException e){tmp.delete(); return false;}
		catch(IOException e){Main.LOGGER.error("MapStateCacher: Failed to write "+tmp, e); return false;}
		try{Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);}
		catch(IOException e){Main.LOGGER.error("MapStateCacher: Failed to replace "+file, e); return false;}
		return true;
	}
	private static final boolean saveCacheFile(String server, String cache){
		if(unreadableFiles.contains(slotKey(server, cache))) return false;  // Keep the file for recovery rather than replace it
		final HashMap<?, ?> perServerCache = getInMemCachePerServer(server, cache);
		if(perServerCache == null) return false;  // Never loaded: nothing is known about the file, so leave it
		return writeCacheFile(server, DIR+server+"/"+cache+".cache", perServerCache, () -> false);
	}
	@SuppressWarnings("unchecked")
	private static final HashMap<?, ?> createInMemCacheFromFile(String server, String cache){
		final String filename = DIR+server+"/"+cache+".cache";
		HashMap<?, ?> loadedCache = (HashMap<?, ?>)FileIO.readObject(filename);
		if(loadedCache == null && new File(FileIO.DIR+filename).length() > 0){
			Main.LOGGER.error("MapStateCacher: Could not read "+filename+"; it will not be overwritten this session");
			unreadableFiles.add(slotKey(server, cache));
		}
//		if(loadedCache == null) return null;
		switch(cache){
			case BY_ID:
				if(byId == null) byId = new HashMap<>();
				if(loadedCache == null) loadedCache = new HashMap<Integer, MapStateSerializable>();
				byId.put(server, (HashMap<Integer, MapStateSerializable>)loadedCache);
				return loadedCache;
			case BY_NAME:
				if(byName == null) byName = new HashMap<>();
				if(loadedCache == null) loadedCache = new HashMap<String, MapStateSerializable>();
				byName.put(server, (HashMap<String, MapStateSerializable>)loadedCache);
				return loadedCache;
			case BY_PLAYER_INV:
			case BY_PLAYER_EC:
			case BY_CONTAINER:
				if(bySlot == null) bySlot = new HashMap<>();
				if(loadedCache == null) loadedCache = new HashMap<UUID, List<MapStateSerializable>>();
				bySlot.put(slotKey(server, cache), (HashMap<UUID, List<MapStateSerializable>>)loadedCache);
//				bySlot.putIfAbsent(server, new HashMap<>());
//				bySlot.get(server).putAll((HashMap<UUID, List<MapStateSerializable>>)loadedCache);
				return loadedCache;
			default:
				throw new RuntimeException("MapStateCacher: Unknown cache type in loadCacheFile()! "+cache);
		}
	}

	//====================================================================================================
	// Slot caches are written on one background thread: a server's container cache can be hundreds of MB, too slow to write
	// on the render thread at each container close. A write starts at once. A newer save of the same file takes over from
	// it, dropping the half-written temporary file, so only the newest state is written out however fast saves arrive.
	// When the game exits, or is killed in a way Java can react to, the writes underway are finished first. A hard kill or
	// a crash loses at most the saves not yet swapped in; the file itself is always a complete older or newer one.
	private static final ConcurrentHashMap<String, HashMap<?, ?>> pendingWrites = new ConcurrentHashMap<>();
	private static final ExecutorService fileWriter = Executors.newSingleThreadExecutor(task -> {
		final Thread thread = new Thread(task, "EvMod map cache writer");
		thread.setDaemon(true);
		return thread;
	});
	private static final void writeNewest(String server, String filename){
		synchronized(pendingWrites){  // One writer per temporary file, also when a save runs on the caller's thread
			final HashMap<?, ?> newest = pendingWrites.remove(filename);
			if(newest != null) writeCacheFile(server, filename, newest, () -> pendingWrites.containsKey(filename));
		}
	}
	private static final void finishWrites(){
		fileWriter.shutdown();  // Queued writes still run; later saves are written by their caller
		try{if(!fileWriter.awaitTermination(60, TimeUnit.SECONDS)) Main.LOGGER.error("MapStateCacher: Gave up waiting for cache files to be written");}
		catch(InterruptedException e){Thread.currentThread().interrupt();}
		synchronized(pendingWrites){}  // Let a save on its caller's thread finish too
	}
	static{Runtime.getRuntime().addShutdownHook(new Thread(MapStateCacher::finishWrites, "EvMod map cache flush"));}
	private static final void saveCacheFileInBackground(String server, String cache){
		if(unreadableFiles.contains(slotKey(server, cache))) return;  // Keep the file for recovery rather than replace it
		final HashMap<?, ?> perServerCache = getInMemCachePerServer(server, cache);
		if(perServerCache == null) return;  // Never loaded: nothing is known about the file, so leave it
		final String filename = DIR+server+"/"+cache+".cache";
		// The cached slot lists are never changed once stored, so a shallow copy is a consistent snapshot.
		if(pendingWrites.put(filename, new HashMap<>(perServerCache)) != null) return;  // Its write is queued and will take this one
		try{fileWriter.execute(() -> writeNewest(server, filename));}
		catch(RejectedExecutionException e){writeNewest(server, filename);}  // The game is exiting
	}

	@SuppressWarnings("unchecked")
	public static final boolean saveMapStatesByPos(Stream<ItemStack> items, String cache){
		Minecraft client = Minecraft.getInstance();
		Stream<MapItemSavedData> states = InvUtils.getAllNestedItemViews(items/*.sequential()*/)
				.sequential()
				.filter(s -> s.is(Items.FILLED_MAP))
				.map(s -> MapItem.getSavedData(s.get(DataComponents.MAP_ID), client.level));
		if(!Configs.Database.MAP_CACHE_UNLOCKED.getBooleanValue()) states = states.map(s -> s == null || s.locked ? s : null);
		final List<MapStateSerializable> serialStates = states.map(s -> needsSlotImage(s) ? null : MapStateSerializable.fromMapState(s))
				.collect(Collectors.toCollection(ArrayList::new));

		final boolean deleteCache = serialStates.isEmpty() || serialStates.stream().allMatch(Objects::isNull);

		// Load old cache values
		final String server = MiscUtils.getServerAddress();
		HashMap<UUID, List<MapStateSerializable>> bySlotPerServer = (HashMap<UUID, List<MapStateSerializable>>)getInMemCachePerServer(server, cache);
		if(bySlotPerServer == null){
			if(deleteCache) return false;
			if(bySlot == null) bySlot = new HashMap<>();
			if(Configs.Database.MAP_CACHE.getOptionListValue() == OptionMapStateCache.MEMORY_AND_DISK){
				bySlotPerServer = (HashMap<UUID, List<MapStateSerializable>>)createInMemCacheFromFile(server, cache);
			}
			else bySlot.put(slotKey(server, cache), bySlotPerServer=new HashMap<>());
		}
		final UUID key;
		switch(cache){
			case BY_PLAYER_INV: key = getIdForPlayer(true); break;
			case BY_PLAYER_EC: key = getIdForPlayer(false); break;
			case BY_CONTAINER: key = BlockClickListener.lastClickedBlockHash; break;
			default: throw new RuntimeException("MapStateCacher: Unknown cache type in saveMapStatesByPos()! "+cache);
		}
		final List<MapStateSerializable> oldCache = bySlotPerServer.get(key);
		if(oldCache != null){
			// Same layout: a map that has no image now (censored, or not restored yet) keeps the one cached for its slot.
			if(oldCache.size() == serialStates.size()) IntStream.range(0, serialStates.size()).filter(i -> serialStates.get(i) == null).forEach(i -> serialStates.set(i, oldCache.get(i)));
			if(oldCache.equals(serialStates)) return false;  // No cache update
		}
//		else if(keepOldCache(oldCache, mapStates)) return false; // No cache update needed
		if(!deleteCache) bySlotPerServer.put(key, serialStates);
		else if(bySlotPerServer.remove(key) == null) return false;

		if(Configs.Database.MAP_CACHE.getOptionListValue() == OptionMapStateCache.MEMORY_AND_DISK) saveCacheFileInBackground(server, cache);
		Main.LOGGER.info("MapStateCacher: type="+cache+",stored="+serialStates.size());
		return true;
	}

	private static final Object commonCacheLoad(String cache){
		Minecraft client = Minecraft.getInstance();
		if(client == null || client.player == null || client.level == null) return null;
		final String server = MiscUtils.getServerAddress();
		final Object specificCache = getInMemCacheSpecific(server, cache);
		if(specificCache == null && getInMemCachePerServer(server, cache) == null){
			if(Configs.Database.MAP_CACHE.getOptionListValue() == OptionMapStateCache.MEMORY_AND_DISK && !createInMemCacheFromFile(server, cache).isEmpty()){
				return getInMemCacheSpecific(server, cache);
			}
			switch(cache){
				case BY_ID:
					if(byId == null) byId = new HashMap<>();
					byId.put(server, new HashMap<Integer, MapStateSerializable>());
					return byId.get(server);
				case BY_NAME:
					if(byName == null) byName = new HashMap<>();
					byName.put(server, new HashMap<String, MapStateSerializable>());
					return byName.get(server);
				case BY_PLAYER_INV:
				case BY_PLAYER_EC:
				case BY_CONTAINER:
					if(bySlot == null) bySlot = new HashMap<>();
					bySlot.put(slotKey(server, cache), new HashMap<UUID, List<MapStateSerializable>>());
					final UUID key;
					switch(cache){
						case BY_PLAYER_INV: key = getIdForPlayer(true); break;
						case BY_PLAYER_EC: key = getIdForPlayer(false); break;
						case BY_CONTAINER: key = BlockClickListener.lastClickedBlockHash; break;
						default: throw new RuntimeException("MapStateCacher: Unreachable in commonCacheLoad()!");
					}
					return bySlot.get(slotKey(server, cache)).get(key);
				default:
					throw new RuntimeException("MapStateCacher: Unknown cache type in commonCacheLoad()! "+cache);
			}
		}
		return specificCache;
	}

	public static final boolean loadMapStatesByPos(List<ItemStack> items, String type){
		List<ItemStack> mapItems = InvUtils.getAllNestedItems(items.stream()).filter(s -> s.getItem() == Items.FILLED_MAP).toList();
		ClientLevel world = Minecraft.getInstance().level;
		if(mapItems.stream().noneMatch(s -> needsSlotImage(MapItem.getSavedData(s, world)))) return false;

		@SuppressWarnings("unchecked")
		List<MapStateSerializable> loadedCache = (List<MapStateSerializable>) commonCacheLoad(type);
		if(loadedCache == null) return false;
		if(mapItems.size() != loadedCache.size()){
			Main.LOGGER.warn("MapStateCacher: type="+type+", mapItems.size ("+mapItems.size()+") != cache.size ("+loadedCache.size()+"), raw items.size="+items.size());
			return false;
		}
//		Main.LOGGER.info("MapStateCacher: "+type.name()+" loading cached map states (size="+mapItems.size()+")");
		int statesLoaded = 0, statesCached = 0;
		for(int i=0; i<mapItems.size(); ++i){
			if(loadedCache.get(i) == null) continue;  // Loaded state wasn't cached
			++statesCached;
			MapId mapIdComponent = mapItems.get(i).get(DataComponents.MAP_ID);
			assert mapIdComponent != null : "Unable to load from cache when even the mapId is missing!";
			if(!needsSlotImage(world.getMapData(mapIdComponent))) continue;
//			world.putMapState(mapIdComponent, cachedMapStates.get(i));
			world.overrideMapData(mapIdComponent, loadedCache.get(i).toMapState(CACHE_MARKER));
//			getMapRenderer().update(mapIdComponent, cachedMapStates.get(i), null);
			++statesLoaded;
		}
		Main.LOGGER.info("MapStateCacher: type="+type+",loaded="+statesLoaded+",nonnull="+statesCached+",cached="+mapItems.size()+")");
		return statesLoaded > 0;
	}
	//====================================================================================================

	public static final boolean addMapStateById(int id, MapItemSavedData state){
		if(state == null || state.colors == null) return false;
		if(!state.locked && !Configs.Database.MAP_CACHE_UNLOCKED.getBooleanValue()) return false;
		@SuppressWarnings("unchecked")
		HashMap<Integer, MapStateSerializable> cache = (HashMap<Integer, MapStateSerializable>) commonCacheLoad(BY_ID);
		assert cache != null;  // commonCacheLoad creates a server-level cache if one does not already exist
//		if(cache == null){
//			if(byId == null) byId = new HashMap<>();
//			final String server = getServerIp(MinecraftClient.getInstance());
//			if(!byId.containsKey(server)) byId.put(server, cache=new HashMap<>());
//		}
		MapStateSerializable mss = MapStateSerializable.fromMapState(state);
		MapStateSerializable oldMss = cache.put(id, mss);
		if(mss.equals(oldMss)) return false;  // No update
		if(oldMss != null && oldMss.locked && !MapColorUtils.sameMapExceptForMissingPixels(mss.colors, oldMss.colors)){
			Main.LOGGER.error("MapStateCacher: Different MapStates found for same ID! Unable to use cache-by-id on current server, disabling it");
			Configs.Database.MAP_CACHE_BY_ID.setBooleanValue(false);
			return false;
		}
		dirtyIds.add(MiscUtils.getServerAddress());
		return true;
	}
	public static final boolean loadMapStatesById(){
		@SuppressWarnings("unchecked")
		HashMap<Integer, MapStateSerializable> cache = (HashMap<Integer, MapStateSerializable>) commonCacheLoad(BY_ID);
//		if(cache == null) return false; // created by commonCacheLoad

		ClientLevel world = Minecraft.getInstance().level;
		for(var e : cache.entrySet()) world.overrideMapData(new MapId(e.getKey()), e.getValue().toMapState(CACHE_MARKER));
		Main.LOGGER.info("MapStateCacher: type="+BY_ID+",loaded="+cache.size());
		return true;
	}
	public static final boolean saveMapStatesByIdToFile(){
		assert Configs.Database.MAP_CACHE.getOptionListValue() == OptionMapStateCache.MEMORY_AND_DISK;
		final String server = MiscUtils.getServerAddress();
		if(!dirtyIds.contains(server) || !saveCacheFile(server, BY_ID)) return false;
		dirtyIds.remove(server);
		Main.LOGGER.info("MapStateCacher: type="+BY_ID+",stored="+getInMemCachePerServer(server, BY_ID).size());
		return true;
	}
	//====================================================================================================

	public static final boolean addMapStateByName(ItemStack stack, MapItemSavedData state){
		assert stack != null && stack.getItem() == Items.FILLED_MAP;
		assert state != null && state.colors != null;
		assert MapItem.getSavedData(stack, Minecraft.getInstance().level) == state;
		assert stack.getCustomName() != null;

		if(hasCacheMarker(state)) return false;  // Only images the server sent, never one restored from a cache
		if(!state.locked && !Configs.Database.MAP_CACHE_UNLOCKED.getBooleanValue()) return false;
		final String name = stack.getCustomName().getString();
		final String server = MiscUtils.getServerAddress();
		HashSet<String> unusable = unusableNames == null ? null : unusableNames.get(server);
		if(unusable != null && unusable.contains(name)) return false;

		@SuppressWarnings("unchecked")
		HashMap<String, MapStateSerializable> cache = (HashMap<String, MapStateSerializable>) commonCacheLoad(BY_NAME);
		assert cache != null;  // commonCacheLoad creates a server-level cache if one does not already exist
//		if(cache == null){
//			if(byName == null) byName = new HashMap<>();
//			if(!byName.containsKey(server)) byName.put(server, cache=new HashMap<>());
//		}
		MapStateSerializable mss = MapStateSerializable.fromMapState(state);
		MapStateSerializable oldMss = cache.get(name);
		if(mss.equals(oldMss)) return false;  // No update
		if(oldMss != null && oldMss.locked){
			// Keep the cached image (it may be the only copy left, e.g. of a since-censored map); just stop using the name.
			Main.LOGGER.warn("MapStateCacher: Different MapStates found for same name! Unable to use cache-by-name for name: "+name);
			if(unusableNames == null) unusableNames = new HashMap<>();
			if(unusable == null) unusableNames.put(server, unusable=new HashSet<>());
			unusable.add(name);
			return false;
		}
		cache.put(name, mss);
		dirtyNames.add(server);
		return true;
	}
	public static final boolean loadMapStateByName(ItemStack stack, ClientLevel world){
		assert stack != null && stack.getItem() == Items.FILLED_MAP;
		assert stack.getCustomName() != null;
		final MapId id = stack.get(DataComponents.MAP_ID);
		if(id == null || world.getMapData(id) != null) return false;

		final String name = stack.getCustomName().getString();
		final HashSet<String> unusable = unusableNames == null ? null : unusableNames.get(MiscUtils.getServerAddress());
		if(unusable != null && unusable.contains(name)) return false;  // Two different images share this name

		@SuppressWarnings("unchecked")
		HashMap<String, MapStateSerializable> cache = (HashMap<String, MapStateSerializable>) commonCacheLoad(BY_NAME);
//		if(cache == null) return false; // created by commonCacheLoad
		MapStateSerializable mss = cache.get(name);
		if(mss == null) return false;

		world.overrideMapData(id, mss.toMapState(NAME_MARKER));
		return true;
	}
	public static final boolean saveMapStatesByNameToFile(){
		assert Configs.Database.MAP_CACHE.getOptionListValue() == OptionMapStateCache.MEMORY_AND_DISK;
		final String server = MiscUtils.getServerAddress();
		if(!dirtyNames.contains(server) || !saveCacheFile(server, BY_NAME)) return false;
		dirtyNames.remove(server);
		Main.LOGGER.info("MapStateCacher: type="+BY_NAME+",stored="+getInMemCachePerServer(server, BY_NAME).size());
		return true;
	}
}