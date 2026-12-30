package com.crystalgraphics.storage.web;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A file on this computer: the operating system caches it, so nothing is kept here. */
final class CgFileByteSource implements CgByteSource {

    private final Path file;
    private volatile FileChannel channel;
    private volatile long length;
    private volatile boolean closed;

    CgFileByteSource(Path file) throws IOException {
        this.file = file;
        open();
        length = channel.size();
    }

    private void open() throws IOException {
        channel = FileChannel.open(file, StandardOpenOption.READ);
    }

    @Override
    public int read(long position, ByteBuffer into) throws IOException {
        if (closed) throw new InterruptedIOException("closed");
        try {
            return channel.read(into, position);
        } catch (ClosedChannelException e) {
            if (closed) throw new InterruptedIOException("closed");
            // An interrupt closes a channel for good: a later read opens it again
            open();
            throw e;
        }
    }

    @Override
    public long length() {
        return length;
    }

    @Override
    public boolean seekable() {
        return true;
    }

    @Override
    public void close() {
        closed = true;
        try {
            channel.close();
        } catch (IOException ignored) {
        }
    }
}
