package com.astrovm.crosstune.pitest;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;
import org.pitest.classinfo.ClassByteArraySource;

/**
 * What Kotlin and Compose add to the app's code rather than what it says, which no test of the app
 * can tell is changed:
 * - Compose's bit masks of which arguments changed ($changed, $dirty, $default) and of which classes
 *   are stable ($stable), and its checks on the Composer, like whether to skip. These are the
 *   compiler's calling convention, not the app's conditions.
 * - A coroutine's state machine: whether a call suspended, and the Unit it returns, which nothing reads.
 * Their mutants are described as any other's, like "negated conditional", so they're told by where
 * the values the mutated instruction takes come from.
 */
final class GeneratedCode {

    private static final Pattern MASK = Pattern.compile("\\$(changed|dirty|default)\\d*");
    private static final String COMPOSER = "androidx/compose/runtime/Composer";
    private static final Set<String> COMPOSER_CHECKS = Set.of(
        "changed", "changedInstance", "getInserting", "getSkipping", "shouldExecute", "endRestartGroup");
    private static final String SUSPEND_LAMBDA = "kotlin/coroutines/jvm/internal/SuspendLambda";
    private static final String DISPOSAL = "androidx/compose/runtime/DisposableEffectResult";

    private final MethodNode method;
    private final boolean suspendLambda;
    private final Frame<SourceValue>[] frames;
    private final Set<Integer> maskArguments;

    /** For [method] of the class [owner], which extends [superName]; null when it can't be read. */
    static GeneratedCode of(String owner, String superName, MethodNode method) {
        try {
            return new GeneratedCode(method, SUSPEND_LAMBDA.equals(superName), new Analyzer<>(new SourceInterpreter()).analyze(owner, method));
        } catch (AnalyzerException e) {
            return null;
        }
    }

    private GeneratedCode(MethodNode method, boolean suspendLambda, Frame<SourceValue>[] frames) {
        this.method = method;
        this.suspendLambda = suspendLambda;
        this.frames = frames;
        this.maskArguments = maskArguments(method);
    }

    /** Whether [method] is a bridge, which only hands its arguments on to the method it stands for. */
    static boolean bridge(MethodNode method) {
        return (method.access & Opcodes.ACC_BRIDGE) != 0;
    }

    /** Whether the instruction at [index] works on what Kotlin or Compose keep rather than on the app's own values. */
    boolean at(int index) {
        AbstractInsnNode instruction = method.instructions.get(index);
        return returnsSuspended(instruction) || composeVarargCheck(instruction) || composeNullableEnumCheck(instruction) ||
            takesGenerated(instruction, new HashSet<>());
    }

    /** A return is unchanged by replacing it with null only if all incoming paths already push null. */
    boolean returnsOnlyNull(int index) {
        if (method.instructions.get(index).getOpcode() != Opcodes.ARETURN) return false;
        Frame<SourceValue> frame = frames[index];
        return frame != null && frame.getStackSize() == 1 &&
            onlyConstant(frame.getStack(0), Opcodes.ACONST_NULL, Opcodes.ALOAD, Opcodes.ASTORE, new HashSet<>());
    }

    /** A false return is unchanged even when Kotlin saves it in locals while closing files or running finally. */
    boolean returnsOnlyFalse(int index) {
        if (method.instructions.get(index).getOpcode() != Opcodes.IRETURN || !method.desc.endsWith(")Z")) return false;
        Frame<SourceValue> frame = frames[index];
        return frame != null && frame.getStackSize() == 1 &&
            onlyConstant(frame.getStack(0), Opcodes.ICONST_0, Opcodes.ILOAD, Opcodes.ISTORE, new HashSet<>());
    }

    private boolean onlyConstant(SourceValue value, int constant, int load, int store, Set<AbstractInsnNode> path) {
        if (value.insns.isEmpty()) return false;
        for (AbstractInsnNode source : value.insns) {
            int opcode = source.getOpcode();
            if (opcode == constant) continue;
            if (!path.add(source)) return false;
            Frame<SourceValue> at = frames[method.instructions.indexOf(source)];
            if (at == null) return false;
            SourceValue before;
            if (opcode == load && source instanceof VarInsnNode local) before = at.getLocal(local.var);
            else if (opcode == store || opcode == Opcodes.CHECKCAST && constant == Opcodes.ACONST_NULL) {
                before = at.getStack(at.getStackSize() - 1);
            } else return false;
            if (!onlyConstant(before, constant, load, store, path)) return false;
            path.remove(source);
        }
        return true;
    }

    /** The compiler visits every vararg to update its change mask. The later loop that uses the arguments stays in scope. */
    private static boolean composeVarargCheck(AbstractInsnNode instruction) {
        if (!(instruction instanceof JumpInsnNode done) || done.getOpcode() != Opcodes.IF_ICMPGE) return false;
        AbstractInsnNode after = nextCode(done.label);
        if (after == null || after.getOpcode() != Opcodes.ALOAD || !composerCall(nextCode(after), "endMovableGroup", "()V")) return false;
        AbstractInsnNode code = instruction;
        int[] prologue = {Opcodes.ALOAD, Opcodes.ILOAD, Opcodes.AALOAD, Opcodes.ASTORE, Opcodes.ILOAD, Opcodes.ALOAD, Opcodes.ALOAD};
        for (int opcode : prologue) {
            code = nextCode(code);
            if (code == null || code.getOpcode() != opcode) return false;
        }
        code = nextCode(code);
        if (!composerCall(code, "changed", "(Ljava/lang/Object;)Z")) return false;
        int[] epilogue = {Opcodes.IFEQ, Opcodes.ICONST_4, Opcodes.GOTO, Opcodes.ICONST_0, Opcodes.IOR, Opcodes.ISTORE, Opcodes.IINC};
        for (int opcode : epilogue) {
            code = nextCode(code);
            if (code == null || code.getOpcode() != opcode) return false;
        }
        AbstractInsnNode bound = previousCode(instruction);
        if (bound == null || bound.getOpcode() != Opcodes.ILOAD) return false;
        return nextCode(code) instanceof JumpInsnNode again && again.getOpcode() == Opcodes.GOTO &&
            nextCode(again.label) == previousCode(bound) && nextCode(again) == after;
    }

    /** Whether [instruction] is Compose's test of whether a function's default arguments must be worked out again. */
    static boolean defaultsInvalidTest(AbstractInsnNode instruction) {
        return instruction instanceof JumpInsnNode test && test.getOpcode() == Opcodes.IFEQ && composerCall(previousCode(test), "getDefaultsInvalid", "()Z");
    }

    /**
     * Whether [instruction] is Compose's defaults test of a function whose defaults read only its other parameters and
     * constants, like `selected: Boolean = on`. Compose skips working them out again only when it restarts the function
     * itself, with the arguments it saved once they were worked out, and the mask of defaults again. Worked out again from
     * those, they're the same, so working them out or not gives the same values. A default that calls anything, or reads a
     * field, like the theme's type, could give another value, so it's kept.
     */
    static boolean parameterOnlyDefaults(AbstractInsnNode instruction) {
        if (!defaultsInvalidTest(instruction)) return false;
        AbstractInsnNode start = previousCode(instruction);
        while (start != null && !composerCall(start, "startDefaults", "()V")) {
            if (!plainDefaultsCode(start)) return false;
            start = previousCode(start);
        }
        if (start == null) return false;
        for (AbstractInsnNode code = nextCode(instruction); code != null; code = nextCode(code)) {
            if (composerCall(code, "endDefaults", "()V")) return true;
            if (!plainDefaultsCode(code)) return false;
        }
        return false;
    }

    /** Code of a defaults block that reads only locals and constants: the parameters, the masks, and Compose's own calls on them. */
    private static boolean plainDefaultsCode(AbstractInsnNode code) {
        int opcode = code.getOpcode();
        if (code instanceof MethodInsnNode) {
            return composerCall(code, "getDefaultsInvalid", "()Z") || composerCall(code, "skipToGroupEnd", "()V");
        }
        if (code instanceof LdcInsnNode constant) return constant.cst instanceof Number || constant.cst instanceof String;
        return opcode >= Opcodes.ACONST_NULL && opcode <= Opcodes.SIPUSH ||
            opcode >= Opcodes.ILOAD && opcode <= Opcodes.ALOAD ||
            opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE ||
            opcode >= Opcodes.IADD && opcode <= Opcodes.IINC ||
            opcode >= Opcodes.IFEQ && opcode <= Opcodes.GOTO ||
            opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL;
    }

    private static boolean composerCall(AbstractInsnNode node, String name, String descriptor) {
        return node instanceof MethodInsnNode call && COMPOSER.equals(call.owner) && name.equals(call.name) && descriptor.equals(call.desc);
    }

    /** Compose converts a nullable enum to its ordinal or -1 only to compare the parameter with the previous frame. */
    private static boolean composeNullableEnumCheck(AbstractInsnNode instruction) {
        if (!(instruction instanceof JumpInsnNode present) || present.getOpcode() != Opcodes.IFNONNULL) return false;
        AbstractInsnNode composer = beforeOpcodes(present, Opcodes.DUP, Opcodes.ALOAD);
        if (composer == null || composer.getOpcode() != Opcodes.ALOAD) return false;
        AbstractInsnNode pop = nextCode(present);
        if (pop == null || pop.getOpcode() != Opcodes.POP) return false;
        AbstractInsnNode missing = nextCode(pop);
        if (missing == null || missing.getOpcode() != Opcodes.ICONST_M1) return false;
        if (!(nextCode(missing) instanceof JumpInsnNode join) || join.getOpcode() != Opcodes.GOTO ||
            !(nextCode(present.label) instanceof TypeInsnNode cast) || cast.getOpcode() != Opcodes.CHECKCAST ||
            !cast.desc.equals("java/lang/Enum") || nextCode(join) != cast) return false;
        AbstractInsnNode ordinal = nextCode(cast);
        if (!methodCall(ordinal, "java/lang/Enum", "ordinal", "()I")) return false;
        AbstractInsnNode compare = nextCode(ordinal);
        return compare == nextCode(join.label) && composerCall(compare, "changed", "(I)Z");
    }

    /** The strictness of the minimum's tie check cannot change the date string it gives back. */
    static boolean minimumDateTie(AbstractInsnNode instruction) {
        if (instruction.getOpcode() != Opcodes.IFLE || !(previousCode(instruction) instanceof MethodInsnNode compare) ||
            !compare.owner.equals("java/lang/Comparable") || !compare.name.equals("compareTo") || !compare.desc.equals("(Ljava/lang/Object;)I")) return false;
        if (!(previousCode(compare) instanceof VarInsnNode candidate) || candidate.getOpcode() != Opcodes.ALOAD ||
            !(previousCode(candidate) instanceof VarInsnNode best) || best.getOpcode() != Opcodes.ALOAD ||
            !(previousCode(best) instanceof VarInsnNode saved) || saved.getOpcode() != Opcodes.ASTORE || saved.var != candidate.var) return false;
        AbstractInsnNode cast = previousCode(saved);
        return cast != null && cast.getOpcode() == Opcodes.CHECKCAST &&
            previousCode(cast) instanceof MethodInsnNode read && read.owner.equals("org/json/JSONObject") && read.name.equals("getString") &&
            read.desc.equals("(Ljava/lang/String;)Ljava/lang/String;") &&
            previousCode(read) instanceof LdcInsnNode key && "first-release-date".equals(key.cst);
    }

    /** Only Kotlin's choice among equally large map entries, not the majority test that follows it. */
    static boolean maximumCountTie(AbstractInsnNode instruction) {
        if (instruction.getOpcode() != Opcodes.IF_ICMPGE) return false;
        AbstractInsnNode candidate = beforeOpcodes(instruction, Opcodes.ILOAD, Opcodes.ILOAD, Opcodes.ISTORE);
        return methodCall(candidate, "java/lang/Number", "intValue", "()I") &&
            methodCall(beforeOpcodes(candidate, Opcodes.CHECKCAST), "java/util/Map$Entry", "getValue", "()Ljava/lang/Object;");
    }

    /** Only the check on lastIndexOf(' '), not the line width or the sentence break. */
    static boolean lastSpaceInTrimmedLine(AbstractInsnNode instruction) {
        if (instruction.getOpcode() != Opcodes.IFLE) return false;
        AbstractInsnNode value = beforeOpcodes(instruction, Opcodes.ILOAD, Opcodes.ISTORE, Opcodes.ICONST_0, Opcodes.ISTORE);
        if (!methodCall(value, "java/lang/Number", "intValue", "()I")) return false;
        AbstractInsnNode boxed = beforeOpcodes(value, Opcodes.CHECKCAST, Opcodes.ALOAD, Opcodes.ASTORE);
        if (!methodCall(boxed, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")) return false;
        AbstractInsnNode found = previousCode(boxed);
        return methodCall(found, "kotlin/text/StringsKt", "lastIndexOf$default", "(Ljava/lang/CharSequence;CIZILjava/lang/Object;)I") &&
            beforeOpcodes(found, Opcodes.ACONST_NULL, Opcodes.BIPUSH, Opcodes.ICONST_0, Opcodes.ICONST_0) instanceof IntInsnNode character &&
            character.getOpcode() == Opcodes.BIPUSH && character.operand == ' ';
    }

    /** A length cutoff at exactly two letters, before counting adjacent pairs. */
    static boolean shortWordPair(AbstractInsnNode instruction) {
        return (instruction.getOpcode() == Opcodes.IF_ICMPLT || instruction.getOpcode() == Opcodes.IF_ICMPGE) &&
            methodCall(beforeOpcodes(instruction, Opcodes.ICONST_2), "java/lang/String", "length", "()I");
    }

    /** Only skipping the backwards loop over one target letter, not the old line's own loop. */
    static boolean singleTargetLetter(AbstractInsnNode instruction) {
        if (instruction.getOpcode() != Opcodes.IF_ICMPGT) return false;
        AbstractInsnNode length = beforeOpcodes(instruction, Opcodes.ILOAD, Opcodes.ICONST_0,
            Opcodes.ISTORE, Opcodes.IADD, Opcodes.ICONST_M1);
        return methodCall(length, "java/lang/CharSequence", "length", "()I") &&
            previousCode(length) instanceof TypeInsnNode cast && cast.getOpcode() == Opcodes.CHECKCAST &&
            cast.desc.equals("java/lang/CharSequence") && previousCode(cast) instanceof VarInsnNode target &&
            target.getOpcode() == Opcodes.ALOAD && target.var == 1;
    }

    /** Reads of a nonempty byte array return a positive count or EOF. Only match the allocation and its own read. */
    static boolean downloadEofBoundary(AbstractInsnNode instruction) {
        if (!(instruction instanceof JumpInsnNode eof)) return false;
        var fallthrough = nextCode(eof);
        boolean earlyReturn = eof.getOpcode() == Opcodes.IFGE && fallthrough != null &&
            fallthrough.getOpcode() == Opcodes.RETURN && nextCode(fallthrough) == nextCode(eof.label);
        if (eof.getOpcode() != Opcodes.IFLT && !earlyReturn || !(previousCode(eof) instanceof VarInsnNode count) ||
            count.getOpcode() != Opcodes.ILOAD || !(previousCode(count) instanceof VarInsnNode stored) ||
            stored.getOpcode() != Opcodes.ISTORE || stored.var != count.var) return false;
        AbstractInsnNode read = previousCode(stored);
        if (!methodCall(read, "java/io/InputStream", "read", "([B)I") ||
            !(previousCode(read) instanceof VarInsnNode buffer) || buffer.getOpcode() != Opcodes.ALOAD) return false;
        AbstractInsnNode allocation = beforeOpcodes(buffer, Opcodes.ALOAD, Opcodes.NOP, Opcodes.ASTORE);
        return allocation instanceof IntInsnNode array && array.getOpcode() == Opcodes.NEWARRAY && array.operand == Opcodes.T_BYTE &&
            nextCode(array) instanceof VarInsnNode saved && saved.var == buffer.var &&
            previousCode(array) instanceof LdcInsnNode size && size.cst instanceof Integer length && length > 0;
    }

    /** After checksum validation and the rename attempt, the response source has already been closed through its input stream. */
    static boolean downloadCloseAfterValidation(AbstractInsnNode instruction) {
        return methodCall(instruction, "kotlin/io/CloseableKt", "closeFinally", "(Ljava/io/Closeable;Ljava/lang/Throwable;)V") &&
            methodCall(beforeOpcodes(instruction, Opcodes.ALOAD, Opcodes.ALOAD, Opcodes.ISTORE,
                Opcodes.ICONST_0, Opcodes.GOTO, Opcodes.ICONST_1, Opcodes.IFEQ), "java/io/File", "renameTo", "(Ljava/io/File;)Z");
    }

    /** Kotlin emits descending-range guards for the FFT's nonempty forward range too. */
    static boolean fftRangeDirection(AbstractInsnNode instruction, boolean boundaryOnly) {
        var direction = switch (instruction.getOpcode()) {
            case Opcodes.IFLE -> boundaryOnly ? instruction : null;
            case Opcodes.IFGE -> beforeOpcodes(instruction, Opcodes.ILOAD, Opcodes.IF_ICMPLE, Opcodes.ILOAD, Opcodes.ILOAD);
            case Opcodes.IF_ICMPGT -> beforeOpcodes(instruction, Opcodes.ILOAD, Opcodes.ILOAD, Opcodes.IFGE,
                Opcodes.ILOAD, Opcodes.IF_ICMPLE, Opcodes.ILOAD, Opcodes.ILOAD);
            default -> null;
        };
        if (direction == null || direction.getOpcode() != Opcodes.IFLE ||
            !methodCall(beforeOpcodes(direction, Opcodes.ILOAD, Opcodes.ISTORE), "kotlin/ranges/IntProgression", "getStep", "()I")) return false;
        var step = beforeOpcodes(direction, Opcodes.ILOAD, Opcodes.ISTORE, Opcodes.INVOKEVIRTUAL, Opcodes.ALOAD,
            Opcodes.ISTORE, Opcodes.INVOKEVIRTUAL, Opcodes.ALOAD, Opcodes.ISTORE, Opcodes.INVOKEVIRTUAL, Opcodes.ALOAD, Opcodes.ASTORE);
        String ranges = "kotlin/ranges/RangesKt";
        if (!methodCall(step, ranges, "step", "(Lkotlin/ranges/IntProgression;I)Lkotlin/ranges/IntProgression;")) return false;
        var until = beforeOpcodes(step, Opcodes.ILOAD, Opcodes.CHECKCAST);
        if (!methodCall(until, ranges, "until", "(II)Lkotlin/ranges/IntRange;")) return false;
        // step() only returns for a positive stride. The same size and stride already passed length <= size,
        // so 0 until size cannot be empty. The positive range's own bound is not one of these guards.
        var precheck = beforeOpcodes(until, Opcodes.GETFIELD, Opcodes.ALOAD, Opcodes.ICONST_0,
            Opcodes.ISTORE, Opcodes.IDIV, Opcodes.ILOAD, Opcodes.GETFIELD, Opcodes.ALOAD,
            Opcodes.ISTORE, Opcodes.IDIV, Opcodes.ICONST_2, Opcodes.ILOAD);
        return precheck != null && precheck.getOpcode() == Opcodes.IF_ICMPGT &&
            previousCode(until) instanceof FieldInsnNode rangeSize && fftSize(rangeSize) &&
            previousCode(precheck) instanceof FieldInsnNode checkedSize && fftSize(checkedSize) &&
            beforeOpcodes(precheck, Opcodes.GETFIELD, Opcodes.ALOAD) instanceof VarInsnNode checkedStride &&
            checkedStride.getOpcode() == Opcodes.ILOAD && previousCode(step) instanceof VarInsnNode usedStride &&
            checkedStride.var == usedStride.var;
    }

    private static boolean fftSize(FieldInsnNode field) {
        return field.getOpcode() == Opcodes.GETFIELD && field.owner.equals("com/astrovm/crosstune/Fft") &&
            field.name.equals("size") && field.desc.equals("I") && previousCode(field) instanceof VarInsnNode self &&
            self.getOpcode() == Opcodes.ALOAD && self.var == 0;
    }

    /** Equal finite peaks are still rejected after the second max loop, even if they pass the first one. */
    static boolean shazamFirstPeakTie(AbstractInsnNode instruction) {
        if (!(instruction instanceof JumpInsnNode first) || first.getOpcode() != Opcodes.IFLE ||
            !(beforeOpcodes(first, Opcodes.DCMPG) instanceof VarInsnNode around) || around.getOpcode() != Opcodes.DLOAD ||
            !(previousCode(around) instanceof VarInsnNode value) || value.getOpcode() != Opcodes.DLOAD ||
            !(nextCode(first) instanceof FieldInsnNode offsets) || offsets.getOpcode() != Opcodes.GETSTATIC ||
            !offsets.owner.equals("com/astrovm/crosstune/ShazamSignature") || !offsets.name.equals("SPREAD_OFFSETS") ||
            !offsets.desc.equals("[I")) return false;
        boolean raisedAround = false;
        for (var next = nextCode(offsets); next != null; next = nextCode(next)) {
            if (next instanceof JumpInsnNode check && check.getOpcode() == Opcodes.IFLE) {
                return raisedAround && check.label == first.label &&
                    beforeOpcodes(check, Opcodes.DCMPG) instanceof VarInsnNode laterAround &&
                    laterAround.getOpcode() == Opcodes.DLOAD && laterAround.var == around.var &&
                    previousCode(laterAround) instanceof VarInsnNode laterValue &&
                    laterValue.getOpcode() == Opcodes.DLOAD && laterValue.var == value.var;
            }
            if (next instanceof MethodInsnNode call && !methodCall(call, "java/lang/Math", "max", "(DD)D")) return false;
            if (next instanceof VarInsnNode saved && saved.getOpcode() == Opcodes.DSTORE) {
                var max = previousCode(saved);
                if (raisedAround || saved.var != around.var || !methodCall(max, "java/lang/Math", "max", "(DD)D") ||
                    !(beforeOpcodes(max, Opcodes.DALOAD, Opcodes.ISUB, Opcodes.ICONST_1, Opcodes.ILOAD, Opcodes.AALOAD,
                        Opcodes.IREM, Opcodes.SIPUSH, Opcodes.IADD, Opcodes.SIPUSH, Opcodes.IADD, Opcodes.ILOAD,
                        Opcodes.ILOAD, Opcodes.ALOAD) instanceof VarInsnNode previous) ||
                    previous.getOpcode() != Opcodes.DLOAD || previous.var != around.var) return false;
                raisedAround = true;
            }
            if (next.getOpcode() >= Opcodes.IRETURN && next.getOpcode() <= Opcodes.RETURN || next.getOpcode() == Opcodes.ATHROW) return false;
        }
        return false;
    }

    /** At equality there are no missing samples. The resampler already drained every complete sample. */
    static boolean emptyOutputMixGap(AbstractInsnNode instruction) {
        if (!(instruction instanceof JumpInsnNode noGap) || noGap.getOpcode() != Opcodes.IF_ICMPLE ||
            !(previousCode(noGap) instanceof VarInsnNode read) || read.getOpcode() != Opcodes.ILOAD ||
            !(previousCode(read) instanceof VarInsnNode expected) || expected.getOpcode() != Opcodes.ILOAD) return false;
        var size = nextCode(noGap);
        for (int argument : new int[] {Opcodes.ALOAD, Opcodes.ALOAD, Opcodes.ALOAD, Opcodes.ILOAD, Opcodes.ALOAD, Opcodes.DLOAD, Opcodes.ALOAD}) {
            if (size == null || size.getOpcode() != argument) return false;
            size = nextCode(size);
        }
        if (!(size instanceof VarInsnNode count) || count.getOpcode() != Opcodes.ILOAD || count.var != expected.var ||
            !(nextCode(count) instanceof VarInsnNode recorded) || recorded.getOpcode() != Opcodes.ILOAD || recorded.var != read.var) return false;
        var subtract = nextCode(recorded);
        if (subtract == null || subtract.getOpcode() != Opcodes.ISUB ||
            !(nextCode(subtract) instanceof IntInsnNode array) || array.getOpcode() != Opcodes.NEWARRAY || array.operand != Opcodes.T_INT) return false;
        var start = nextCode(array);
        if (start == null || start.getOpcode() != Opcodes.ICONST_0) return false;
        var take = nextCode(start);
        return methodCall(take, "com/astrovm/crosstune/PlayedSound", "access$open$take",
            "(Ljava/util/ArrayList;Lkotlin/jvm/internal/Ref$IntRef;Lkotlin/jvm/internal/Ref$IntRef;ILkotlin/jvm/internal/Ref$DoubleRef;DLkotlin/collections/ArrayDeque;[II)V") &&
            take.getOpcode() == Opcodes.INVOKESTATIC && nextCode(take) == nextCode(noGap.label);
    }

    /** Whether this is the check Kotlin puts before `for (i in list.indices.reversed())`, that skips the loop for an empty list. */
    static boolean reversedIndicesEntry(AbstractInsnNode instruction) {
        if (instruction.getOpcode() != Opcodes.IF_ICMPGT || !(previousCode(instruction) instanceof VarInsnNode last) ||
            last.getOpcode() != Opcodes.ILOAD || !(beforeOpcodes(last, Opcodes.ICONST_0) instanceof VarInsnNode stored) ||
            stored.getOpcode() != Opcodes.ISTORE || stored.var != last.var) return false;
        return methodCall(beforeOpcodes(stored, Opcodes.IADD, Opcodes.ICONST_M1), "java/util/Collection", "size", "()I");
    }

    private static AbstractInsnNode beforeOpcodes(AbstractInsnNode node, int... opcodes) {
        for (int opcode : opcodes) {
            node = previousCode(node);
            if (node == null || node.getOpcode() != opcode) return null;
        }
        return previousCode(node);
    }

    private static boolean methodCall(AbstractInsnNode node, String owner, String name, String descriptor) {
        return node instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(descriptor);
    }

    /**
     * A yes or no made only to be a key of a LaunchedEffect. Flipped, it changes at the same moments, so the effect starts
     * again at the same moments. Only this test leads to its no, and up to the effect only Compose and the effect's own
     * block are given anything.
     */
    static boolean effectKeyOnly(AbstractInsnNode instruction) {
        if (!(instruction instanceof JumpInsnNode test) || !EFFECT_KEY_TESTS.contains(test.getOpcode())) return false;
        AbstractInsnNode yes = nextCode(test);
        if (!(nextCode(yes) instanceof JumpInsnNode join) || join.getOpcode() != Opcodes.GOTO) return false;
        AbstractInsnNode no = nextCode(join);
        if (no != nextCode(test.label) || !oneOrZero(yes) || !oneOrZero(no) || yes.getOpcode() == no.getOpcode()) return false;
        AbstractInsnNode box = nextCode(no);
        if (box != nextCode(join.label) || !methodCall(box, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;")) return false;
        AbstractInsnNode first = instruction;
        while (first.getPrevious() != null) first = first.getPrevious();
        for (AbstractInsnNode node = first; node != null; node = node.getNext()) {
            if (node != test && node instanceof JumpInsnNode other && other.label == test.label) return false;
        }
        for (AbstractInsnNode node = nextCode(box); node != null; node = nextCode(node)) {
            if (!(node instanceof MethodInsnNode call)) continue;
            if (call.owner.equals("androidx/compose/runtime/EffectsKt") && call.name.equals("LaunchedEffect")) return true;
            boolean block = call.name.equals("<init>") && call.owner.contains("$") &&
                !call.desc.contains("Ljava/lang/Boolean;") && !call.desc.contains("Ljava/lang/Object;");
            if (!block && !call.owner.startsWith(COMPOSER)) return false;
        }
        return false;
    }

    private static final Set<Integer> EFFECT_KEY_TESTS = Set.of(Opcodes.IFNULL, Opcodes.IFNONNULL, Opcodes.IFEQ, Opcodes.IFNE);

    private static boolean oneOrZero(AbstractInsnNode node) {
        return node != null && (node.getOpcode() == Opcodes.ICONST_0 || node.getOpcode() == Opcodes.ICONST_1);
    }

    /** Whether the arithmetic does nothing but advance the given long field by one. */
    static boolean incrementsLongField(AbstractInsnNode instruction, String owner, String field) {
        if (instruction.getOpcode() != Opcodes.LADD) return false;
        var one = previousCode(instruction);
        return one != null && one.getOpcode() == Opcodes.LCONST_1 &&
            previousCode(one) instanceof FieldInsnNode read && read.getOpcode() == Opcodes.GETFIELD &&
            nextCode(instruction) instanceof FieldInsnNode write && write.getOpcode() == Opcodes.PUTFIELD &&
            previousCode(read) instanceof VarInsnNode from && from.getOpcode() == Opcodes.ALOAD && from.var == 0 &&
            previousCode(from) instanceof VarInsnNode into && into.getOpcode() == Opcodes.ALOAD && into.var == 0 &&
            read.owner.equals(owner) && write.owner.equals(owner) && read.name.equals(field) && write.name.equals(field) &&
            read.desc.equals("J") && write.desc.equals("J");
    }

    /** Kotlin inlines an empty Compose disposal into an anonymous class with no state and no work. */
    static boolean emptyDisposal(AbstractInsnNode instruction, ClassByteArraySource bytes) {
        if (instruction.getOpcode() != Opcodes.ARETURN) return false;
        var cast = previousCode(instruction);
        while (cast != null && cast.getOpcode() == Opcodes.NOP) cast = previousCode(cast);
        if (!(cast instanceof TypeInsnNode type) || type.getOpcode() != Opcodes.CHECKCAST || !DISPOSAL.equals(type.desc) ||
            !(previousCode(cast) instanceof MethodInsnNode init) || init.getOpcode() != Opcodes.INVOKESPECIAL ||
            !init.name.equals("<init>") || !init.desc.equals("()V") || !init.owner.contains("$$inlined$onDispose$")) return false;
        var duplicate = previousCode(init);
        if (duplicate == null || duplicate.getOpcode() != Opcodes.DUP ||
            !(previousCode(duplicate) instanceof TypeInsnNode made) || made.getOpcode() != Opcodes.NEW || !made.desc.equals(init.owner)) return false;
        return bytes.getBytes(init.owner.replace('/', '.')).map(GeneratedCode::emptyDisposal).orElse(false);
    }

    private static boolean emptyDisposal(byte[] bytecode) {
        ClassNode disposal = new ClassNode();
        new ClassReader(bytecode).accept(disposal, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!disposal.superName.equals("java/lang/Object") || !disposal.interfaces.equals(List.of(DISPOSAL)) ||
            !disposal.fields.isEmpty() || disposal.methods.size() != 2) return false;
        for (MethodNode method : disposal.methods) {
            var ops = Arrays.stream(method.instructions.toArray()).filter(node -> node.getOpcode() > Opcodes.NOP).toList();
            if (!method.desc.equals("()V")) return false;
            if (method.name.equals("<init>")) {
                if (ops.size() != 3 || !(ops.get(0) instanceof VarInsnNode self) || self.getOpcode() != Opcodes.ALOAD || self.var != 0 ||
                    !(ops.get(1) instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESPECIAL ||
                    !call.owner.equals("java/lang/Object") || !call.name.equals("<init>") || !call.desc.equals("()V") ||
                    ops.get(2).getOpcode() != Opcodes.RETURN) return false;
            } else if (!method.name.equals("dispose") || !emptyDisposeBody(ops)) return false;
        }
        return true;
    }

    private static boolean emptyDisposeBody(List<AbstractInsnNode> ops) {
        return ops.size() == 1 && ops.get(0).getOpcode() == Opcodes.RETURN ||
            ops.size() == 3 && ops.get(0).getOpcode() == Opcodes.ICONST_0 &&
            ops.get(1) instanceof VarInsnNode local && local.getOpcode() == Opcodes.ISTORE && local.var > 0 &&
            ops.get(2).getOpcode() == Opcodes.RETURN;
    }

    /** Recognizes a specific Kotlin check guard and keeps other boundary checks in the same method. */
    static boolean progressGuard(AbstractInsnNode instruction, int opcode, String diagnostic) {
        if (!(instruction instanceof JumpInsnNode test) || test.getOpcode() != opcode) return false;
        AbstractInsnNode pass = nextCode(test);
        if (pass == null || pass.getOpcode() != Opcodes.ICONST_1 || !(nextCode(pass) instanceof JumpInsnNode join) ||
            join.getOpcode() != Opcodes.GOTO) return false;
        AbstractInsnNode fail = nextCode(test.label);
        if (fail == null || fail.getOpcode() != Opcodes.ICONST_0 || !(nextCode(fail) instanceof JumpInsnNode checked) ||
            checked.getOpcode() != Opcodes.IFNE || checked != nextCode(join.label)) return false;
        AbstractInsnNode start = nextCode(checked);
        if (start == null || start.getOpcode() != Opcodes.ICONST_0) return false;
        AbstractInsnNode local = nextCode(start);
        return local != null && local.getOpcode() == Opcodes.ISTORE && nextCode(local) instanceof LdcInsnNode message &&
            diagnostic.equals(message.cst);
    }

    /** Kotlin returns a suspend call's result directly when the result is the coroutine marker. */
    private static boolean returnsSuspended(AbstractInsnNode instruction) {
        if (instruction.getOpcode() != Opcodes.ARETURN || instruction.getPrevious() == null) return false;
        AbstractInsnNode branch = instruction.getPrevious();
        return branch.getOpcode() == Opcodes.IF_ACMPNE && branch.getPrevious() instanceof MethodInsnNode call && suspendedMarker(call);
    }

    private static boolean suspendedMarker(MethodInsnNode call) {
        return call.owner.equals("kotlin/coroutines/intrinsics/IntrinsicsKt") && call.name.equals("getCOROUTINE_SUSPENDED");
    }

    private boolean takesGenerated(AbstractInsnNode insn, Set<AbstractInsnNode> seen) {
        Frame<SourceValue> frame = frames[method.instructions.indexOf(insn)];
        if (frame == null) return false;
        int taken = taken(insn.getOpcode());
        for (int i = 1; i <= taken; i++) {
            if (generated(frame.getStack(frame.getStackSize() - i), seen)) return true;
        }
        return false;
    }

    private boolean generated(SourceValue value, Set<AbstractInsnNode> seen) {
        if (generatedBoolean(value, seen)) return true;
        for (AbstractInsnNode source : value.insns) {
            if (!seen.add(source)) continue;
            if (kotlinsOwn(source) || composersOwn(source)) return true;
            if (source.getOpcode() == Opcodes.ILOAD && generated((VarInsnNode) source, seen)) return true;
            if (source.getOpcode() == Opcodes.ALOAD && heldRuntimeValue((VarInsnNode) source)) return true;
            if ((arithmetic(source.getOpcode()) || source.getOpcode() == Opcodes.DUP) && takesGenerated(source, seen)) return true;
        }
        return false;
    }

    /** Compose turns comparisons such as a change-mask check into 0 or 1 before combining them. */
    private boolean generatedBoolean(SourceValue value, Set<AbstractInsnNode> seen) {
        if (value.insns.size() != 2) return false;
        AbstractInsnNode first = null;
        AbstractInsnNode second = null;
        for (AbstractInsnNode source : value.insns) {
            if (source.getOpcode() != Opcodes.ICONST_0 && source.getOpcode() != Opcodes.ICONST_1) return false;
            if (first == null || method.instructions.indexOf(source) < method.instructions.indexOf(first)) {
                second = first;
                first = source;
            } else {
                second = source;
            }
        }
        if (first.getOpcode() == second.getOpcode() || !(previousCode(first) instanceof JumpInsnNode branch) ||
            !(nextCode(first) instanceof JumpInsnNode jump) || jump.getOpcode() != Opcodes.GOTO ||
            nextCode(branch.label) != second || nextCode(jump) != second || nextCode(jump.label) != nextCode(second)) return false;
        return seen.add(branch) && takesGenerated(branch, seen);
    }

    private static AbstractInsnNode previousCode(AbstractInsnNode instruction) {
        AbstractInsnNode previous = instruction.getPrevious();
        while (previous != null && previous.getOpcode() < 0) previous = previous.getPrevious();
        return previous;
    }

    private static AbstractInsnNode nextCode(AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction.getNext();
        while (next != null && next.getOpcode() < 0) next = next.getNext();
        return next;
    }

    /** Compose's: a call on the Composer, or whether a class is stable. */
    private static boolean composersOwn(AbstractInsnNode source) {
        if (source instanceof MethodInsnNode call) {
            return COMPOSER.equals(call.owner) && COMPOSER_CHECKS.contains(call.name)
                || (COMPOSER + "$Companion").equals(call.owner) && call.name.equals("getEmpty")
                || (COMPOSER + "Kt").equals(call.owner) && call.name.equals("isTraceInProgress");
        }
        return source instanceof FieldInsnNode && ((FieldInsnNode) source).name.equals("$stable");
    }

    /**
     * A coroutine's: the marker a call that suspended returns, and the Unit a lambda returns. In a
     * suspend lambda, its invoke is only a bridge to its invokeSuspend.
     */
    private boolean kotlinsOwn(AbstractInsnNode source) {
        if (source instanceof FieldInsnNode) {
            FieldInsnNode field = (FieldInsnNode) source;
            return field.owner.equals("kotlin/Unit") && field.name.equals("INSTANCE");
        }
        if (!(source instanceof MethodInsnNode)) return false;
        MethodInsnNode call = (MethodInsnNode) source;
        return suspendedMarker(call)
            || suspendLambda && method.name.equals("invoke") && call.name.equals("invokeSuspend");
    }

    /** A mask by its name, or an int kept in a local of its own, by what was stored there. */
    private boolean generated(VarInsnNode load, Set<AbstractInsnNode> seen) {
        // Inlining gives a local another scope suffix, e.g. $changed\22.
        String name = nameOf(load);
        int suffix = name.indexOf('\\');
        if (MASK.matcher(suffix < 0 ? name : name.substring(0, suffix)).matches()) return true;
        Set<AbstractInsnNode> stores = storesTo(load);
        if (stores.isEmpty() && maskArguments.contains(load.var)) return true;
        for (AbstractInsnNode store : stores) {
            if (!seen.add(store)) continue;
            if (store.getOpcode() == Opcodes.ISTORE && takesGenerated(store, seen)) return true;
        }
        return false;
    }

    /**
     * An object local holding the coroutine's marker or Unit, or a Compose restart scope.
     * App values such as what's remembered can also come from Composer calls.
     */
    private boolean heldRuntimeValue(VarInsnNode load) {
        for (AbstractInsnNode store : storesTo(load)) {
            Frame<SourceValue> frame = frames[method.instructions.indexOf(store)];
            if (store.getOpcode() != Opcodes.ASTORE || frame == null) continue;
            for (AbstractInsnNode source : frame.getStack(frame.getStackSize() - 1).insns) {
                if (kotlinsOwn(source) || source instanceof MethodInsnNode call && COMPOSER.equals(call.owner) && call.name.equals("endRestartGroup")) return true;
            }
        }
        return false;
    }

    private Set<AbstractInsnNode> storesTo(VarInsnNode load) {
        Frame<SourceValue> frame = frames[method.instructions.indexOf(load)];
        return frame == null ? Set.of() : frame.getLocal(load.var).insns;
    }

    private String nameOf(VarInsnNode load) {
        int at = method.instructions.indexOf(load);
        if (method.localVariables == null) return "";
        for (LocalVariableNode local : method.localVariables) {
            if (local.index == load.var && method.instructions.indexOf(local.start) <= at && at < method.instructions.indexOf(local.end)) return local.name;
        }
        return "";
    }

    /** The compiler adds only masks after the Composer. The default mask can have no local name. */
    private static Set<Integer> maskArguments(MethodNode method) {
        Set<Integer> slots = new HashSet<>();
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        boolean masks = false;
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            if (masks) {
                if (argument.getSort() != Type.INT) return Set.of();
                slots.add(slot);
            }
            masks |= argument.getSort() == Type.OBJECT && COMPOSER.equals(argument.getInternalName());
            slot += argument.getSize();
        }
        return slots;
    }

    /** How many values off the stack an instruction a mutant can change takes. */
    private static int taken(int opcode) {
        if (opcode >= Opcodes.IFEQ && opcode <= Opcodes.IFLE) return 1;
        if (opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL) return 1;
        if (opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE) return 2;
        if (opcode == Opcodes.ISTORE || opcode == Opcodes.ARETURN || opcode == Opcodes.DUP) return 1;
        return arithmetic(opcode) ? 2 : 0;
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
