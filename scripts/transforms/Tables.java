import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.lang.UProperty;
import com.ibm.icu.lang.UScript;
import com.ibm.icu.text.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Writes `core/data/transforms.txt`: how ICU writes each script in Latin letters, as `core/src/transform.rs` reads it. See README.md.
 */
public class Tables {
    /** Named in the rules by "@" and its place here: a set of letters some rules share. */
    static final LinkedHashMap<String, Integer> sets = new LinkedHashMap<>();
    static final LinkedHashMap<String, Integer> passes = new LinkedHashMap<>();

    static Object get(Object of, String name) throws Exception {
        for (Class<?> type = of.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(of);
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(of.getClass() + "." + name);
    }

    static Object call(Object of, String name) throws Exception {
        for (Class<?> type = of.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(of);
            } catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException(of.getClass() + "." + name);
    }

    /** A letter as the file has it: one with a meaning in a rule, or that can't be seen alone, by its number. */
    static String letter(int c) {
        int type = UCharacter.getType(c);
        boolean shown = UCharacter.isLetterOrDigit(c) || (type == UCharacter.OTHER_LETTER);
        return shown ? UCharacter.toString(c) : "\\" + Integer.toHexString(c) + ";";
    }

    static String set(UnicodeSet of) {
        StringBuilder out = new StringBuilder();
        if (of.hasStrings()) throw new IllegalStateException("a set with strings: " + of);
        for (UnicodeSet.EntryRange range : of.ranges()) {
            out.append(letter(range.codepoint));
            if (range.codepointEnd > range.codepoint) out.append('-').append(letter(range.codepointEnd));
        }
        // A short one is written where it's used.
        String written = out.toString();
        if (written.length() <= 12) return "[" + written + "]";
        return "@" + sets.computeIfAbsent(written, key -> sets.size()) + ";";
    }

    static String matcher(Object of, Object data) throws Exception {
        if (of == null) return "";
        if (of instanceof UnicodeSet set) return set(set);
        String type = of.getClass().getSimpleName();
        if (type.equals("Quantifier")) {
            int least = (int) get(of, "minCount"), most = (int) get(of, "maxCount");
            String often = least == 0 && most == 1 ? "?" : least == 0 ? "*" : least == 1 ? "+" : null;
            if (often == null) throw new IllegalStateException(least + " to " + most);
            return "{" + matcher(get(of, "matcher"), data) + "}" + often;
        }
        if (!type.equals("StringMatcher")) throw new IllegalStateException(type);
        String inside = letters((String) get(of, "pattern"), get(of, "data"));
        int part = (int) get(of, "segmentNumber");
        if (part > 9) throw new IllegalStateException("part " + part);
        return part > 0 ? "(" + inside + ")" : inside;
    }

    /** A pattern's letters, those of ICU's own among them that stand for a set, a part or a repeat written out. */
    static String letters(String pattern, Object data) throws Exception {
        StringBuilder out = new StringBuilder();
        char first = (char) get(data, "variablesBase");
        Object[] variables = (Object[]) get(data, "variables");
        for (int at = 0; at < pattern.length(); ) {
            int c = pattern.codePointAt(at);
            at += Character.charCount(c);
            int variable = c - first;
            out.append(variable >= 0 && variable < variables.length ? matcher(variables[variable], data) : letter(c));
        }
        return out.toString();
    }

    static String output(Object replacer, Object data) throws Exception {
        if (!replacer.getClass().getSimpleName().equals("StringReplacer")) throw new IllegalStateException(replacer.getClass().toString());
        StringBuilder out = new StringBuilder();
        String said = (String) get(replacer, "output");
        boolean hasCursor = (boolean) get(replacer, "hasCursor");
        int cursor = (int) get(replacer, "cursorPos");
        char first = (char) get(data, "variablesBase");
        Object[] variables = (Object[]) get(data, "variables");
        for (int at = 0; at <= said.length(); ) {
            if (hasCursor && cursor == at && at < said.length()) out.append('|');
            if (at == said.length()) break;
            int c = said.codePointAt(at);
            at += Character.charCount(c);
            int variable = c - first;
            if (variable >= 0 && variable < variables.length) {
                if (!(variables[variable] instanceof Object part) || !part.getClass().getSimpleName().equals("StringMatcher")) throw new IllegalStateException("" + variables[variable]);
                out.append('$').append((int) get(part, "segmentNumber"));
            } else out.append(letter(c));
        }
        if (hasCursor && (cursor < 0 || cursor > said.length())) throw new IllegalStateException("a cursor at " + cursor);
        return out.toString();
    }

    /** The steps of a transform: each a line of the file. One that only works on some letters is between "only" and "end". */
    static void steps(Transliterator of, List<String> out) throws Exception {
        // Bopomofo's first step puts tones on Latin letters, and it's only given bopomofo.
        if (of.getID().startsWith("NumericPinyin-")) return;
        UnicodeFilter filter = of.getFilter();
        if (filter != null) out.add("only " + set((UnicodeSet) filter));
        switch (of.getClass().getSimpleName()) {
            case "CompoundTransliterator" -> {
                for (Transliterator step : of.getElements()) steps(step, out);
            }
            case "NormalizationTransliterator" -> {
                Matcher form = FORM.matcher(of.getID());
                if (!form.find()) throw new IllegalStateException(of.getID());
                out.add(form.group().toLowerCase(Locale.ROOT));
            }
            case "BreakTransliterator" -> out.add("words");
            // Only there for the other way, from Latin letters.
            case "NullTransliterator" -> { }
            case "RuleBasedTransliterator" -> {
                Object data = get(of, "data");
                StringBuilder rules = new StringBuilder();
                for (Object rule : (List<?>) get(get(data, "ruleSet"), "ruleVector")) {
                    int flags = ((Number) get(rule, "flags")).intValue();
                    if ((flags & 3) != 0) throw new IllegalStateException("anchored: " + rule);
                    // ICU counts the parts a rule keeps as they're written, so the file needs no numbers.
                    rules.append(matcher(get(rule, "anteContext"), data)).append('\t').append(matcher(get(rule, "key"), data)).append('\t')
                        .append(matcher(get(rule, "postContext"), data)).append('\t').append(output(get(rule, "output"), data)).append('\n');
                }
                out.add("rules " + passes.computeIfAbsent(rules.toString(), key -> passes.size()));
            }
            default -> throw new IllegalStateException(of.getClass() + " " + of.getID());
        }
        if (filter != null) out.add("end");
    }

    /** The one this step writes in, first in its ID: "nfd(nfc)" and "[:dt=wide:]nfkd" write in NFD and NFKD. */
    static final Pattern FORM = Pattern.compile("(?i)nfk?[cd]");

    public static void main(String[] to) throws Exception {
        LinkedHashMap<String, Transliterator> transforms = new LinkedHashMap<>();
        // What ICU does to every script's letters first, as it writes any in Latin ones.
        transforms.put("Width", Transliterator.getInstance("[[:dt=Nar:][:dt=Wide:]]nfkd"));
        transforms.put("Latin-ASCII", Transliterator.getInstance("Latin-ASCII"));
        for (int script = 0; script <= UCharacter.getIntPropertyMaxValue(UProperty.SCRIPT); script++) {
            String name = UScript.getName(script);
            if (script == UScript.LATIN || NOT_ASKED.contains(name)) continue;
            try {
                transforms.put(name, Transliterator.getInstance(name + "-Latin"));
            } catch (IllegalArgumentException none) { }
        }
        List<String> out = new ArrayList<>();
        for (var one : transforms.entrySet()) {
            out.add("transform " + one.getKey());
            steps(one.getValue(), out);
        }
        try (Writer file = Files.newBufferedWriter(Path.of(to[0]), StandardCharsets.UTF_8)) {
            file.write(HEADER);
            for (String set : sets.keySet()) file.write("set " + set + "\n");
            for (String rules : passes.keySet()) file.write("pass " + passes.get(rules) + "\n" + rules);
            for (String line : out) file.write(line + "\n");
        }
        System.err.println(transforms.keySet() + ": " + passes.size() + " passes, " + sets.size() + " sets");
    }

    /** Kana is read as Japanese, so no line with any is written out, and no letter is only Jamo. */
    static final Set<String> NOT_ASKED = Set.of("Hiragana", "Katakana", "Jamo");

    static final String HEADER = """
        # How ICU writes other scripts in Latin letters (CLDR, Unicode-3.0 licence), as scripts/transforms/ writes it out for
        # core/src/transform.rs. Not to be edited by hand.
        """;
}
