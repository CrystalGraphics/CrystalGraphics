package com.crystalgraphics.storage.web;

import java.io.InterruptedIOException;
import java.nio.ByteBuffer;

/** Bytes already held: a {@code data:} URL's. */
final class CgMemoryByteSource implements CgByteSource {

    private volatile byte[] bytes;

    CgMemoryByteSource(byte[] bytes) {
        this.bytes = bytes;
    }

    @Override
    public int read(long position, ByteBuffer into) throws InterruptedIOException {
        byte[] held = bytes;
        if (held == null) throw new InterruptedIOException("closed");
        if (position >= held.length) return -1;
        int count = (int) Math.min(into.remaining(), held.length - position);
        into.put(held, (int) position, count);
        return count;
    }

    @Override
    public long length() {
        byte[] held = bytes;
        return held == null ? -1 : held.length;
    }

    @Override
    public boolean seekable() {
        return true;
    }

    @Override
    public void close() {
        bytes = null;
    }
}
