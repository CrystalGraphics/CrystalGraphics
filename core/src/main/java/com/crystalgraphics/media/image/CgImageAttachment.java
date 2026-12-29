package com.crystalgraphics.media.image;

/** What the engine keeps beside a handle's frames, such as its texture. Closed when the picture is released. */
public interface CgImageAttachment {

    /** The picture's frames changed (loaded, or the file saved over). Any thread, often the one that decoded. */
    void changed();

    void close();
}
