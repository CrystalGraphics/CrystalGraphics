package com.crystalgraphics.storage.web;

import com.crystalgraphics.variable.CgVar;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * The blocks every streamed {@link CgByteSource} keeps, under one budget: the least recently read goes first, and its
 * array is used again, so a steady stream allocates nothing. After Chromium's {@code MultiBuffer}.
 */
final class CgBlockCache {

    static final int BLOCK = 32 * 1024;

    static final CgBlockCache SHARED = new CgBlockCache(CgVar.integer("crystalgraphics.media.cacheMb", 32, 1, 1024,
            "The most memory media read from the web, a server or a jar keeps to seek back over, in megabytes")
            .get() << 20);

    private static final class Block {
        @Nullable Blocks owner;
        int index;
        int length;
        final byte[] data = new byte[BLOCK];
        Block newer, older;
    }

    /** One source's blocks. */
    static final class Blocks {
        private Block[] at = new Block[64];
    }

    private final int limit;
    private int held;
    private Block newest, oldest;
    private final ArrayDeque<Block> spare = new ArrayDeque<>();

    CgBlockCache(int bytes) {
        limit = Math.max(2, bytes / BLOCK);
    }

    /** Copies block {@code index} from {@code from} into {@code into}; 0 where it ends before, -1 where not held. */
    synchronized int read(Blocks blocks, int index, int from, ByteBuffer into) {
        Block block = index < blocks.at.length ? blocks.at[index] : null;
        if (block == null) return -1;
        unlink(block);
        link(block);
        int count = Math.min(into.remaining(), block.length - from);
        if (count <= 0) return 0;
        into.put(block.data, from, count);
        return count;
    }

    synchronized boolean holds(Blocks blocks, int index) {
        return index < blocks.at.length && blocks.at[index] != null;
    }

    /** Keeps a copy of {@code data[0, length)} as block {@code index}. */
    synchronized void put(Blocks blocks, int index, byte[] data, int length) {
        if (index >= blocks.at.length) blocks.at = Arrays.copyOf(blocks.at, Math.max(index + 1, blocks.at.length * 2));
        Block block = blocks.at[index];
        if (block == null) {
            block = take();
            block.owner = blocks;
            block.index = index;
            blocks.at[index] = block;
        } else {
            unlink(block);
        }
        System.arraycopy(data, 0, block.data, 0, length);
        block.length = length;
        link(block);
    }

    /** Gives up every block of a closed source. */
    synchronized void drop(Blocks blocks) {
        for (Block block : blocks.at) {
            if (block == null) continue;
            unlink(block);
            block.owner = null;
            held--;
            // Kept for the next stream, a few of them: a closed video's megabytes are given back
            if (spare.size() < 16) spare.push(block);
        }
        Arrays.fill(blocks.at, null);
    }

    synchronized int heldBytes() {
        return held * BLOCK;
    }

    private Block take() {
        if (held < limit) {
            held++;
            Block block = spare.poll();
            return block != null ? block : new Block();
        }
        Block block = oldest;
        unlink(block);
        block.owner.at[block.index] = null;
        return block;
    }

    private void link(Block block) {
        block.older = newest;
        block.newer = null;
        if (newest != null) newest.newer = block;
        newest = block;
        if (oldest == null) oldest = block;
    }

    private void unlink(Block block) {
        if (block.newer != null) block.newer.older = block.older;
        else newest = block.older;
        if (block.older != null) block.older.newer = block.newer;
        else oldest = block.newer;
    }
}
