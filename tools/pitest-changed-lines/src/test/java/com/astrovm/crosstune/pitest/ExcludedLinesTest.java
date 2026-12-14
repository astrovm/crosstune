package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.Test;
import org.pitest.classinfo.ClassName;
import org.pitest.classpath.ClassPath;
import org.pitest.classpath.ClassPathByteArraySource;
import org.pitest.classpath.DirectoryClassPathRoot;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;
import org.pitest.mutationtest.engine.Mutater;
import org.pitest.mutationtest.engine.gregor.config.GregorEngineFactory;

/**
 * The exclusions that name a line, held to the app's code on it. A merge or an edit above moves a line, and the
 * exclusion then leaves out the wrong mutant and keeps the right one, with no other test failing.
 */
public class ExcludedLinesTest {

    /** Each excluded line: the file, the line, and code that's on it. */
    private static final String[][] LINES = {
        {"ShazamSignature.kt", "76", "if (processed >= DELAY) pickPeaks("},
        {"ShazamSignature.kt", "90", "for (k in 10..1014)"},
        {"SmallKanaTokenizer.kt", "326", "val first = maxOf(0, at - known.longestSearch + 1)"},
        {"SmallKanaTokenizer.kt", "310", "val limit = maxOf(0, at - known.longestSearch + 1)"},
        {"SmallKanaTokenizer.kt", "311", "var first = at - 1"},
        {"SmallKanaTokenizer.kt", "312", "while (first > limit && Readings.isKana(text[first - 1])) first--"},
        {"SongNames.kt", "1199", "if (ours.size <= theirs.size) ours to theirs"},
        {"SongNames.kt", "1225", "if (ours.size <= theirs.size) ours to theirs"},
        {"SongNames.kt", "1275", "notes.last().first >= from"},
        {"SongNames.kt", "1329", "private val lastWord = IntArray(tokens.size + 1) { -1 }"},
        {"SongNames.kt", "1330", "private val possessive = IntArray(tokens.size + 1) { -1 }"},
        {"SongNames.kt", "1335", "counts[i + 1] = counts[i] + if (known(i) || languages[i]) 0 else 1"},
        {"SongNames.kt", "1343", "for (at in 0..text.length)"},
        {"SongNames.kt", "1354", "unknown[i + 1] = unknown[i] + if (known(i)) 0 else 1"},
        {"SongNames.kt", "142", "at < end && readsAs(this[at], letter)"},
        {"SongNames.kt", "250", "if (letter.code > 127) return true"},
        {"SongNames.kt", "251", "if (wordStart && letter.lowercaseChar() in \"amorst\") return true"},
        {"SongNames.kt", "252", "wordStart = letter !in 'a'..'z' && letter !in 'A'..'Z' && letter !in '0'..'9'"},
        {"SongNames.kt", "254", "return false"},
        {"SongNames.kt", "325", "if (code < ASCII_END || Character.isWhitespace(code)"},
        {"SongNames.kt", "1026", "for (at in text.indices.reversed()) stop[at]"},
        {"SongNames.kt", "1399", "lead + 2 < end && places[lead + 1]"},
        {"SongNames.kt", "1404", "if (ending <= first || tokens[ending].letters !in NOTE_ENDS) return false"},
        {"SongNames.kt", "1418", "return version > first && versionLabels[version] && languages[first]"},
        {"SongNames.kt", "1722", "if (close < 0) return null"},
        {"SongNames.kt", "1742", "for (at in (firstContent + 1) until lastContent)"},
        {"SongNames.kt", "1754", "for (at in 1 until read.length)"},
        {"SungTiming.kt", "73", "if (letter < '\\u0250')"},
        {"SungTiming.kt", "225", "other.line < placed.line"},
        {"SungTiming.kt", "269", "for (line in lines - 2 downTo 0)"},
        {"SungTiming.kt", "274", "if (sorted[k].line >= line) continue"},
        {"SungTiming.kt", "371", "weights[a] == weights[b] && a < b"},
        {"SungTiming.kt", "380", "chain.getOrNull(k - 1), chain.getOrNull(k + 1)"},
        {"SungTiming.kt", "452", "matchScore(word.text, it) >= MIN_SUPPORT"},
        {"SungTiming.kt", "466", "for (i in 1..n) for (j in 1..m)"},
        {"SungTiming.kt", "516", "abs(best[i][j] - best[i - 1][j - 1] - score[i - 1][j - 1]) < 1e-9"},
        {"SungTiming.kt", "517", "abs(best[i][j] - best[i - 1][j] + SKIP_HEARD) < 1e-9"},
        {"SungTiming.kt", "684", "for (i in 1..heard.length)"},
        {"SungTiming.kt", "687", "for (j in 1..written.length)"},
        {"RadioGarden.kt", "181", "code <= Char.MAX_VALUE.code && Character.isLetter(code)"},
        {"MetadataParsers.kt", "522", "spotifyPageSeparators.maxOf { page.lastIndexOf(it) }.takeIf { it > 0 }"},
        {"MetadataParsers.kt", "749", "artistSeparator(title).takeIf { it > 0 }"},
        {"MetadataParsers.kt", "751", "first.indexOfFirst(::japanese).takeIf { it > 0 }"},
        {"Chords.kt", "412", "distance < bestDistance - JTOTAL_TIE_DISTANCE"},
        {"Chords.kt", "414", "start > bestStart + JTOTAL_TIE_DISTANCE"},
        {"Chords.kt", "883", "for (at in start + 1 until end) offsets[at]"},
        {"Chords.kt", "933", "if (letter in '！'..'～')"},
        {"SungWords.kt", "182", "val (file, heard) = recording.use {"},
        {"LyricsFinder.kt", "548", "letter.code > 0x7F && letter.isLetter()"},
        {"LyricsFinder.kt", "563", "written.first().isUpperCase() -> replaceFirstChar(Char::uppercaseChar)"},
        {"Readings.kt", "808", "if (a.last().end < b.last().end) a += drawn[i++]"},
        {"Readings.kt", "877", "if (kana.any { it !in 'ぁ'..'ゖ' }) return null"},
        {"Readings.kt", "921", "if (it in 'ぁ'..'ゖ') it + KATAKANA_TO_HIRAGANA"},
        {"Readings.kt", "1023", "while (i < pieces.size && j < theirs.size)"},
        {"Readings.kt", "1026", "if (a.last().end < b.last().end) a += pieces[i++]"},
        {"Readings.kt", "1144", "(maxOf(0, at - longest + 1)..at)"},
        {"Readings.kt", "1171", "tokens.first { at < it.position + it.surface.length }"},
        {"Readings.kt", "1237", "start <= change && change < ends[i]"},
        {"Readings.kt", "1324","val there = spelling.getOrElse(at) { ' ' }"},
        {"Readings.kt", "1327", "kana == 'ー' && out.isNotEmpty()"},
        {"Readings.kt", "1349", "while (i < ours.size && j < theirs.size)"},
        {"Readings.kt", "1354", "if (a.last().end < b.last().end) a += ours[i++]"},
        {"Readings.kt", "1498", "val cut = reading.end - at - (part.text.length - rest.text.length)"},
        {"Readings.kt", "1503", "if (rest.text.isNotEmpty()) out += rest"},
        {"Readings.kt", "2205", "at = maxOf(match.end, at + 1)"},
        {"Readings.kt", "3826", "val end = maxOf(afterLongMarks(hira, i + 1), i + 1)"},
        {"Readings.kt", "2862", "over.length > 1 && over.last() == 'れ' && after == 'る'"},
        {"Readings.kt", "2989", "stem.surface.length > 1 && stem.surface.last() == 'し'"},
        {"Readings.kt", "3783", "fun isKana(c: Char) = c in 'ぁ'..'ゟ' || c in '゠'..'ヿ'"},
        {"Readings.kt", "3953","ends.getOrElse(i - 1) { \"\" }"},
        {"ExactMatcher.kt", "3365", "row.name.none { it.isLetter() && it.code > 0x7f }"},
        {"ExactMatcher.kt", "3579", "letters.any { it.code > 0x7f }"},
        {"ExactMatcher.kt", "2764", "search.names.lengthsMs.minOfOrNull"},
        {"ExactMatcher.kt", "2338", "eligible.minOfOrNull { SongNames.artists(it.details.first()).size }"},
        {"ExactMatcher.kt", "2406", "if (live || !names.appleFound) return emptySet()"},
        {"ExactMatcher.kt", "2409", "if (primary != null && group.size > 1)"},
        {"ExactMatcher.kt", "3117", "deezerArtistId(first) ?: return emptyList()"},
        {"ExactMatcher.kt", "2829", "if (start < 1 || !isPatternSpace(this[start - 1])"},
        {"ExactMatcher.kt", "1964", "if (videoNamesDifferentEdition(row.name, names)) return false"},
        {"ExactMatcher.kt", "3428", "if (open < 1 || !title.endsWith(')')) return title"},
        {"FixCenter.kt", "600", "} else if (need == Need.Links) {"},
        {"ExactMatcher.kt", "3429", "if (!title[open - 1].isWhitespace()) return title"},
        {"ExactMatcher.kt", "3431", "if (')' in credit) return title"},
    };

    @Test
    public void eachLineAnExclusionNamesHoldsTheCodeItWasWrittenFor() throws IOException {
        Path app = Path.of(System.getProperty("appSources"));
        List<String> moved = new ArrayList<>();
        for (String[] line : LINES) {
            List<String> code = Files.readAllLines(app.resolve(line[0]));
            int at = Integer.parseInt(line[1]);
            if (at > code.size() || !code.get(at - 1).contains(line[2])) {
                moved.add(line[0] + ":" + at + " holds " + found(code, at) + "; \"" + line[2] + "\" is at " + where(code, it -> it.contains(line[2])));
            }
        }
        assertEquals(List.of(), moved);
    }

    @Test
    public void everyLineAnExclusionNamesIsInTheTable() throws IOException {
        String exclusions = Files.readString(Path.of("src/main/java/com/astrovm/crosstune/pitest/AppMutationExclusions.java"));
        Set<String> held = new HashSet<>();
        for (String[] line : LINES) held.add(line[1]);
        Matcher named = Pattern.compile("(?:getLineNumber\\(\\) ==|line ==) (\\d+)").matcher(exclusions);
        List<String> unheld = new ArrayList<>();
        int found = 0;
        while (named.find()) {
            found++;
            if (!held.contains(named.group(1))) unheld.add(named.group(1));
        }
        assertEquals(List.of(), unheld);
        assertEquals(LINES.length, found);
    }

    /**
     * Each place's text, every line of it, as it was when its exclusion was written. A line added inside, or code added to
     * a line, changes what a rule that names a method or a call can leave out there: look at the rule again, and give the
     * place the hash this prints.
     */
    @Test
    public void eachPlaceAnExclusionIsForHoldsTheCodeItWasMadeFor() throws IOException {
        Path app = Path.of(System.getProperty("appSources"));
        List<String> moved = new ArrayList<>();
        for (AppMutationExclusions.Place place : AppMutationExclusions.PLACES) {
            List<String> code = Files.readAllLines(app.resolve(place.file()));
            String at = place.file() + ":" + place.from() + "-" + place.to() + " " + place.owner() + "::" + place.method();
            if (place.to() > code.size() || !code.get(place.from() - 1).trim().startsWith(place.first()) || !code.get(place.to() - 1).trim().startsWith(place.last())) {
                List<Integer> starts = where(code, it -> it.trim().startsWith(place.first()));
                String now = starts.size() == 1 && starts.get(0) - 1 + place.to() - place.from() < code.size()
                    ? "; from " + starts.get(0) + " to " + (starts.get(0) + place.to() - place.from()) + " its hash is " +
                        hash(code.subList(starts.get(0) - 1, starts.get(0) + place.to() - place.from()))
                    : "";
                moved.add(at + ": line " + place.from() + " holds " + found(code, place.from()) + "; \"" + place.first() + "\" starts lines " + starts + now);
            } else if (!hash(code.subList(place.from() - 1, place.to())).equals(place.hash())) {
                moved.add(at + " is now " + hash(code.subList(place.from() - 1, place.to())));
            }
        }
        assertEquals(List.of(), moved);
    }

    /** The lines of [code], counted from 1, that [holds] says hold what's looked for. */
    private static List<Integer> where(List<String> code, java.util.function.Predicate<String> holds) {
        List<Integer> lines = new ArrayList<>();
        for (int i = 0; i < code.size(); i++) if (holds.test(code.get(i))) lines.add(i + 1);
        return lines;
    }

    /** What [code] has at [line], counted from 1, or that it's past the end. */
    private static String found(List<String> code, int line) {
        return line > code.size() ? "nothing, past the end at " + code.size() : "\"" + code.get(line - 1).trim() + "\"";
    }

    @Test
    public void aMovedPlaceIsFoundWhereItsCodeWent() {
        List<String> code = List.of("val a = 1", "private fun ControlFor(control: Control) {", "    draw(control)", "}");
        assertEquals(List.of(2), where(code, it -> it.trim().startsWith("private fun ControlFor(")));
        assertEquals("\"val a = 1\"", found(code, 1));
        assertEquals("nothing, past the end at 4", found(code, 5));
    }

    @Test
    public void aPlaceWithALineChangedInsideItNoLongerHoldsItsCode() {
        List<String> lines = List.of("private fun ControlFor(control: Control) {", "    draw(control)", "}");
        String hash = hash(lines);
        assertEquals(hash, hash(List.of("private fun ControlFor(control: Control) {", "    draw(control)", "}")));
        // A condition added inside, with a line taken out so the first and last lines stay as they were.
        assertFalse(hash.equals(hash(List.of("private fun ControlFor(control: Control) {", "    if (control.on) draw(control)", "}"))));
        // Code added to a line.
        assertFalse(hash.equals(hash(List.of("private fun ControlFor(control: Control) {", "    draw(control); undo()", "}"))));
    }

    /** The start of the SHA-256 of [lines] as one text, a line apiece. */
    static String hash(List<String> lines) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Every mutant PIT makes, with the mutators it runs when the build names none, of the classes the Kotlin compiler
     * writes for the debug build: the app has no Java, so they're all the app's code PIT mutates. A rule that matches one outside its
     * places matches other code than it was written for, as a lambda's or a singleton's name went to other code; a place
     * that leaves nothing out is for code that's gone; and what each place leaves out is held to excluded-mutants.tsv,
     * so a mutant a rule newly leaves out, as of code added inside a place, fails here till it's looked at and listed.
     * Mutants at no line of the file, at 0 or past its end where Kotlin puts inlined code, are never on a line a branch
     * changed, so PIT never runs them.
     */
    @Test
    public void everyExclusionLeavesOutOnlyWhatsInItsPlacesAndEachPlaceSomething() throws IOException {
        Path app = Path.of(System.getProperty("appSources"));
        Path classes = Path.of(System.getProperty("appClasses"));
        assertEquals("", stale(Path.of(System.getProperty("appCompiled")), Path.of(System.getProperty("appInputsNow")), classes));
        // The app names no mutators, and PIT then negates conditions. Its group named DEFAULTS removes them instead, so it
        // would hold the rules for negated conditions to nothing.
        Mutater mutater = new GregorEngineFactory().createEngine(EngineArguments.arguments().withMutators(List.of()))
            .createMutator(new ClassPathByteArraySource(new ClassPath(new DirectoryClassPathRoot(classes.toFile()))));
        Map<String, Integer> lengths = new HashMap<>();
        List<String> astray = new ArrayList<>();
        Set<AppMutationExclusions.Place> used = new HashSet<>();
        Map<String, Integer> leftOut = new TreeMap<>();
        int mutants = 0;
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : (Iterable<Path>) files.filter(it -> it.toString().endsWith(".class"))::iterator) {
                String name = classes.relativize(file).toString().replace(".class", "").replace('\\', '/');
                // Check the coverage selection against every mutation PIT can make of the compiled app,
                // including the ones no exclusion applies to.
                Set<String> covered = ChangedLinesFactory.sourceLines(Files.readAllBytes(file));
                for (MutationDetails mutation : mutater.findMutations(ClassName.fromString(name))) {
                    mutants++;
                    if (mutation.getLineNumber() > 0) {
                        String row = name.substring(0, name.lastIndexOf('/') + 1) + mutation.getFilename() + ":" + mutation.getLineNumber();
                        assertTrue(name + " misses " + row, covered.contains(row));
                    }
                    if (!AppMutationExclusions.matches(mutation)) continue;
                    int length = lengths.computeIfAbsent(mutation.getFilename(), source -> lines(app.resolve(source)));
                    if (mutation.getLineNumber() < 1 || mutation.getLineNumber() > length) continue;
                    List<AppMutationExclusions.Place> at = AppMutationExclusions.PLACES.stream().filter(place -> place.holds(mutation)).toList();
                    if (at.isEmpty()) astray.add(mutation.getFilename() + ":" + mutation.getLineNumber() + " " + mutation.getClassName().asInternalName() +
                        "::" + mutation.getMethod() + " " + mutation.getDescription());
                    for (AppMutationExclusions.Place place : at) {
                        leftOut.merge(place.file() + ":" + place.from() + "-" + place.to() + " " + place.owner() + "::" + place.method() + "\t" +
                            mutation.getLineNumber() + "\t" + mutation.getDescription(), 1, Integer::sum);
                    }
                    used.addAll(at);
                }
            }
        }
        assertTrue("PIT made no mutants of " + classes, mutants > 0);
        assertEquals(List.of(), astray);
        assertEquals(List.of(), AppMutationExclusions.PLACES.stream().filter(place -> !used.contains(place))
            .map(place -> place.file() + ":" + place.from() + " " + place.method()).toList());
        List<String> found = leftOut.entrySet().stream().map(it -> it.getKey() + "\t" + it.getValue()).toList();
        Path now = Path.of("build/excluded-mutants.tsv");
        Files.createDirectories(now.getParent());
        Files.write(now, found);
        List<String> listed = Files.readAllLines(Path.of(LISTED));
        List<String> added = found.stream().filter(it -> !listed.contains(it)).toList();
        List<String> gone = listed.stream().filter(it -> !found.contains(it)).toList();
        assertEquals("Left out now, and not in " + LISTED + ": look at each, then copy " + now + " over it", List.of(), added);
        assertEquals("In " + LISTED + ", and no longer left out: copy " + now + " over it", List.of(), gone);
    }

    @Test
    public void classesLeftFromAnotherCompileOrChangedSinceAreSeen() throws IOException {
        Path build = Files.createTempDirectory("app");
        Path classes = Files.createDirectories(build.resolve("classes/com/example"));
        Files.write(classes.resolve("Song.class"), new byte[] {1, 2});
        Path compiled = build.resolve("compiled.txt");
        Path now = build.resolve("now.txt");
        Files.writeString(now, "read\n");
        assertTrue(stale(compiled, now, build.resolve("classes")).startsWith("No note of the Kotlin compile"));
        Files.writeString(compiled, "inputs read\nclasses " + treeHash(build.resolve("classes")) + "\n");
        assertEquals("", stale(compiled, now, build.resolve("classes")));
        Files.writeString(now, "read since\n");
        assertTrue(stale(compiled, now, build.resolve("classes")).startsWith("The app's classes were compiled from other inputs"));
        Files.writeString(now, "read\n");
        Files.write(classes.resolve("Song.class"), new byte[] {1, 3});
        assertTrue(stale(compiled, now, build.resolve("classes")).startsWith("The app's classes changed"));
        Files.write(classes.resolve("Song.class"), new byte[] {1, 2});
        Files.write(classes.resolve("Other.class"), new byte[0]);
        assertTrue(stale(compiled, now, build.resolve("classes")).startsWith("The app's classes changed"));
        Files.delete(classes.resolve("Other.class"));
        assertEquals("", stale(compiled, now, build.resolve("classes")));
    }

    /**
     * Why the classes in [classes] aren't what the Kotlin compiler last wrote from what it reads now, or "" when they are.
     * [compiled] is the compile's own note of the hash of what it read and of the classes it wrote, and [now] the hash of
     * what it would read now, as app/build.gradle.kts writes them.
     */
    static String stale(Path compiled, Path now, Path classes) throws IOException {
        String rerun = ": run ./gradlew :app:compileDebugKotlin --rerun";
        if (!Files.exists(compiled)) return "No note of the Kotlin compile in " + compiled + rerun;
        List<String> note = Files.readAllLines(compiled);
        if (!note.get(0).equals("inputs " + Files.readString(now).trim())) {
            return "The app's classes were compiled from other inputs than the compile reads now, as when it was left out" + rerun;
        }
        if (!note.get(1).equals("classes " + treeHash(classes))) return "The app's classes changed since the compile wrote them" + rerun;
        return "";
    }

    /** Each place, the line, what the change is, and how many mutants of it are left out there, in the app as built. */
    private static final String LISTED = "src/test/resources/excluded-mutants.tsv";

    /** The SHA-256 of each file under [dir], by its path there and its bytes, as app/build.gradle.kts's treeHash writes it. */
    static String treeHash(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Path file : files.filter(Files::isRegularFile).sorted(Comparator.comparing(it -> dir.relativize(it).toString().replace('\\', '/'))).toList()) {
                digest.update(dir.relativize(file).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(Files.readAllBytes(file));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void aMutantAnExclusionMatchesIsLeftOutOnlyInItsPlace() {
        AppMutationExclusions.Place place = AppMutationExclusions.PLACES.stream().filter(it -> it.method().equals("getColor")).findFirst().orElseThrow();
        Location location = Location.location(ClassName.fromString("com/astrovm/crosstune/" + place.owner()), "getColor", "(Lcom/astrovm/crosstune/Frontend;)J");
        String change = "replaced Long return value with 0L for com/astrovm/crosstune/Frontend::getColor";
        for (int line : new int[] {place.from() - 1, place.from(), place.to() + 1}) {
            MutationDetails mutation = new MutationDetails(new MutationIdentifier(location, 1, "PRIMITIVE_RETURNS"), place.file(), change, line, 0);
            assertTrue(AppMutationExclusions.matches(mutation));
            assertEquals(line == place.from(), AppMutationExclusions.ignore(mutation));
        }
        // The same method of another class is no exclusion's.
        Location other = Location.location(ClassName.fromString("com/astrovm/crosstune/Other"), "getColor", "()J");
        MutationDetails elsewhere = new MutationDetails(new MutationIdentifier(other, 1, "PRIMITIVE_RETURNS"), place.file(), change, place.from(), 0);
        assertFalse(AppMutationExclusions.ignore(elsewhere));
    }

    private static int lines(Path source) {
        try {
            return Files.readAllLines(source).size();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
