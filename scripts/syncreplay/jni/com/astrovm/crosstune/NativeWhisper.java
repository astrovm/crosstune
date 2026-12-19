package com.astrovm.crosstune;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class NativeWhisper {
    private native long nativeOpen(String model);
    private native byte[] nativeWords(long instance, float[] samples, String language, int threads);
    private native boolean nativeEncode(long instance, float[] samples, int threads);
    private native float[] nativeScores(long instance, byte[][] lines, boolean silence, int threads);
    private native long[] nativeAlign(long instance, String language, byte[][] lines, int durationMs, int threads);
    private native void nativeClose(long instance);

    public static void main(String[] args) {
        System.load(args[0]);
        NativeWhisper bridge = new NativeWhisper();
        long instance = bridge.nativeOpen("fake");
        if (instance == 0) throw new AssertionError("fake context did not open");
        try {
            if (args[1].startsWith("scores")) {
                float[] samples = new float[20 * 16000];
                samples[0] = args[1].equals("scores-snapshot-failure") ? 42 : 1;
                String language = switch (args[1]) {
                    case "scores-en" -> "en";
                    case "scores-auto" -> null;
                    default -> "ja";
                };
                if (args[1].equals("scores-queued")) {
                    if (!bridge.nativeEncode(instance, samples, 1)) throw new AssertionError("could not encode queued audio");
                } else {
                    bridge.nativeWords(instance, samples, language, 1);
                }
                byte[][] lines = Arrays.stream(new String[]{"あす😀", "あした", ""})
                    .map(line -> line.getBytes(StandardCharsets.UTF_8)).toArray(byte[][]::new);
                float[] heard = bridge.nativeScores(instance, lines, false, 1);
                if (args[1].equals("scores-snapshot-failure")) {
                    if (heard != null) throw new AssertionError("scored a tail after the snapshot failed");
                    return;
                }
                float[] silence = bridge.nativeScores(instance, lines, true, 1);
                if (heard.length != lines.length || silence.length != lines.length
                    || !(heard[0] > heard[1] && silence[0] < silence[1])
                    || !Float.isNaN(heard[2]) || !Float.isNaN(silence[2])) {
                    throw new AssertionError("forced scores " + Arrays.toString(heard) + " and " + Arrays.toString(silence));
                }
                return;
            }
            if (args[1].startsWith("encode-error-")) {
                float[] samples = new float[20 * 16000];
                samples[0] = 1;
                if (!bridge.nativeEncode(instance, samples, 1)) throw new AssertionError("could not encode first window");
                samples[0] = Integer.parseInt(args[1].substring("encode-error-".length()));
                if (bridge.nativeEncode(instance, samples, 1) ||
                    bridge.nativeScores(instance, new byte[][] {{'a'}}, false, 1) != null) {
                    throw new AssertionError("scored audio after a failed encode");
                }
                return;
            }
            if (args[1].equals("align")) {
                byte[][] lines = Arrays.stream(new String[]{"一", "二", ""})
                    .map(line -> line.getBytes(StandardCharsets.UTF_8)).toArray(byte[][]::new);
                // Not ready to score before nativeWords / nativeEncode.
                if (bridge.nativeAlign(instance, "ja", lines, 20000, 2) != null) {
                    throw new AssertionError("aligned before encoding");
                }
                float[] samples = new float[20 * 16000];
                samples[0] = 1;
                bridge.nativeWords(instance, samples, "ja", 1);
                long[] times = bridge.nativeAlign(instance, "ja", lines, 20000, 2);
                if (!Arrays.equals(times, new long[]{1000, 1500, 2000, 2500, -1, -1})) {
                    throw new AssertionError("aligned times " + Arrays.toString(times));
                }
                // Empty leading line still leaves first non-empty line without leading space.
                byte[][] leadingEmpty = Arrays.stream(new String[]{"", "一", "二"})
                    .map(line -> line.getBytes(StandardCharsets.UTF_8)).toArray(byte[][]::new);
                if (!Arrays.equals(bridge.nativeAlign(instance, "ja", leadingEmpty, 20000, 2), new long[]{-1, -1, 1000, 1500, 2000, 2500})) {
                    throw new AssertionError("leading empty line misaligned");
                }
                // Invalid inputs: empty lines, null element, blank-only, duration <= 0, duration < 40 ms, tokenize failure.
                if (bridge.nativeAlign(instance, "ja", new byte[0][], 20000, 2) != null
                    || bridge.nativeAlign(instance, "ja", new byte[][]{null}, 20000, 2) != null
                    || bridge.nativeAlign(instance, null, new byte[][] {{}}, 20000, 2) != null
                    || bridge.nativeAlign(instance, "ja", lines, 0, 2) != null
                    || bridge.nativeAlign(instance, "ja", lines, 39, 2) != null
                    || bridge.nativeAlign(instance, "ja", new byte[][]{"bad-tok".getBytes(StandardCharsets.UTF_8)}, 20000, 2) != null) {
                    throw new AssertionError("aligned invalid input");
                }
                // 0-token alignment returns -1 pairs (not null).
                samples[0] = 47;
                bridge.nativeWords(instance, samples, "ja", 1);
                if (!Arrays.equals(bridge.nativeAlign(instance, "ja", lines, 20000, 2), new long[]{-1, -1, -1, -1, -1, -1})) {
                    throw new AssertionError("0-token alignment should return -1 pairs");
                }
                // Null language maps to "", duration > 30 s clamps to 3000 frames, threads forwarded, negative token stays -1.
                samples[0] = 48;
                bridge.nativeWords(instance, samples, "ja", 1);
                if (!Arrays.equals(bridge.nativeAlign(instance, null, lines, 40000, 3), new long[]{-1, 1500, 2000, 2500, -1, -1})) {
                    throw new AssertionError("clamped/null-lang alignment mismatch");
                }
                samples[0] = 46;
                bridge.nativeWords(instance, samples, "ja", 1);
                if (bridge.nativeAlign(instance, "ja", lines, 20000, 2) != null) {
                    throw new AssertionError("aligned after dtw error");
                }
                // Allocation failure clears ready_to_score so subsequent nativeAlign/nativeScores also return null.
                samples[0] = 43;
                bridge.nativeWords(instance, samples, "ja", 1);
                if (bridge.nativeAlign(instance, "ja", lines, 20000, 2) != null
                    || bridge.nativeScores(instance, new byte[][]{{'a'}}, false, 1) != null
                    || bridge.nativeAlign(instance, "ja", lines, 20000, 2) != null) {
                    throw new AssertionError("aligned after allocation error");
                }
                return;
            }
            if (args[1].equals("allocation-during-score")) {
                float[] samples = new float[20 * 16000];
                samples[0] = 43;
                bridge.nativeWords(instance, samples, "ja", 1);
                if (bridge.nativeScores(instance, new byte[][] {{'a'}}, false, 1) != null) {
                    throw new AssertionError("used scores after allocation failed");
                }
                return;
            }
            // Reuse the context and inputs to exercise cleanup after both decoder outcomes.
            float[] samples = {Float.parseFloat(args[1])};
            for (int i = 0; i < 100; i++) {
                byte[] actual = bridge.nativeWords(instance, samples, i % 2 == 0 ? "en" : null, 1);
                byte[] expected = switch (args[1]) {
                    case "-1", "2" -> null;
                    case "0" -> new byte[0];
                    case "1" -> "120\t hello".getBytes(StandardCharsets.UTF_8);
                    default -> throw new AssertionError("unknown outcome");
                };
                if (!Arrays.equals(actual, expected)) {
                    throw new AssertionError("outcome " + args[1] + ": expected " + Arrays.toString(expected)
                        + ", got " + Arrays.toString(actual));
                }
            }
        } finally {
            bridge.nativeClose(instance);
        }
    }
}
