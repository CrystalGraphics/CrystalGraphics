package com.crystalgraphics.storage.web;

import com.crystalgraphics.util.io.CgIO;

import java.io.IOException;
import java.io.InputStream;

/** A resource id, which may sit inside a jar: read from its start, and from its start again to go back. */
final class CgResourceUpstream implements CgStreamByteSource.Upstream {

    private final String path;

    CgResourceUpstream(String path) {
        this.path = path;
    }

    @Override
    public CgStreamByteSource.Opened open(long from) throws IOException {
        InputStream in = CgIO.openStream(path);
        if (in == null) throw new CgWebException(path + ": no such file");
        return new CgStreamByteSource.Opened(in, 0, -1, false);
    }
}
