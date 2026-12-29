package com.crystalgraphics.media.image.codec.webp;

import java.util.PriorityQueue;

/**
 * One prefix code for writing: each symbol's length, at most {@code limit}, and its canonical code, bits reversed for
 * a stream written least significant first.
 *
 * <p>Ported from the {@code image-webp} crate 0.2.4 ({@code encoder.rs build_huffman_tree}), MIT or Apache-2.0.</p>
 */
final class CgVp8lHuffman {

    final int[] lengths;
    final int[] codes;
    /** Symbols that occur. Fewer than two leave {@link #lengths} all zero: the code then takes no bits. */
    final int used;
    /** The only symbol when {@link #used} is 1, else 0. */
    final int single;

    CgVp8lHuffman(int[] frequencies, int limit) {
        int n = frequencies.length;
        lengths = new int[n];
        codes = new int[n];
        int count = 0, only = 0;
        for (int i = 0; i < n; i++) {
            if (frequencies[i] != 0) {
                count++;
                only = i;
            }
        }
        used = count;
        single = count == 1 ? only : 0;
        if (count <= 1) return;

        // Nodes are {weight, index}; the internal ones are numbered past the symbols
        PriorityQueue<long[]> nodes = new PriorityQueue<>(count, (a, b) -> Long.compare(a[0], b[0]));
        for (int i = 0; i < n; i++) {
            if (frequencies[i] != 0) nodes.add(new long[]{frequencies[i], i});
        }
        int[][] children = new int[count - 1][];
        for (int internal = 0; nodes.size() > 1; internal++) {
            long[] a = nodes.poll(), b = nodes.poll();
            children[internal] = new int[]{(int) a[1], (int) b[1]};
            nodes.add(new long[]{a[0] + b[0], n + internal});
        }
        depths(n + count - 2, children, n);
        limit(frequencies, limit);
        canonical(limit);
    }

    private void depths(int root, int[][] children, int n) {
        int[] stack = new int[children.length + 2], depth = new int[children.length + 2];
        int top = 0;
        stack[0] = root;
        while (top >= 0) {
            int node = stack[top], d = depth[top];
            top--;
            if (node < n) {
                lengths[node] = d;
                continue;
            }
            for (int child : children[node - n]) {
                if (child < n) {
                    lengths[child] = d + 1;
                } else {
                    stack[++top] = child;
                    depth[top] = d + 1;
                }
            }
        }
    }

    /** Shortens codes past {@code limit}, lengthening others until the tree is whole again. */
    private void limit(int[] frequencies, int limit) {
        int longest = 0;
        for (int length : lengths) longest = Math.max(longest, length);
        if (longest <= limit) return;
        int[] counts = new int[limit + 1];
        for (int length : lengths) counts[Math.min(length, limit)]++;
        long total = 0;
        for (int i = 1; i <= limit; i++) total += (long) counts[i] << limit - i;
        while (total > 1L << limit) {
            int i = limit - 1;
            while (counts[i] == 0) i--;
            counts[i]--;
            counts[limit]--;
            counts[i + 1] += 2;
            total--;
        }
        // The rarest symbols take the longest codes
        Integer[] order = new Integer[frequencies.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Integer.compare(frequencies[a], frequencies[b]));
        int length = limit;
        for (int symbol : order) {
            if (frequencies[symbol] == 0) continue;
            while (counts[length] == 0) length--;
            lengths[symbol] = length;
            counts[length]--;
        }
    }

    private void canonical(int limit) {
        int code = 0;
        for (int length = 1; length <= limit; length++) {
            for (int symbol = 0; symbol < lengths.length; symbol++) {
                if (lengths[symbol] == length) codes[symbol] = Integer.reverse(code++) >>> 32 - length;
            }
            code <<= 1;
        }
    }
}
