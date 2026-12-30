package com.crystalgraphics.storage.web;

import com.crystalgraphics.util.io.CgIO;

import java.io.IOException;
import java.io.InputStream;

/** A resource id, which may sit inside a jar: opened again and skipped to go back, so any position can be read. */
final class CgResourceUpstream implements CgStreamByteSource.Upstream {

    private final String path;

    CgResourceUpstream(String path) {
        this.path = path;
    }

    @Override
    public CgStreamByteSource.Opened open(long from) throws IOException {
        InputStream in = CgIO.openStream(path);
        if (in == null) throw new CgWebException(path + ": no such file");
        // Ranged, or the source says it cannot seek and FFmpeg gives up on a file larger than its probe
        for (long left = from; left > 0; ) {
            long skipped = in.skip(left);
            if (skipped <= 0 && in.read() < 0) {
                in.close();
                throw new CgWebException(path + ": shorter than " + from);
            }
            left -= skipped > 0 ? skipped : 1;
        }
        return new CgStreamByteSource.Opened(in, from, -1, true);
    }
}
