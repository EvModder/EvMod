package net.evmodder.evmod.apis;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import net.evmodder.evmod.Main;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

public abstract class MapRelationUtils{
	private static final String SMALL_CAPITALS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘꞯʀꜱᴛᴜᴠᴡxʏᴢ";  // a-z by index; Unicode has no small capital x
	/** Name text as it is compared and parsed: compatibility characters (styled, fullwidth, circled or superscript
	 * letters and digits) become their plain forms, the decimal digits of any script become ASCII, and small capitals
	 * (which Unicode counts as letters of their own) become lowercase. */
	public static final String canonicalName(final String name){
		if(name.chars().allMatch(c -> c < 0x80)) return name;
		final String nfkc = Normalizer.normalize(name, Normalizer.Form.NFKC);
		StringBuilder ascii = null;
		for(int i=0; i<nfkc.length();){
			final int cp = nfkc.codePointAt(i), digit = cp > '9' ? Character.digit(cp, 10) : -1;
			final int letter = cp < 0x80 ? -1 : SMALL_CAPITALS.indexOf(cp);
			final int plain = digit != -1 ? '0'+digit : letter != -1 ? 'a'+letter : -1;
			if(plain != -1 && ascii == null) ascii = new StringBuilder(nfkc.length()).append(nfkc, 0, i);
			if(ascii != null) ascii.appendCodePoint(plain != -1 ? plain : cp);
			i += Character.charCount(cp);
		}
		return ascii == null ? nfkc : ascii.toString();
	}

	public static final int commonPrefixLen(String a, String b){
		int i=0; while(i<a.length() && i<b.length() && a.charAt(i) == b.charAt(i)) ++i;
		if(i > 0 && Character.isHighSurrogate(a.charAt(i-1))) --i;  // Never split a character
		return i;
	}
	public static final int commonSuffixLen(String a, String b){
		int i=0; while(a.length()-i > 0 && b.length()-i > 0 && a.charAt(a.length()-i-1) == b.charAt(b.length()-i-1)) ++i;
		if(i > 0 && Character.isLowSurrogate(a.charAt(a.length()-i))) --i;  // Never split a character
		return i;
	}
	/** {@code cut}, a name cut down from the canonical form of {@code raw}, in the characters {@code raw} was written
	 * with: the start and the end of {@code cut} are swapped for the pieces of {@code raw} they came from. A piece with
	 * no exact counterpart in {@code raw} (e.g. a character the cut went through) stays canonical. */
	public static final String asWritten(final String raw, final String cut){
		final String canonical = canonicalName(raw);
		if(canonical.equals(raw)) return cut;
		final int head = commonPrefixLen(cut, canonical), tail = Math.min(commonSuffixLen(cut, canonical), cut.length()-head);
		final String cutHead = cut.substring(0, head), cutTail = cut.substring(cut.length()-tail);
		final int[] bounds = IntStream.rangeClosed(0, raw.codePointCount(0, raw.length())).map(i -> raw.offsetByCodePoints(0, i)).toArray();
		final String rawHead = Arrays.stream(bounds).mapToObj(end -> raw.substring(0, end))
				.filter(piece -> canonicalName(piece).equals(cutHead)).findFirst().orElse(cutHead);
		final String rawTail = IntStream.iterate(bounds.length-1, i -> i >= 0, i -> i-1).mapToObj(i -> raw.substring(bounds[i]))
				.filter(piece -> canonicalName(piece).equals(cutTail)).findFirst().orElse(cutTail);
		return rawHead + cut.substring(head, cut.length()-tail) + rawTail;
	}

	// Relating maps parses each name once per other map it is compared with, and parsing runs several regexes: a wall of
	// a thousand maps took seconds. Each name is parsed once instead, up to a bound so the memo cannot grow without limit.
	private static final int MAX_MEMOIZED_NAMES = 1 << 15;
	private static final <V> V memoized(final ConcurrentHashMap<String, V> memo, final String name, final Function<String, V> parse){
		final V cached = memo.get(name);
		if(cached != null) return cached;
		if(memo.size() >= MAX_MEMOIZED_NAMES) memo.clear();
		final V parsed = parse.apply(name);
		memo.put(name, parsed);
		return parsed;
	}
	/** Where the number starts in A1 notation, or -1 if the position is not a letter/number pair. */
	public static int get2dPosCut(final String pos){
		int cut = 0;
		while(cut < pos.length() && pos.charAt(cut) >= 'A' && pos.charAt(cut) <= 'Z') ++cut;
		if(cut == 0 || cut == pos.length()) return -1;
		return pos.chars().skip(cut).allMatch(c -> c >= '0' && c <= '9') ? cut : -1;
	}
	private static final String normalizeCornerGlyphs(final String pos){
		StringBuilder normalized = null;
		for(int i=0; i<pos.length(); ++i){
			final String corner = switch(pos.charAt(i)){
				case '┌', '┍', '┎', '┏', '╒', '╓', '╔', '╭', '⌈', '⌜', '⎡', '⸢' -> "TL";
				case '┐', '┑', '┒', '┓', '╕', '╖', '╗', '╮', '⌉', '⌝', '⎤', '⸣' -> "TR";
				case '└', '┕', '┖', '┗', '╘', '╙', '╚', '╰', '⌊', '⌞', '⎣', '⸤' -> "BL";
				case '┘', '┙', '┚', '┛', '╛', '╜', '╝', '╯', '⌋', '⌟', '⎦', '⸥' -> "BR";
				default -> null;
			};
			if(corner == null){if(normalized != null) normalized.append(pos.charAt(i));}
			else{
				if(normalized == null) normalized = new StringBuilder(pos.length()+1).append(pos, 0, i);
				normalized.append(corner);
			}
		}
		return normalized == null ? pos : normalized.toString();
	}

	private static final Pattern POS_SEPARATORS = Pattern.compile("[^-\\p{IsAlphabetic}\\p{IsDigit}]+");
	private static final Pattern POS_DASH = Pattern.compile("(?<=[\\d\\p{L}])-(?=\\d)");
	private static final Pattern ADJACENT_LETTERS = Pattern.compile("([^0-9 ])(?=[^0-9 ])");
	public static final String simplifyPosStr(String pos){
		pos = Normalizer.normalize(pos, Normalizer.Form.NFKD).toUpperCase();
		pos = normalizeCornerGlyphs(pos);
		pos = POS_SEPARATORS.matcher(pos).replaceAll(" ").trim();
		pos = switch(pos){case "NW" -> "TL"; case "NE" -> "TR"; case "SW" -> "BL"; case "SE" -> "BR"; default -> pos;};
		pos = POS_DASH.matcher(pos).replaceAll(" ");  // e.g., "5-4" == "5,4" == "5 4", "A-4" == "A 4"
		pos = pos.replace("TOP", "T").replace("BOTTOM", "B").replace("LEFT", "L").replace("RIGHT", "R").replace("MIDDLE", "M");
		pos = pos.replace("UP", "T").replace("DOWN", "B");
		pos = pos.replace("FIRST", "0").replace("SECOND", "1").replace("ONE", "0").replace("TWO", "1");
//		pos = pos.replaceAll("(?i)[^a-zA-Z0-9](?:by) [a-zA-Z0-9_]+[^a-zA-Z0-9 ]?$", "").trim(); // Author attribution
		return ADJACENT_LETTERS.matcher(pos).replaceAll("$1 ");
	}
	public static final boolean isValidPosStr(String posStr){
		return !posStr.isBlank() && posStr.split(" ").length <= 2;
	}

	/*public static final boolean areMapNamesRelated(final String name1, final String name2){
		if(name1 == null && name2 == null) return true;
		if(name1 == null || name2 == null) return false;
		if(name1.equals(name2)) return true;
		final int a = AdjacentMapUtils.commonPrefixLen(name1, name2);
		final int b = AdjacentMapUtils.commonSuffixLen(name1, name2);
		final boolean name1ValidPos = isValidPosStr(simplifyPosStr(name1.substring(a, name1.length()-b)));
		final boolean name2ValidPos = isValidPosStr(simplifyPosStr(name2.substring(a, name2.length()-b)));
		return name1ValidPos && name2ValidPos;
	}*/

	public static final int adjacentEdgeScore(final byte[] tl, final byte[] br, boolean lr_tb){
		if(tl == null || br == null || tl.length != br.length || tl.length != 16384){
			Main.LOGGER.error("AdjacentMapUtils: input byte[] arrays are invalid! Expected non-null, length=128x128");
			return -1;
		}
		int score = 0;
		boolean lastAcross = true, lastUp = true, lastDown = true;
		final int incr = lr_tb ? 128 : 1, tlStart = lr_tb ? 127 : tl.length-128;
		final int tlEnd = tl.length - tlStart;
		byte lastBrColor = -1;
		for(int i=0; i<tlEnd; i+=incr){
			// Score of [0,3] per pixel
			final boolean sameAcross = tl[i+tlStart] == br[i];
			final boolean sameUp = i > 0 && tl[i+tlStart] == br[i-incr];
			final boolean sameDown = i+incr < tl.length && tl[i+tlStart] == br[i+incr];
			if(sameAcross || sameUp || sameDown){
				score += 1;
				if(br[i] != lastBrColor && ((sameAcross && lastAcross) || (sameUp && lastUp) || (sameDown && lastDown))) score += 2;
			}
			lastBrColor = br[i];
			lastAcross = sameAcross; lastUp = sameUp; lastDown = sameDown;
		}
		return score;  // Maximum score = 3*128 = 384
	}

	private static final String attribPrefixRegex = "(?:made|drawn|art|created|recreated|mapped|map)";
	private static final String byAttribRegex = "(?:(?:"+attribPrefixRegex+")\\s+by|(?<!\\smade\\s)(?<!\\sdrawn\\s)(?<!\\sart\\s)"
			+"(?<!\\screated\\s)(?<!\\srecreated\\s)(?<!\\smapped\\s)(?<!\\smap\\s)by)(?>:?)(?![\\p{L}\\p{N}_])";
	private static final String attribRegex = "(?:(?<=\\s)(?:"+byAttribRegex+"|-(?:\\s*"+byAttribRegex+")?))";
	private static final String posStrRegex = "(?:\\d+(?:[^0-9]+\\d+)?|\\p{L}\\d+|(?<!\\p{L})(?:TL|TR|BL|BR|ML|MR|MM|TM|BM|NW|NE|SW|SE|"
			+"[┌┍┎┏╒╓╔╭⌈⌜⎡⸢┐┑┒┓╕╖╗╮⌉⌝⎤⸣└┕┖┗╘╙╚╰⌊⌞⎣⸤┘┙┚┛╛╜╝╯⌋⌟⎦⸥])(?!\\p{L}))";
	private static final String nameRegex = "(?:\\s*(?>(?=[^\\s,&/]*[\\p{L}_])[^\\s,&/]+)\\s*)";  // Needs a letter: "- 4" is a position.
	private static final String nameSep = "(?:,|,?\\s*&|,?\\s*and|/)";
	private static final String nameListRegex = nameRegex+"(?:"+nameSep+nameRegex+")*";
	private static final Pattern artistAfterPosPattern = Pattern.compile(
			"^(.*?(?:"+posStrRegex+").*?)"+attribRegex+nameListRegex+"(.*)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern artistBeforePosPattern = Pattern.compile(
			"^(.*)"+attribRegex+nameListRegex+"(.*?(?:"+posStrRegex+").*)$", Pattern.CASE_INSENSITIVE);
	/** The name as written, without its artist attribution: for showing or saving a name, not for measuring positions in it. */
	public static final String removeByArtistAsWritten(final String name){
		final String noArtist = artistAfterPosPattern.matcher(name).replaceFirst("$1$2");
		return artistBeforePosPattern.matcher(noArtist).replaceFirst("$1$2").stripTrailing();
	}
	private static final ConcurrentHashMap<String, String> namesWithoutArtist = new ConcurrentHashMap<>();
	public static final String removeByArtist(final String name){
		return memoized(namesWithoutArtist, name, n -> removeByArtistAsWritten(canonicalName(n)));
	}

	// A titled series needs a shared label on one side of N/M. With no label, require an
	// explicit artist and the same separator between the index and title (e.g. "1/4 ~ Title by Artist").
	private record SeriesKey(int total, String artist, boolean prefix, String label, String work){
		boolean matches(final SeriesKey other){
			if(other == null || total != other.total || prefix != other.prefix || !artist.equals(other.artist) || !label.equals(other.label)) return false;
			if(Objects.equals(work, other.work)) return true;
			if(work == null || other.work == null || Math.abs(work.length()-other.work.length()) > 1) return false;
			// Tolerate one typo in the final word. Keep short qualifiers and version numbers distinct.
			final int start = work.lastIndexOf(' ')+1;
			if(start == 0 || start != other.work.lastIndexOf(' ')+1 || Math.min(work.length(), other.work.length())-start < 4) return false;
			final int common = commonPrefixLen(work, other.work);
			if(common <= start || common + commonSuffixLen(work, other.work) < Math.max(work.length(), other.work.length())-1) return false;
			return work.substring(start).codePoints().allMatch(Character::isLetter)
					&& other.work.substring(start).codePoints().allMatch(Character::isLetter);
		}
	}
	private record SeriesTile(int number, SeriesKey prefix, SeriesKey suffix, String title){
		boolean matches(SeriesKey key){return key.matches(prefix) || key.matches(suffix);}
		SeriesKey sharedKey(final SeriesTile other){
			if(suffix != null && suffix.work != null && other.suffix != null && suffix.label.equals(other.suffix.label)){
				return suffix.matches(other.suffix) ? suffix : null;
			}
			if(prefix != null && prefix.equals(other.prefix)) return prefix;
			return suffix != null && suffix.equals(other.suffix) ? suffix : null;
		}
	}
	private static final Pattern SERIES_INDEX = Pattern.compile("(?<![\\p{L}\\d/.])(\\d{1,6})(?:\\s*/\\s*|\\s+of\\s+)(\\d{1,6})(?![\\p{L}\\d/.])",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern SERIES_ARTIST = Pattern.compile("(?<=\\s)"+byAttribRegex+nameListRegex, Pattern.CASE_INSENSITIVE);
	private static final Pattern SERIES_CREDIT = Pattern.compile("("+nameListRegex+")\\s*(?:\\(([^()]*)\\)?)?|\\[.+\\]|\\(by:?.+\\)", Pattern.CASE_INSENSITIVE);
	private static final Pattern WORK_DASHES = Pattern.compile("[-–—]");
	private static final ConcurrentHashMap<String, Optional<SeriesTile>> seriesTiles = new ConcurrentHashMap<>();
	private static final String SEPARATORS = "-–—:|~";
	private static final String stripSeparator(final String text, final boolean leading){
		if(text.isEmpty() || SEPARATORS.indexOf(text.charAt(leading ? 0 : text.length()-1)) == -1) return text;
		return leading ? text.substring(1).stripLeading() : text.substring(0, text.length()-1).stripTrailing();
	}
	private static final SeriesKey seriesKey(int total, String artist, boolean prefix, String label, String title){
		if(title.isEmpty()) return null;
		if(label.isEmpty() && !artist.isEmpty()){
			final char separator = title.charAt(prefix ? 0 : title.length()-1);
			if(SEPARATORS.indexOf(separator) != -1) return new SeriesKey(total, artist, prefix, String.valueOf(separator), null);
		}
		if(label.codePoints().noneMatch(Character::isLetterOrDigit)) return null;
		// A trailing handle can credit many works of the same size. It can still be a tile title when the prefix matches.
		if(!prefix && artist.isEmpty()){
			final String credit = stripSeparator(label, true);
			final Matcher match = SERIES_CREDIT.matcher(credit);
			if(match.matches()){
				final String work = WORK_DASHES.matcher(stripSeparator(title, false)).replaceAll("").toLowerCase(Locale.ROOT);
				if(work.codePoints().noneMatch(Character::isLetterOrDigit)) return null;
				if(match.group(2) == null) return new SeriesKey(total, artist, false, credit, work);
				return new SeriesKey(total, artist, false, match.group(1).strip(), work+" ("+match.group(2)+")");
			}
		}
		return new SeriesKey(total, artist, prefix, label, null);
	}
	private static final Optional<SeriesTile> parseSeriesTile(final String rawName){
		final String name = canonicalName(rawName);
		final Matcher m = SERIES_INDEX.matcher(name);
		if(!m.find()) return Optional.empty();
		final int number = Integer.parseInt(m.group(1)), total = Integer.parseInt(m.group(2));
		final int start = m.start(), end = m.end();
		if(total < 2 || number == 0 || number > total || m.find()) return Optional.empty();
		String before = name.substring(0, start).strip(), after = name.substring(end).strip();
		// Unlike ordinary map names, "- word" after the index may be the title, not an artist.
		final Matcher attribution = SERIES_ARTIST.matcher(name);
		String artist = "";
		if(attribution.find()){
			artist = attribution.group().strip();
			if(attribution.end() <= start) before = (name.substring(0, attribution.start())+name.substring(attribution.end(), start)).strip();
			else if(attribution.start() >= end){
				after = (name.substring(end, attribution.start())+name.substring(attribution.end())).strip();
				if(attribution.end() == name.length()) after = stripSeparator(after, false);
			}
			else return Optional.empty();
		}
		if(!before.isEmpty() && !after.isEmpty()){
			final int bracket = "([{<".indexOf(before.charAt(before.length()-1));
			if(bracket != -1 && ")]}>".charAt(bracket) == after.charAt(0)){
				before = before.substring(0, before.length()-1).stripTrailing();
				after = after.substring(1).stripLeading();
			}
		}
		final SeriesKey prefix = seriesKey(total, artist, true, before, after), suffix = seriesKey(total, artist, false, after, before);
		if(prefix == null && suffix == null) return Optional.empty();
		final String title = (stripSeparator(before, false)+" "+stripSeparator(after, true)).strip();
		return Optional.of(new SeriesTile(number, prefix, suffix, title));
	}
	private static final SeriesTile seriesTile(final String name){return memoized(seriesTiles, name, MapRelationUtils::parseSeriesTile).orElse(null);}

	public record RelatedMapsData(int prefixLen, int suffixLen, List<Integer> slots, SeriesKey series, int nextSeriesSlot){
		public RelatedMapsData(int prefixLen, int suffixLen, List<Integer> slots){this(prefixLen, suffixLen, slots, null, -1);}
		public int seriesTotal(){return series == null ? -1 : series.total;}
		public boolean sameSeries(final RelatedMapsData other){return series == null ? other.series == null : series.matches(other.series);}
		public String seriesTitle(final String name){return seriesTile(name).title;}
		public boolean fits(final String name){
			if(series == null) return prefixLen+suffixLen <= removeByArtist(name).length();
			final SeriesTile tile = seriesTile(name);
			return tile != null && tile.matches(series);
		}
		public String posStr(final String name){
			if(series != null){
				final SeriesTile tile = seriesTile(name);
				return tile != null && tile.matches(series) ? String.valueOf(tile.number) : "";
			}
			if(prefixLen == -1) return name;
			final String plain = removeByArtist(name);
			return prefixLen+suffixLen > plain.length() ? "" : simplifyPosStr(plain.substring(prefixLen, plain.length()-suffixLen));
		}
	}

	public static final boolean isMapArtWithCount(final ItemStack stack, final int count){
		return stack.getCount() == count && stack.getItem() == Items.FILLED_MAP;
	}
	private static final boolean differentLockedState(final Boolean locked, final ItemStack item, final Level world){
		if(locked == null) return false;
		final MapId mapId = item.get(DataComponents.MAP_ID);
		if(mapId == null) return false;
		final MapItemSavedData state = world.getMapData(mapId);
		return state != null && state.locked != locked;
	}
	private static final List<Integer> getRelatedMapSlotsForBounds(final List<ItemStack> slots, final String sourceName,
			final int prefixLen, final int suffixLen, final int originalPrefixLen, final int originalSuffixLen,
			final int count, final Boolean locked, final Level world,
			final List<Integer> relatedMapSlots, final boolean rejectInvalidPos, final boolean warnOnMismatch){
		final String sourcePosStr = simplifyPosStr(sourceName.substring(prefixLen, sourceName.length()-suffixLen));
		final boolean sourcePosIs2d = sourcePosStr.indexOf(' ') != -1;
		final boolean validateOriginalBounds = originalPrefixLen != -1;
		final boolean originalSourcePosIs2d = validateOriginalBounds && simplifyPosStr(
				sourceName.substring(originalPrefixLen, sourceName.length()-originalSuffixLen)).indexOf(' ') != -1;
		final Iterator<ItemStack> it = slots.iterator();
		for(int i=0; i<slots.size(); ++i){
			final ItemStack item = it.next();
			final Component nameText = item.getCustomName();
			if(!isMapArtWithCount(item, count) || nameText == null) continue;
			if(differentLockedState(locked, item, world)) continue;

			final String name = nameText.getString();
			if(name == null) continue;
			final String name2 = removeByArtist(name);
			if(name2.equals(sourceName)) continue;
			if(validateOriginalBounds && name2.length() >= originalPrefixLen+originalSuffixLen+1
					&& sourceName.regionMatches(0, name2, 0, originalPrefixLen) && sourceName.regionMatches(
							sourceName.length()-originalSuffixLen, name2, name2.length()-originalSuffixLen, originalSuffixLen)){
				final String originalPosStr = simplifyPosStr(name2.substring(originalPrefixLen, name2.length()-originalSuffixLen));
				if(isValidPosStr(originalPosStr) && (originalPosStr.indexOf(' ') != -1) != originalSourcePosIs2d) return null;
			}
			if(name2.length() < prefixLen+suffixLen+1) continue;
			if(!sourceName.regionMatches(0, name2, 0, prefixLen) || !sourceName.regionMatches(
					sourceName.length()-suffixLen, name2, name2.length()-suffixLen, suffixLen)) continue;
			final String posStr = simplifyPosStr(name2.substring(prefixLen, name2.length()-suffixLen));
			if(!isValidPosStr(posStr)){
				if(rejectInvalidPos) return null;
				continue;
			}
			if((posStr.indexOf(' ') != -1) != sourcePosIs2d){
				if(warnOnMismatch) Main.LOGGER.warn("MapAdjUtil: mismatched pos data: "+name2);
				return null;
			}
			relatedMapSlots.add(i);
		}
		return relatedMapSlots;
	}
	// Output inclues input map
	public static final RelatedMapsData getRelatedMapsByName(final List<ItemStack> slots, final String sourceName,
			final int count, final Boolean locked, final Level world){
//		Main.LOGGER.info("MapAdjUtil: getRelatedMapsByName() called, sourceName="+sourceName);
		List<Integer> relatedMapSlots = new ArrayList<>();
		if(sourceName == null) return new RelatedMapsData(-1, -1, relatedMapSlots);
		final String sourceName2 = removeByArtist(sourceName);
//		Main.LOGGER.info("MapAdjUtil: getRelatedMapsByName() called, sourceName2="+sourceName2);

		int prefixLen = -1, suffixLen = -1;
		int minValidPrefixLen = sourceName2.length(), minValidSuffixLen = sourceName2.length();
//		for(int f=0; f<=(count==1 ? 36 : 9); ++f){
//			final int i = (f+27)%37 + 9; // Hotbar+Offhand [36->45], then Inv [9->35]
		Iterator<ItemStack> it = slots.iterator();
		for(int i=0; i<slots.size(); ++i){
			final ItemStack item = it.next();
			final Component nameText = item.getCustomName();
			if(nameText == null || !isMapArtWithCount(item, count)) continue;
			if(differentLockedState(locked, item, world)) continue;

			final String name = nameText.getString();
			if(name == null) continue;
			if(name.equals(sourceName)){relatedMapSlots.add(i); continue;}
//			final String nameMinusArtist = removeByArtist(name);
			final String name2 = removeByArtist(name);
//			if(nameMinusArtist.equals(sourceNameMinusArtist)){relatedMapSlots.add(i); continue;}

			//if(item.equals(prevMap)) continue;
			int a = commonPrefixLen(sourceName2, name2), b = commonSuffixLen(sourceName2, name2);
			int o = a-(Math.min(name2.length(), sourceName2.length())-b);
			if(o>0){a-=o; b-=o;}  //Handle special case: "a 11/x"+"a 111/x", a=len(a 11)=4,b=len(11/x)=4,o=2 => a=len(a ),b=len(/x)
			final int rawPrefixLen = a, rawSuffixLen = b;
			//if(a == 0 && b == 0) continue; // No shared prefix/suffix
//			Main.LOGGER.info("MapAdjUtil: map"+i+" prefixLen|suffixLen: "+a+"|"+b);
			if(prefixLen == a && suffixLen == b) continue;  // No change to prefix/suffix
			//Main.LOGGER.info("MapAdjUtil: map"+i+" prefixLen|suffixLen: "+a+"|"+b);
			final String posStr = simplifyPosStr(name2.substring(a, name2.length()-b));
			final String sourcePosStr = simplifyPosStr(sourceName2.substring(a, sourceName2.length()-b));
			//if(posStr.isBlank()) Main.LOGGER.info("Empty posStr for name in slot "+i+": "+name2+", prefix/suffix: "+a+"/"+b);
			final boolean validMatchingPosStrs = isValidPosStr(posStr) && isValidPosStr(sourcePosStr) && 
					(posStr.indexOf(' ') != -1) == (sourcePosStr.indexOf(' ') != -1);
			final boolean keepFullNumberPrefix = validMatchingPosStrs && posStr.charAt(0) >= '0' && posStr.charAt(0) <= '9';
			final boolean keepFullNumberSuffix = validMatchingPosStrs && posStr.charAt(posStr.length()-1) >= '0' && posStr.charAt(posStr.length()-1) <= '9';
			if(validMatchingPosStrs){
				if(keepFullNumberPrefix) while(a > 0 && name2.charAt(a-1) >= '0' && name2.charAt(a-1) <= '9') --a;
				if(keepFullNumberSuffix) while(b > 0 && name2.charAt(name2.length()-b) >= '0' && name2.charAt(name2.length()-b) <= '9') --b;
				minValidPrefixLen = Math.min(minValidPrefixLen, a);
				minValidSuffixLen = Math.min(minValidSuffixLen, b);
			}
//			Main.LOGGER.info("slot: "+i+ ", posStr: "+posStr+", sourcePosStr: "+sourcePosStr+", bothValid: "+validMatchingPosStrs);
			if(prefixLen == -1 && suffixLen == -1){  // Prefix/suffix not yet determined
				if(validMatchingPosStrs){prefixLen = rawPrefixLen; suffixLen = rawSuffixLen;}
				else if(a != 0 || b != 0)
					Main.LOGGER.debug("MapAdjUtil: found matching prefix/suffix ("+a+"/"+b+"), but invalid PosStr: "+name2.substring(a, name2.length()-b));
				continue;
			}
			if(validMatchingPosStrs){
				// Expand both ends for a containing position, otherwise only to keep a number intact.
				final boolean containsOld = a <= prefixLen && b <= suffixLen;
				if(containsOld || keepFullNumberPrefix) prefixLen = Math.min(prefixLen, a);
				if(containsOld || keepFullNumberSuffix) suffixLen = Math.min(suffixLen, b);
			}
			if(a+b > prefixLen+suffixLen && !isValidPosStr(simplifyPosStr(name2.substring(Math.min(a, prefixLen), name2.length()-Math.min(b, suffixLen))))){
				Main.LOGGER.info("MapAdjUtil: increasing prefix/suffix from "+prefixLen+"/"+suffixLen+" to "+a+"/"+b
						+" ("+name2.substring(a, name2.length()-b)+") for name: "+name2);
				prefixLen = a; suffixLen = b;  // Shrink posStr
			}
		}
		if(prefixLen == -1){
			// error:
			if(relatedMapSlots.isEmpty()) Main.LOGGER.warn("MapAdjUtil: no shared prefix/suffix named maps found for name: "+sourceName2);
			// 1x1:
//			if(relatedMapSlots.size() == 1) Main.LOGGER.warn("MapAdjUtil: only one shared prefix/suffix named maps found for name: "+sourceName);
			return new RelatedMapsData(prefixLen, suffixLen, relatedMapSlots);
		}
		final int expandedPrefixLen = Math.min(prefixLen, minValidPrefixLen);
		final int expandedSuffixLen = Math.min(suffixLen, minValidSuffixLen);
		final int sameNameSlotCount = relatedMapSlots.size();
		// On a 2D grid, a single diagonal pair can supply both minima.
		if((expandedPrefixLen != prefixLen || expandedSuffixLen != suffixLen)
				&& isValidPosStr(simplifyPosStr(sourceName2.substring(expandedPrefixLen, sourceName2.length()-expandedSuffixLen)))){
			if(getRelatedMapSlotsForBounds(slots, sourceName2, expandedPrefixLen, expandedSuffixLen, prefixLen, suffixLen,
					count, locked, world, relatedMapSlots, /*rejectInvalidPos=*/true, /*warnOnMismatch=*/false) != null){
				Main.LOGGER.info("MapAdjUtil: expanding position bounds from "+prefixLen+"/"+suffixLen+" to "+expandedPrefixLen+"/"+expandedSuffixLen);
				return new RelatedMapsData(expandedPrefixLen, expandedSuffixLen, relatedMapSlots);
			}
			while(relatedMapSlots.size() > sameNameSlotCount) relatedMapSlots.remove(relatedMapSlots.size()-1);
		}
		final List<Integer> currentRelatedMapSlots = getRelatedMapSlotsForBounds(
				slots, sourceName2, prefixLen, suffixLen, /*originalPrefixLen=*/-1, /*originalSuffixLen=*/-1,
				count, locked, world, relatedMapSlots,
				/*rejectInvalidPos=*/false, /*warnOnMismatch=*/true);
		if(currentRelatedMapSlots == null) return new RelatedMapsData(-1, -1, new ArrayList<>());
		return new RelatedMapsData(prefixLen, suffixLen, currentRelatedMapSlots);
	}

	// Do not use this fallback for automatic removal, bulk moves, or grouping image exports.
	private static final RelatedMapsData getRelatedMapsOrSeries(final List<ItemStack> slots, final String sourceName,
			final int count, final Boolean locked, final Level world, final boolean forExport){
		final RelatedMapsData data = getRelatedMapsByName(slots, sourceName, count, locked, world);
		if(data.prefixLen != -1 || sourceName == null || slots.isEmpty()) return data;
		final SeriesTile source = seriesTile(sourceName);
		if(source == null) return data;
		// A second title for the same number makes the series ambiguous. Identical copies are fine.
		final HashMap<Integer, String> titles = new HashMap<>();
		titles.put(source.number, sourceName);
		final List<Integer> related = new ArrayList<>();
		SeriesKey key = null;
		int next = -1, previous = -1;
		final Iterator<ItemStack> it = slots.iterator();
		for(int i=0; it.hasNext(); ++i){
			final ItemStack item = it.next();
			final Component text = item.getCustomName();
			if(text == null || !isMapArtWithCount(item, count) || differentLockedState(locked, item, world)) continue;
			final String name = text.getString();
			if(name.equals(sourceName)){related.add(i); continue;}
			final SeriesTile tile = seriesTile(name);
			if(tile == null) continue;
			final SeriesKey common = source.sharedKey(tile);
			if(common == null) continue;
			// A spelling variant can guide placement, but must leave the ordinary export group intact.
			if(forExport && common.work != null) return data;
			if(key != null && !key.equals(common)) return data;
			key = common;
			final String other = titles.put(tile.number, name);
			if(other != null && !other.equals(name)) return data;
			if(tile.number == source.number+1 && next == -1) next = i;
			if(tile.number == source.number-1) previous = i;
			related.add(i);
		}
		// The last placed map may have left the hand. A shared key already requires a different tile.
		return key == null ? data : new RelatedMapsData(0, 0, related, key, next != -1 ? next : previous);
	}

	public static final RelatedMapsData getRelatedMapsOrSeries(final List<ItemStack> slots, final String sourceName,
			final int count, final Boolean locked, final Level world){
		return getRelatedMapsOrSeries(slots, sourceName, count, locked, world, /*forExport=*/false);
	}

	public static final RelatedMapsData getRelatedMapsForNameExport(final List<ItemStack> candidates, final String sourceName){
		return getRelatedMapsOrSeries(candidates, sourceName, 1, /*locked=*/null, /*world=*/null, /*forExport=*/true);
	}

	public static final RelatedMapsData getRelatedMapsByName0(final List<ItemStack> slots, final Level world){
		return getRelatedMapsByName0(slots, world, false);
	}
	public static final RelatedMapsData getRelatedMapsByName0(final List<ItemStack> slots, final Level world, final boolean allowSeries){
		assert slots != null && !slots.isEmpty();
		final Component nameText = slots.getFirst().getCustomName();
		final String name = nameText == null ? null : nameText.getString();
		if(name == null) return new RelatedMapsData(-1, -1, new ArrayList<>());
		final MapItemSavedData state = MapItem.getSavedData(slots.getFirst(), world);
		final Boolean locked = state == null ? null : state.locked;
		return allowSeries ? getRelatedMapsOrSeries(slots, name, slots.getFirst().getCount(), locked, world)
				: getRelatedMapsByName(slots, name, slots.getFirst().getCount(), locked, world);
	}
/*
	record PosData2D(boolean isSideways, String minPos2, String maxPos2){}
	record Pos2DPair(String posA1, String posA2, String posB1, String posB2){}

	// For 2D maps, figure out the largest A2/B2 (2nd pos) in the available collection
	private PosData2D getPosData2D(final List<String> posStrs, final boolean isSideways){
		assert posStrs.size() >= 2;
		final boolean hasSpace = posStrs.stream().anyMatch(n -> n.indexOf(' ') != -1);
		final boolean cutMid = !hasSpace && posStrs.stream().allMatch(n -> n.length() == 2); // what about A9->A10 support
		final boolean someSpace = hasSpace && posStrs.stream().anyMatch(n -> n.indexOf(' ') == -1);
		final List<String> pos2s;
		if(cutMid){
			if(isSideways) pos2s = posStrs.stream().map(n -> n.substring(0, 1)).toList();
			else pos2s = posStrs.stream().map(n -> n.substring(1)).toList();
		}
		else if(someSpace){
			final int spaceIdx = !someSpace ? -1 : posStrs.stream().filter(n -> n.indexOf(' ') != -1).findAny().get().indexOf(' ');
			if(posStrs.stream().map(n -> n.indexOf(' ')).anyMatch(i -> i != -1 && i != spaceIdx)){
				Main.LOGGER.warn("MapRestock: getMaxPos2() detected mismatched pos2d spacing");
			}
			if(isSideways) pos2s = posStrs.stream().map(n -> n.substring(0, spaceIdx)).toList();
			else pos2s = posStrs.stream().map(n -> n.substring(spaceIdx + (n.indexOf(' ') == spaceIdx ? 1 : 0))).toList();
		}
		else if(hasSpace){
			if(isSideways) pos2s = posStrs.stream().map(n -> n.substring(0, n.indexOf(' '))).toList();
			else pos2s = posStrs.stream().map(n -> n.substring(n.indexOf(' ')+1)).toList();
		}
		else{
			//Main.LOGGER.warn("MapRestock: getMaxPos2() does not recognize pos '"+posStrs.getFirst()+"' as 2D");
			//pos2s = posStrs.stream();
			return new PosData2D(isSideways, null, null);
		}
		Comparator<String> c = (a, b) -> StringUtils.isNumeric(a) && StringUtils.isNumeric(b) ? Integer.parseInt(a)-Integer.parseInt(b) : a.compareTo(b);
		String min = pos2s.stream().min(c).get();
		String max = pos2s.stream().max(c).get();
		if(min.length() == 1 && !min.matches("[A01TL]")) min = null;
		return new PosData2D(isSideways, min, max);
	}*/

//	public static final RelatedMapsData orderRelatedMaps(RelatedMapsData data){return data;}
}