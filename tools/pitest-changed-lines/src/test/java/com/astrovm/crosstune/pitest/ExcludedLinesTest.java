package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * The exclusions that name a line, held to the app's code on it. A merge or an edit above moves a line, and the
 * exclusion then leaves out the wrong mutant and keeps the right one, with no other test failing.
 */
public class ExcludedLinesTest {

    /** Each excluded line: the file, the line, and code that's on it. */
    private static final String[][] LINES = {
        {"ShazamSignature.kt", "76", "if (processed >= DELAY) pickPeaks("},
        {"ShazamSignature.kt", "90", "for (k in 10..1014)"},
        {"SongNames.kt", "889", "if (ours.size <= theirs.size) ours to theirs"},
        {"SungTiming.kt", "368", "chain.getOrNull(k - 1), chain.getOrNull(k + 1)"},
        {"SungTiming.kt", "453", "for (i in 1..n) for (j in 1..m)"},
        {"SungTiming.kt", "589", "for (i in 1..heard.length)"},
        {"SungTiming.kt", "592", "for (j in 1..written.length)"},
        {"MetadataParsers.kt", "441", "spotifyPageSeparators.maxOf { page.lastIndexOf(it) }.takeIf { it > 0 }"},
        {"MetadataParsers.kt", "663", "artistSeparator(title).takeIf { it > 0 }"},
        {"MetadataParsers.kt", "665", "first.indexOfFirst(::japanese).takeIf { it > 0 }"},
        {"Chords.kt", "412", "distance < bestDistance - JTOTAL_TIE_DISTANCE"},
        {"Chords.kt", "414", "start > bestStart + JTOTAL_TIE_DISTANCE"},
        {"Chords.kt", "883", "for (at in start + 1 until end) offsets[at]"},
        {"Chords.kt", "933", "if (letter in '！'..'～')"},
        {"SungWords.kt", "131", "val (file, heard) = recording.use {"},
        {"LyricsFinder.kt", "390", "letter.code > 0x7F && letter.isLetter()"},
        {"LyricsFinder.kt", "405", "written.first().isUpperCase() -> replaceFirstChar(Char::uppercaseChar)"},
        {"Readings.kt", "685", "while (i < pieces.size && j < theirs.size)"},
        {"Readings.kt", "688", "if (a.last().end < b.last().end) a += pieces[i++]"},
        {"Readings.kt", "806", "(maxOf(0, at - longest + 1)..at)"},
        {"Readings.kt", "833", "tokens.first { at < it.position + it.surface.length }"},
        {"Readings.kt", "855", "val longest = modern.maxOf { it.length }"},
        {"Readings.kt", "899", "start <= change && change < ends[i]"},
        {"Readings.kt", "985","val there = spelling.getOrElse(at) { ' ' }"},
        {"Readings.kt", "988", "kana == 'ー' && out.isNotEmpty()"},
        {"Readings.kt", "1010", "while (i < ours.size && j < theirs.size)"},
        {"Readings.kt", "1015", "if (a.last().end < b.last().end) a += ours[i++]"},
        {"Readings.kt", "1137", "val cut = reading.end - at - (part.text.length - rest.text.length)"},
        {"Readings.kt", "1142", "if (rest.text.isNotEmpty()) out += rest"},
        {"Readings.kt", "1871", "over.length > 1 && over.last() == 'れ' && after == 'る'"},
        {"Readings.kt", "1989", "stem.surface.length > 1 && stem.surface.last() == 'し'"},
        {"Readings.kt", "2128", "line.indexOf(kanji, it + 1).takeIf { at -> at >= 0 }"},
        {"Readings.kt", "2731", "fun isKana(c: Char) = c in 'ぁ'..'ゟ' || c in '゠'..'ヿ'"},
        {"Readings.kt", "2873","ends.getOrElse(i - 1) { \"\" }"},
        // The matcher's lines on main. Their pairs with PR #1335's matcher are in that file, not this checkout.
        {"ExactMatcher.kt", "2558", "row.name.none { it.isLetter() && it.code > 0x7f }"},
        {"ExactMatcher.kt", "2749", "letters.any { it.code > 0x7f }"},
        {"ExactMatcher.kt", "2059", "search.names.lengthsMs.minOfOrNull"},
        {"ExactMatcher.kt", "1708", "if (live || !names.appleFound) return emptySet()"},
        {"ExactMatcher.kt", "1711", "if (primary != null && group.size > 1)"},
        {"ExactMatcher.kt", "1718", "first.takeIf { group.size > 1"},
        {"ExactMatcher.kt", "2377", "deezerArtistId(first) ?: return emptyList()"},
        {"ExactMatcher.kt", "2125", "if (start < 1 || !isPatternSpace(this[start - 1])"},
        {"ExactMatcher.kt", "1271", "if (videoNamesDifferentEdition(row.name, names)) return false"},
    };

    @Test
    public void eachLineAnExclusionNamesHoldsTheCodeItWasWrittenFor() throws IOException {
        Path app = Path.of(System.getProperty("appSources"));
        List<String> moved = new ArrayList<>();
        for (String[] line : LINES) {
            List<String> code = Files.readAllLines(app.resolve(line[0]));
            int at = Integer.parseInt(line[1]);
            if (at > code.size() || !code.get(at - 1).contains(line[2])) moved.add(line[0] + ":" + at);
        }
        assertEquals(List.of(), moved);
    }

    @Test
    public void everyLineAnExclusionNamesIsInTheTable() throws IOException {
        String exclusions = Files.readString(Path.of("src/main/java/com/astrovm/crosstune/pitest/AppMutationExclusions.java"));
        Set<String> held = new HashSet<>();
        for (String[] line : LINES) held.add(line[1]);
        // PR #1335's matcher's lines, in its own version of the file.
        Set<String> otherMatcher = Set.of("2407", "2599", "1905", "2225", "1971", "1111");
        Matcher named = Pattern.compile("(?:getLineNumber\\(\\) ==|line ==) (\\d+)").matcher(exclusions);
        List<String> unheld = new ArrayList<>();
        int found = 0;
        while (named.find()) {
            found++;
            if (!held.contains(named.group(1)) && !otherMatcher.contains(named.group(1))) unheld.add(named.group(1));
        }
        assertEquals(List.of(), unheld);
        assertEquals(LINES.length + otherMatcher.size(), found);
    }
}
