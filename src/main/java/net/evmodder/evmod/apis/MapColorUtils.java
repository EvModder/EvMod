package net.evmodder.evmod.apis;

import static net.evmodder.evmod.compat.MinecraftCompat.sendOverlay;

import java.util.Arrays;
import java.util.HashSet;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.MapColor.Brightness;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

public abstract class MapColorUtils{
	public static final boolean isSemiTransparent(final byte[] colors){
		assert colors != null && colors.length == 128*128;
		boolean trans = false, notTrans = false, t;
		for(byte b : colors){t = (0<=b && b<=3); trans |= t; notTrans |= !t;}
		return trans && notTrans;
	}
	// Asked per hung map per frame, and a scan reads all 16384 pixels: kept until the server resends the map.
	private static final WeakHashMap<MapItemSavedData, Boolean> semiTransparentMaps = new WeakHashMap<>();
	public static final boolean isSemiTransparent(final MapItemSavedData state){
		return semiTransparentMaps.computeIfAbsent(state, s -> isSemiTransparent(s.colors));
	}
	public static final void imageChanged(final MapItemSavedData state){semiTransparentMaps.remove(state);}  // Accessed by: MixinClientPacketListenerMaps
	public static final UUID FULLY_TRANSPARENT_COLORS_ID;
	static{
		final MapItemSavedData ms = MapItemSavedData.createForClient((byte)0, true, null);
		ms.colors = new byte[128*128];
		FULLY_TRANSPARENT_COLORS_ID = MapGroupUtils.getIdForMapState(ms);
	}
	public static final boolean isFullyTransparent(final byte[] colors){
		assert colors != null && colors.length == 128*128;
		// This is faster apparently (less branching beats short-circuit)
		byte c = 0;
		for(byte b : colors) c |= b;
		return 0<=c && c<=3;
//		for(byte b : colors) if(b<0 || b>3 /*!transparentColors.contains(b)*/) return false;
//		return true;
	}
	public static final boolean isMonoColor(final byte[] colors){
		assert colors != null && colors.length == 128*128;
//		final byte firstColor = colors[0];
//		boolean allSame = true;
//		for(byte b : colors) allSame &= (b==firstColor);
//		return allSame || (0<=c && c<=3);
		final boolean notTransparent = colors[0]<0 || colors[0]>3;
		for(int i=1; i<colors.length; ++i) if(colors[i] != colors[i-1] && (notTransparent || colors[i]<0 || colors[i]>3)) return false;
		return true;
	}
	public static final boolean sameMapExceptForMissingPixels(final byte[] a, final byte[] b){
		for(int i=0; i<a.length; ++i) if(a[i] != b[i] && (b[i]<0 || b[i]>3)) return false;
		return true;
	}

	private static final boolean isCarpetColor(MapColor color){
//		switch(color.id){
//			case ORANGE:
//			case MAGENTA:
//			case YELLOW:
//			case LIME:
//			case PINK:
//			case GRAY:
//			case LIGHT_GRAY:
//			case CYAN:
//			case PURPLE:
//			case BLUE:
//			case BROWN:
//			case GREEN:
//			case RED:
//			case BLACK:
//				return true;
//			default:
//				return false;
//		}
		return (color.id >= 15 && color.id <= 29)
				|| color.id == 8  // Snow/white wool/carpet
				|| color.id == 0  // Also include transparency hmm
		;
	}
	private static final boolean isPistonClearableColor(MapColor color){
		switch(color.id){
			case 2:  // BIRCH
			case 3:  // CANDLE
			case 6:  // IRON
			case 7:  // PLANT
			case 8:  // WHITE
			case 10:  // JUNGLE
			case 11:  // STONE
			case 12:  // WATER
			case 13:  // OAK
			case 14:  // PALE_OAK
			//15-29: // CARPET
			case 30:  // GOLD
			case 34:  // SPRUCE
			case 35:  // NETHER
			case 36:  // CHERRY
			case 37:  // RESIN
			case 48:  // DRIPSTONE
			case 49:  // CLOSED_EYEBLOSSOM
			case 50:  // DECORATED_POT
			case 53:  // CRIMSON_STEM
			case 56:  // WARPED_STEM
			case 61:  // GLOW_LICHEN
				return true;
			default:
				return isCarpetColor(color);
		}
	}
	private static final HashSet<Byte>
			transparentColors = new HashSet<>(),
			waterColors = new HashSet<>(),
			carpetColors = new HashSet<>(),
			pistonColors = new HashSet<>(), pistonNooblineColors = new HashSet<>(),
			northLower = new HashSet<>(),
			northHigher = new HashSet<>();
	static{
		for(int i=0; i<64; ++i){
			MapColor color = MapColor.byId(i);
			if(color.id == /*0*/MapColor.NONE.id){
				transparentColors.add(color.getPackedId(Brightness.LOW));
				transparentColors.add(color.getPackedId(Brightness.NORMAL));
				transparentColors.add(color.getPackedId(Brightness.HIGH));
				pistonColors.add(color.getPackedId(Brightness.LOW));
			}
			if(color.id == /*12*/MapColor.WATER.id){
				waterColors.add(color.getPackedId(Brightness.LOW));
				waterColors.add(color.getPackedId(Brightness.NORMAL));
				waterColors.add(color.getPackedId(Brightness.HIGH));
//				pistonColors.add(color.getRenderColorByte(Brightness.LOW)); // Platform tech for this isn't developed yet
//				pistonColors.add(color.getRenderColorByte(Brightness.NORMAL)); // Platform tech for this isn't developed yet
				pistonColors.add(color.getPackedId(Brightness.HIGH));
				continue;
			}
			if(isCarpetColor(color)){  // Includes transparent colors
				carpetColors.add(color.getPackedId(Brightness.LOW));  // Staircased carpet
				carpetColors.add(color.getPackedId(Brightness.NORMAL));
				carpetColors.add(color.getPackedId(Brightness.HIGH));  // Staircased carpet (or noobline)
			}
			if(isPistonClearableColor(color)){  // Includes carpet and transparent colors
				pistonColors.add(color.getPackedId(Brightness.NORMAL));
				pistonNooblineColors.add(color.getPackedId(Brightness.HIGH));
			}
			northLower.add(color.getPackedId(Brightness.HIGH));
			northHigher.add(color.getPackedId(Brightness.LOW));
		}
//		Main.LOGGER.info("Num transparent colors: "+transparentColors.size());
//		Main.LOGGER.info("Num carpet colors: "+carpetColors.size());
//		Main.LOGGER.info("Num piston colors: "+pistonColors.size());
//		Main.LOGGER.info("Num brighter colors: "+northLower.size());
//		Main.LOGGER.info("Num darker colors: "+northHigher.size());
	}
	public enum Palette{EMPTY, CARPET, PISTON_CLEAR, FULLBLOCK};
	public final record MapColorData(
			Palette palette, int height,
			int uniqueColors, int uniqueColorIds,
			int waterLevels, int numWet,
			int numCarpet, int numStaircase,
			int numTransparent, int numSuppressed,
			boolean noobline){}
	public static final MapColorData getColorData(final byte[] colors){
		assert colors != null && colors.length == 128*128;
		int maxDiffH = 0, numSuppressed = 0;
		Palette palette = Palette.EMPTY;
		boolean staircaseBelowTopRow = false;
		HashSet<Byte> uniqueColors = new HashSet<>(), uniqueColorIds = new HashSet<>();
		for(int x=0; x<128; ++x){
			int h = 0, minH = 0, maxH = 0;
			boolean sameHeightAsTransparent = false;
			for(int y=0; y<128; ++y){
				final byte color = colors[x + y*128];
				final boolean isTransparent = transparentColors.contains(color);
				uniqueColors.add(isTransparent ? 0 : color);
				uniqueColorIds.add((byte)((color&0xFF)/4));
				switch(palette){
					case EMPTY:
						if(isTransparent) break;
						palette = Palette.CARPET;
					case CARPET:
						if(carpetColors.contains(color)) break;
						palette = Palette.PISTON_CLEAR;
					case PISTON_CLEAR:
						if(pistonColors.contains(color)
							|| (pistonNooblineColors.contains(color) && (y==0 || transparentColors.contains(colors[x+(y-1)*128])))) break;
//						MinecraftClient.getInstance().player.sendMessage(Text.literal("First non-piston-clear color: "+x+","+y+"  (id:"+(color&0xFF)/4+")"), true);
						palette = Palette.FULLBLOCK;
					case FULLBLOCK:
				}
				if(isTransparent){h=0; sameHeightAsTransparent=true; continue;}
				else if(northLower.contains(color)){
					if(y==0 || !transparentColors.contains(colors[x+(y-1)*128])) if(++h > maxH) maxH = h;
					sameHeightAsTransparent = false;
				}
				else if(northHigher.contains(color)){
					if(h == 0 && sameHeightAsTransparent) ++numSuppressed;
					else if(--h < minH) minH = h;
					sameHeightAsTransparent = false;
				}
				else continue;
//				if(!staircaseBelowTopRow && y!=0) Main.LOGGER.info("found staircased pixel at "+x+","+y);
				staircaseBelowTopRow |= (y!=0);
			}
			maxDiffH = Math.max(maxDiffH, maxH - minH);
		}
//		Main.LOGGER.info("maxH: "+maxDiffH);

		boolean noobline = false;
		if(maxDiffH == 1 && !staircaseBelowTopRow){--maxDiffH; noobline = true;}

//		final boolean topRowAllBrighter = IntStream.range(0, 128).allMatch(i -> northLower.contains(colors[i]));
//		final boolean secondRowAllBrighter = IntStream.range(128, 256).allMatch(i -> northLower.contains(colors[i]));
//		else if(topRowAllBrighter && !secondRowAllBrighter) noobline = true;
		else if(IntStream.range(0, 128).allMatch(i -> northLower.contains(colors[i])) &&
				!IntStream.range(128, 256).allMatch(i -> northLower.contains(colors[i]))) noobline = true;

		final int numWet = (int)IntStream.range(0, colors.length).filter(i -> waterColors.contains(colors[i])).count();
		final int waterLevels = numWet == 0 ? 0 : (int)IntStream.range(0, colors.length).filter(i -> waterColors.contains(colors[i]))
				.map(i -> colors[i]).distinct().count();
		final int numTransparent = (int)IntStream.range(0, colors.length).filter(i -> transparentColors.contains(colors[i])).count();
		final int numCarpet = (int)IntStream.range(0, colors.length).filter(i -> carpetColors.contains(colors[i])).count() - numTransparent;
		final int percentCarpet = numTransparent == colors.length ? 0 : Math.ceilDiv(numCarpet*100, colors.length-numTransparent);
		if(percentCarpet == 100) palette = Palette.CARPET;

		final int[] staircasedPixels = IntStream.range(0, colors.length)
				.filter(i -> (northLower.contains(colors[i]) || northHigher.contains(colors[i])) && !transparentColors.contains(colors[i])).toArray();
		final int numShaded = staircasedPixels.length;
		if(numShaded > 0 && numShaded < 10){
//			Main.LOGGER.info("numShaded: "+numShaded+", numTransparent: "+numTransparent+", percentStaircase: "+percentStaircase);
			final int j = staircasedPixels[0];
			final int x = j%128, y = j/128;
			sendOverlay(Minecraft.getInstance().player, Component.literal("First staircased pixel: "+x+","+y+"  (id:"+(colors[j]&0xFF)/4+")"));
			final double numShadedAtTop = Arrays.stream(staircasedPixels).filter(i -> i<128).count();
			if(numShadedAtTop/numShaded > .8) noobline = true;  // If 80%+ of the shading is only the top row, consider it a noobline
		}

		// Note: Disgusting hack, adding 999 to mark as % vs px. Decoded in TooltipMapLoreMetadata
		return new MapColorData(palette, maxDiffH, uniqueColors.size(), uniqueColorIds.size(), waterLevels, numWet, numCarpet, numShaded, numTransparent, numSuppressed, noobline);
	}
}