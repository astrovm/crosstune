package com.astrovm.crosstune.pitest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;
import org.objectweb.asm.tree.analysis.SourceInterpreter;

/**
 * Which of the Compose compiler's shapes a mutated instruction is part of, so a mutant that lives can be named
 * with what would kill it. The mutants stay in the count: each shape changes what a composable shows in some
 * case, which a test can reach.
 * - DEFAULT: a check on a $default mask, which fills in a default argument or marks it in $dirty.
 * - REMEMBER: a remember's check of its keys, each told by $dirty or by Composer.changed, or'ed together.
 * - BITS: the rest of the $changed and $dirty bits: whether to skip, and what's passed on to a composable called.
 * - RESTART: the restart at a composable's closing brace, which only runs when the composable reads a state.
 */
final class ComposeShape {

    enum Kind { DEFAULT, REMEMBER, BITS, RESTART }

    /** A shape, with the names of the arguments or keys it's about, in order; none when they can't be told. */
    record Found(Kind kind, List<String> names) {}

    /**
     * A mask by its name: $changed, $changed1, $dirty, a lambda's capture of one ($$changed), and one Kotlin inlined
     * from another composable ($changed\12 in debug, $changed$iv or a local $changed in release, $changed$31 before).
     * Only the composable's own masks (its $dirty, or a parameter past $composer with no prefix or suffix) are of
     * its arguments.
     */
    private static final Pattern MASK = Pattern.compile("(\\$+)(changed|dirty|default)(\\d*)([\\\\$].*)?");
    private static final String COMPOSER = "androidx/compose/runtime/Composer";
    private static final String SCOPE = "androidx/compose/runtime/ScopeUpdateScope";
    /** Compose's $changed and $dirty give each argument 3 bits, after a first one of their own, 10 arguments to an int. */
    private static final int BITS_EACH = 3;
    private static final int CHANGED_EACH = 10;
    /** $default gives each argument a bit, 31 to an int. */
    private static final int DEFAULTS_EACH = 31;

    private final MethodNode method;
    private final Frame<SourceValue>[] frames;
    /** The local of a composable's Composer; -1 in any other method. */
    private final int composer;
    /** The first local past the method's arguments. */
    private final int arguments;

    private ComposeShape(MethodNode method, Frame<SourceValue>[] frames) {
        this.method = method;
        this.frames = frames;
        this.composer = composerLocal(method);
        // Counted with this, which a static method doesn't have.
        this.arguments = (Type.getArgumentsAndReturnSizes(method.desc) >> 2) - (isStatic(method) ? 1 : 0);
    }

    /** For [method] of the class [owner]; null when it can't be read. */
    static ComposeShape of(String owner, MethodNode method) {
        try {
            return new ComposeShape(method, new Analyzer<>(new SourceInterpreter()).analyze(owner, method));
        } catch (AnalyzerException e) {
            return null;
        }
    }

    /** The shape the instruction at [index] is part of; null when it's the app's own. */
    Found at(int index) {
        AbstractInsnNode insn = method.instructions.get(index);
        if (restart(insn)) return new Found(Kind.RESTART, List.of());
        // A call removed is the app's: what a composable is passed is Compose's, but whether it's called isn't.
        if (insn instanceof MethodInsnNode) return null;
        Trace trace = new Trace();
        for (SourceValue value : taken(insn)) trace.of(value);
        if (trace.empty()) return null;
        VarInsnNode invalid = remembered(insn);
        if (invalid != null) {
            Trace keys = new Trace();
            for (SourceValue value : taken(invalid)) keys.of(value);
            return new Found(Kind.REMEMBER, keys.names(false));
        }
        if (trace.defaults) return new Found(Kind.DEFAULT, trace.names(true));
        return new Found(Kind.BITS, trace.names(false));
    }

    /** The call to updateScope, or the check of the scope endRestartGroup gives, before it. */
    private boolean restart(AbstractInsnNode insn) {
        if (insn instanceof MethodInsnNode) {
            MethodInsnNode call = (MethodInsnNode) insn;
            return call.owner.equals(SCOPE) && call.name.equals("updateScope");
        }
        if (insn.getOpcode() != Opcodes.IFNULL && insn.getOpcode() != Opcodes.IFNONNULL) return false;
        for (SourceValue value : taken(insn)) {
            for (AbstractInsnNode source : value.insns) {
                if (source.getOpcode() == Opcodes.DUP) source = only(taken(source));
                if (call(source, "endRestartGroup")) return true;
            }
        }
        return false;
    }

    private static AbstractInsnNode only(List<SourceValue> values) {
        return values.isEmpty() || values.get(0).insns.size() != 1 ? null : values.get(0).insns.iterator().next();
    }

    /**
     * The local a remember keeps whether its keys changed in, "invalid" in the remember Kotlin inlined, when
     * [insn] works out what goes there: the or of the keys, a key's check, or the and that reads its bits.
     */
    private VarInsnNode remembered(AbstractInsnNode insn) {
        List<AbstractInsnNode> values = new ArrayList<>();
        if (arithmetic(insn.getOpcode())) values.add(insn);
        AbstractInsnNode check = conditional(insn) ? insn : checkAfter(insn);
        if (check != null && made((JumpInsnNode) check) != null) values.add(next(check));
        for (AbstractInsnNode value : values) {
            VarInsnNode store = storedIn(value, new HashSet<>());
            if (store != null) return store;
        }
        return null;
    }

    /** The check an and is read by: "and, check" or "and, a number, check". */
    private static AbstractInsnNode checkAfter(AbstractInsnNode insn) {
        AbstractInsnNode after = next(insn);
        if (conditional(after)) return after;
        AbstractInsnNode twoAfter = next(after);
        return number(after) != null && conditional(twoAfter) ? twoAfter : null;
    }

    /** Where [value] ends up, through ors and ands, when that's a local named invalid. */
    private VarInsnNode storedIn(AbstractInsnNode value, Set<AbstractInsnNode> seen) {
        if (!seen.add(value)) return null;
        for (AbstractInsnNode user : method.instructions) {
            boolean store = user.getOpcode() == Opcodes.ISTORE;
            if (!store && !arithmetic(user.getOpcode())) continue;
            boolean uses = false;
            for (SourceValue taken : taken(user)) uses |= taken.insns.contains(value);
            if (!uses) continue;
            if (store && nameStored((VarInsnNode) user).startsWith("invalid")) return (VarInsnNode) user;
            VarInsnNode further = store ? null : storedIn(user, seen);
            if (further != null) return further;
        }
        return null;
    }

    /**
     * The name of the local [store] starts: one whose scope starts past the store and no later than what comes next.
     * Without source information, a nop can sit between the two, and the scope starts past it.
     */
    private String nameStored(VarInsnNode store) {
        int from = method.instructions.indexOf(store);
        AbstractInsnNode after = next(store);
        while (opcode(after) == Opcodes.NOP) after = next(after);
        int to = after == null ? method.instructions.size() : method.instructions.indexOf(after);
        if (method.localVariables == null) return "";
        for (LocalVariableNode variable : method.localVariables) {
            int start = method.instructions.indexOf(variable.start);
            if (variable.index == store.var && from < start && start <= to) return variable.name;
        }
        return "";
    }

    /** What Compose's an instruction's values come from: masks, with the bits read of them, and Composer.changed calls. */
    private final class Trace {
        private final Set<AbstractInsnNode> seen = new HashSet<>();
        private final Set<String> names = new LinkedHashSet<>();
        private final Set<String> defaultNames = new LinkedHashSet<>();
        private boolean found;
        private boolean defaults;

        boolean empty() {
            return !found;
        }

        List<String> names(boolean ofDefaults) {
            return List.copyOf(ofDefaults ? defaultNames : names);
        }

        void of(SourceValue value) {
            for (AbstractInsnNode source : value.insns) {
                if (!seen.add(source)) continue;
                if (source.getOpcode() == Opcodes.ILOAD) load((VarInsnNode) source);
                if (arithmetic(source.getOpcode())) taken(source).forEach(this::of);
                if (call(source, "changed")) changed((MethodInsnNode) source);
                AbstractInsnNode check = madeBy(source);
                if (check != null) taken(check).forEach(this::of);
            }
        }

        private void load(VarInsnNode load) {
            String name = nameAt(load.var, method.instructions.indexOf(load));
            Matcher mask = MASK.matcher(name);
            // Without local names, $changed has none either, so an unnamed int tells nothing.
            boolean named = method.localVariables != null && !method.localVariables.isEmpty();
            boolean parameter = composer >= 0 && load.var > composer && load.var < arguments;
            boolean unnamed = named && name.isEmpty() && parameter;
            if (mask.matches() || unnamed) {
                found = true;
                boolean own = unnamed || mask.group(1).length() == 1 && mask.group(4) == null
                    && (mask.group(2).equals("dirty") || parameter);
                int bits = bitsRead(load);
                if (unnamed || mask.group(2).equals("default")) {
                    defaults = true;
                    if (own) defaultNames.addAll(defaulted(load.var, bits));
                } else if (own) {
                    names.addAll(ofChanged(mask.group(3).isEmpty() ? 0 : Integer.parseInt(mask.group(3)), bits));
                }
                return;
            }
            for (AbstractInsnNode store : storesTo(load)) {
                if (store.getOpcode() == Opcodes.ISTORE && seen.add(store)) taken(store).forEach(this::of);
            }
        }

        /** Composer.changed(key), in a remember or in working out $dirty: the key, by the name of the local it's read from. */
        private void changed(MethodInsnNode call) {
            found = true;
            List<SourceValue> taken = taken(call);
            AbstractInsnNode key = only(taken.subList(taken.size() - 1, taken.size()));
            if (key instanceof VarInsnNode) {
                String name = keyName(nameAt(((VarInsnNode) key).var, method.instructions.indexOf(key)));
                if (!name.isEmpty()) names.add(name);
            }
        }
    }

    /**
     * A key by its local's name: the app's own (including a member composable's this), or one a lambda captured,
     * which Kotlin names $text for text. Names with any other $ in them, and $this, are Kotlin's or Compose's own: none.
     */
    private static String keyName(String local) {
        if (local.equals("$this")) return "";
        String name = local.startsWith("$") ? local.substring(1) : local;
        return name.contains("$") ? "" : name;
    }

    /** The arguments a $default mask's bits are of: one bit each, the app's arguments past receivers, 31 to a mask. */
    private List<String> defaulted(int local, int bits) {
        int mask = 0;
        for (int at = composer + 1; at < local; at++) {
            if (argumentName(at).isEmpty()) mask++;
        }
        List<String> values = new ArrayList<>();
        for (String name : parameters()) {
            if (!name.startsWith("$this") && !name.startsWith("$receiver")) values.add(name);
        }
        List<String> found = new ArrayList<>();
        for (int bit = 0; bit < DEFAULTS_EACH; bit++) {
            int argument = mask * DEFAULTS_EACH + bit;
            if (bits != 0 && (bits >>> bit & 1) != 0 && argument < values.size()) found.add(values.get(argument));
        }
        return found;
    }

    /**
     * The arguments the [bits] of the [mask]th $changed or $dirty are of: 3 bits each, after the first, 10 to a mask.
     * A member composable's this has its bits after the arguments'.
     */
    private List<String> ofChanged(int mask, int bits) {
        List<String> all = parameters();
        if (!isStatic(method)) all.add("this");
        List<String> found = new ArrayList<>();
        for (int each = 0; each < CHANGED_EACH; each++) {
            int argument = mask * CHANGED_EACH + each;
            if ((bits >>> (1 + BITS_EACH * each) & 0b111) != 0 && argument < all.size()) found.add(all.get(argument));
        }
        return found;
    }

    /**
     * The names of the app's arguments, before the Composer: a receiver and parameters, without a non-inlined
     * lambda's leading captured variables ($text, $state, this$0, ...), which Compose gives no $changed bits.
     */
    private List<String> parameters() {
        List<String> names = new ArrayList<>();
        boolean leading = isStatic(method);
        for (int at = isStatic(method) ? 0 : 1; at < composer; at++) {
            String name = argumentName(at);
            if (name.isEmpty()) continue;
            if (leading && isCaptured(name)) continue;
            leading = false;
            names.add(name);
        }
        return names;
    }

    private static boolean isCaptured(String name) {
        return (name.startsWith("$") && !name.startsWith("$this$") && !name.startsWith("$receiver"))
            || name.startsWith("this$");
    }

    /** The bits [load]'s mask is and'ed with right next to it, "mask, bits, and" or "bits, mask, and"; 0 when it isn't. */
    private static int bitsRead(VarInsnNode load) {
        AbstractInsnNode after = next(load);
        Integer bits = number(after) != null && opcode(next(after)) == Opcodes.IAND ? number(after) : null;
        if (bits == null && opcode(after) == Opcodes.IAND) bits = number(previous(load));
        return bits == null ? 0 : bits;
    }

    /** The check that makes [number] as Kotlin writes "if (check) a else b": check, a, goto end, else: b, end. */
    private static JumpInsnNode madeBy(AbstractInsnNode number) {
        if (number(number) == null) return null;
        AbstractInsnNode before = previous(number);
        if (opcode(before) == Opcodes.GOTO) before = previous(previous(before));
        if (!conditional(before)) return null;
        JumpInsnNode check = (JumpInsnNode) before;
        return made(check) != null && (number == next(check) || number == made(check)) ? check : null;
    }

    /** The second number [check] makes, when it makes one of two; null when it doesn't. */
    private static AbstractInsnNode made(JumpInsnNode check) {
        AbstractInsnNode then = next(check);
        AbstractInsnNode jump = next(then);
        if (number(then) == null || opcode(jump) != Opcodes.GOTO) return null;
        AbstractInsnNode otherwise = next(jump);
        boolean shape = number(otherwise) != null && otherwise == next(check.label) && next(otherwise) == next(((JumpInsnNode) jump).label);
        return shape ? otherwise : null;
    }

    private static boolean call(AbstractInsnNode insn, String prefix) {
        return insn instanceof MethodInsnNode && ((MethodInsnNode) insn).owner.equals(COMPOSER) && ((MethodInsnNode) insn).name.startsWith(prefix);
    }

    /** The values [insn] takes off the stack, deepest first; none for one PIT doesn't change and Compose doesn't read. */
    private List<SourceValue> taken(AbstractInsnNode insn) {
        Frame<SourceValue> frame = frames[method.instructions.indexOf(insn)];
        int count = count(insn);
        List<SourceValue> values = new ArrayList<>();
        if (frame == null) return values;
        for (int i = count; i >= 1; i--) values.add(frame.getStack(frame.getStackSize() - i));
        return values;
    }

    private static int count(AbstractInsnNode insn) {
        int opcode = insn.getOpcode();
        if (insn instanceof MethodInsnNode) {
            return Type.getArgumentTypes(((MethodInsnNode) insn).desc).length + (opcode == Opcodes.INVOKESTATIC ? 0 : 1);
        }
        if (opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE || arithmetic(opcode)) return 2;
        if (opcode >= Opcodes.IFEQ && opcode <= Opcodes.IFLE || opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL) return 1;
        return opcode == Opcodes.ISTORE || opcode == Opcodes.DUP || opcode == Opcodes.IRETURN ? 1 : 0;
    }

    private Set<AbstractInsnNode> storesTo(VarInsnNode load) {
        Frame<SourceValue> frame = frames[method.instructions.indexOf(load)];
        return frame == null ? Set.of() : frame.getLocal(load.var).insns;
    }

    /** The name of the argument in [local]: its variable that starts first, as an argument's starts with the method. */
    private String argumentName(int local) {
        if (method.localVariables == null) return "";
        LocalVariableNode first = null;
        for (LocalVariableNode variable : method.localVariables) {
            boolean earlier = first == null || method.instructions.indexOf(variable.start) < method.instructions.indexOf(first.start);
            if (variable.index == local && earlier) first = variable;
        }
        return first == null ? "" : first.name;
    }

    private String nameAt(int local, int at) {
        if (method.localVariables == null) return "";
        for (LocalVariableNode variable : method.localVariables) {
            if (variable.index == local && method.instructions.indexOf(variable.start) <= at && at < method.instructions.indexOf(variable.end)) return variable.name;
        }
        return "";
    }

    /**
     * Where a composable keeps its Composer: Compose adds it after the app's arguments, followed only by its masks,
     * $changed then $default, as ints. The masks of default arguments have no name in the bytecode, so they're told
     * by being past the Composer.
     */
    private static int composerLocal(MethodNode method) {
        int local = isStatic(method) ? 0 : 1;
        int found = -1;
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            if (argument.getDescriptor().equals("L" + COMPOSER + ";")) {
                found = local;
            } else if (found >= 0 && argument.getSort() != Type.INT) {
                return -1;
            }
            local += argument.getSize();
        }
        return found;
    }

    private static boolean isStatic(MethodNode method) {
        return (method.access & Opcodes.ACC_STATIC) != 0;
    }

    /** The int [insn] pushes as a constant; null for anything else. */
    private static Integer number(AbstractInsnNode insn) {
        int opcode = opcode(insn);
        if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5) return opcode - Opcodes.ICONST_0;
        if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) return ((IntInsnNode) insn).operand;
        if (insn instanceof LdcInsnNode && ((LdcInsnNode) insn).cst instanceof Integer) return (Integer) ((LdcInsnNode) insn).cst;
        return null;
    }

    private static int opcode(AbstractInsnNode insn) {
        return insn == null ? -1 : insn.getOpcode();
    }

    private static boolean conditional(AbstractInsnNode insn) {
        return insn instanceof JumpInsnNode && insn.getOpcode() != Opcodes.GOTO && insn.getOpcode() != Opcodes.JSR;
    }

    /** The instruction after [insn], past labels, line numbers and frames; null at the end. */
    private static AbstractInsnNode next(AbstractInsnNode insn) {
        AbstractInsnNode at = insn == null ? null : insn.getNext();
        while (at != null && at.getOpcode() < 0) at = at.getNext();
        return at;
    }

    private static AbstractInsnNode previous(AbstractInsnNode insn) {
        AbstractInsnNode at = insn == null ? null : insn.getPrevious();
        while (at != null && at.getOpcode() < 0) at = at.getPrevious();
        return at;
    }

    private static boolean arithmetic(int opcode) {
        switch (opcode) {
            case Opcodes.IADD:
            case Opcodes.ISUB:
            case Opcodes.IMUL:
            case Opcodes.IDIV:
            case Opcodes.IREM:
            case Opcodes.IAND:
            case Opcodes.IOR:
            case Opcodes.IXOR:
            case Opcodes.ISHL:
            case Opcodes.ISHR:
            case Opcodes.IUSHR:
                return true;
            default:
                return false;
        }
    }
}
