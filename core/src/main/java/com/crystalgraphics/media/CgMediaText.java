package com.crystalgraphics.media;

import com.crystalgraphics.media.subtitle.CgSubtitles;
import com.crystalgraphics.media.subtitle.CgTextCue;
import com.crystalgraphics.storage.web.CgByteSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A player's text tracks and which is shown. Guarded by the player's lock. */
final class CgMediaText {

    private static final class Track {
        private final CgMediaTrack info;
        /** By start, then as they came. */
        private final List<CgTextCue> cues = new ArrayList<>();
        /** The longest cue, which bounds how far back one still showing can have started. */
        private double longest;

        private Track(CgMediaTrack info) {
            this.info = info;
        }

        /** The first cue starting after {@code time}. */
        private int after(double time) {
            int low = 0, high = cues.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (cues.get(middle).start() <= time) low = middle + 1;
                else high = middle;
            }
            return low;
        }
    }

    /** The largest subtitle file read. */
    private static final int MOST_BYTES = 4 << 20;

    private final List<Track> tracks = new ArrayList<>();
    private int showing = -1;

    static byte[] read(CgByteSource from) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteBuffer chunk = ByteBuffer.allocate(16 * 1024);
        while (from.read(out.size(), chunk) >= 0) {
            out.write(chunk.array(), 0, chunk.position());
            chunk.clear();
            if (out.size() > MOST_BYTES) throw new IOException("A subtitle file over " + MOST_BYTES + " bytes");
        }
        return out.toByteArray();
    }

    List<CgMediaTrack> tracks() {
        List<CgMediaTrack> all = new ArrayList<>(tracks.size());
        for (Track track : tracks) all.add(track.info);
        return all;
    }

    void add(CgMediaTrack info) {
        tracks.add(new Track(info));
    }

    /** A new track holding {@code cues}, which are sorted. */
    void add(CgMediaTrack info, List<CgTextCue> cues) {
        Track track = new Track(info);
        for (CgTextCue cue : cues) track.longest = Math.max(track.longest, cue.end() - cue.start());
        track.cues.addAll(cues);
        tracks.add(track);
    }

    int showing() {
        return showing;
    }

    void show(int index) {
        showing = index < 0 || index >= tracks.size() ? -1 : index;
    }

    /** Whether the file's {@code stream} is one of the tracks. */
    boolean takes(int stream) {
        return of(stream) != null;
    }

    private Track of(int stream) {
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).info.stream() == stream) return tracks.get(i);
        }
        return null;
    }

    /** A packet of an embedded track: its text is the cue, but for MP4's, which counts it in two bytes first. */
    void packet(int stream, long start, long duration, byte[] data) {
        Track track = of(stream);
        if (track == null || start == Long.MIN_VALUE || duration <= 0 || track.cues.size() >= CgSubtitles.MOST) return;
        int from = 0, length = data.length;
        if (track.info.codec().equals("mov_text")) {
            if (length < 2) return;
            from = 2;
            length = Math.min(length - 2, (data[0] & 0xFF) << 8 | data[1] & 0xFF);
        }
        String text = new String(data, from, length, StandardCharsets.UTF_8).replace("\r", "").trim();
        if (text.isEmpty()) return;
        CgTextCue cue = CgSubtitles.cue(start / 1e6, (start + duration) / 1e6, text, "");
        int at = track.after(cue.start());
        // Read again after a seek
        for (int i = at - 1; i >= 0 && track.cues.get(i).start() == cue.start(); i--) {
            if (track.cues.get(i).equals(cue)) return;
        }
        track.cues.add(at, cue);
        track.longest = Math.max(track.longest, cue.end() - cue.start());
    }

    /** The shown track's cues at {@code time}, added to {@code into} in order where it is not null. A number that
     * changes when they do, 0 for none. */
    long active(double time, List<CgTextCue> into) {
        if (showing < 0) return 0;
        Track track = tracks.get(showing);
        int end = track.after(time), start = end;
        while (start > 0 && track.cues.get(start - 1).start() >= time - track.longest) start--;
        long signature = 0;
        for (int i = start; i < end; i++) {
            CgTextCue cue = track.cues.get(i);
            if (cue.end() <= time) continue;
            signature = signature * 31 + Double.doubleToLongBits(cue.start()) + Double.doubleToLongBits(cue.end()) + 1;
            if (into != null) into.add(cue);
        }
        return signature;
    }
}
