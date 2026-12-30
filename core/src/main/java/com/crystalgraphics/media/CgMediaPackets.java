package com.crystalgraphics.media;

import com.crystalgraphics.media.demux.CgDemuxer;

import javax.annotation.Nullable;
import java.util.ArrayDeque;

/** One stream's packets waiting to be decoded. Guarded by its player. */
final class CgMediaPackets {

    private final ArrayDeque<CgDemuxer.Packet> queue = new ArrayDeque<>();
    private int bytes;

    void add(CgDemuxer.Packet packet) {
        queue.add(packet);
        bytes += packet.size();
    }

    @Nullable
    CgDemuxer.Packet take() {
        CgDemuxer.Packet packet = queue.poll();
        if (packet != null) bytes -= packet.size();
        return packet;
    }

    int size() {
        return queue.size();
    }

    int bytes() {
        return bytes;
    }
}
