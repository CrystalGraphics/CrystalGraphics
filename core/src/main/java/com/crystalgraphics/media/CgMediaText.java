package com.crystalgraphics.media;

import com.crystalgraphics.media.subtitle.CgSubtitles;
import com.crystalgraphics.media.subtitle.CgTextCue;
import com.crystalgraphics.storage.web.CgByteSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.ArrayList;
import java.util.Set;
import java.util.HashSet;
import java.util.Arrays;
import com.crystalgraphics.media.demux.CgDemuxer;
import java.util.List;
import java.util.function.Supplier;

/** A player's text tracks and which is shown. Guarded by the player's lock. */
final class CgMediaText {

    private static final class Track {
        private final CgMediaTrack info;
        /** By start, then as they came. */
        private final List<CgTextCue> cues = new ArrayList<>();
        /** An ASS track's header, or a whole script; null for a track of cues. */
        private byte[] script;
        private boolean whole;
        /** What reads a track not yet shown; null once asked, or where it came with its cues. */
        private Callable<byte[]> unread;
        private Supplier<List<CgDemuxer.Font>> fonts = List::of;
        private final List<CgMediaAss.Event> events = new ArrayList<>();
        private final Set<Long> had = new HashSet<>();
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
    /** The shown track's renderer where it is ASS. Read without the lock by the video. */
    private volatile CgMediaAss ass;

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

    /** A track read when it is first shown. */
    void add(CgMediaTrack info, Callable<byte[]> unread) {
        Track track = new Track(info);
        track.unread = unread;
        tracks.add(track);
    }

    /** What has to be read for track {@code index} now it shows, or null; asked once. */
    Callable<byte[]> reading(int index) {
        if (index < 0 || index >= tracks.size()) return null;
        Track track = tracks.get(index);
        Callable<byte[]> unread = track.unread;
        track.unread = null;
        return unread;
    }

    /** The cues of a track read late, sorted; or nothing, and it is asked for again when next shown. */
    void read(int index, List<CgTextCue> cues, Callable<byte[]> again) {
        Track track = tracks.get(index);
        if (cues == null) {
            track.unread = again;
            return;
        }
        for (CgTextCue cue : cues) track.longest = Math.max(track.longest, cue.end() - cue.start());
        track.cues.addAll(cues);
    }

    /** A new track holding {@code cues}, which are sorted. */
    void add(CgMediaTrack info, List<CgTextCue> cues) {
        Track track = new Track(info);
        for (CgTextCue cue : cues) track.longest = Math.max(track.longest, cue.end() - cue.start());
        track.cues.addAll(cues);
        tracks.add(track);
    }

    /** An embedded ASS track: its header and the file's fonts, asked for once it shows. */
    void add(CgMediaTrack info, byte[] header, Supplier<List<CgDemuxer.Font>> fonts) {
        Track track = new Track(info);
        track.script = header;
        track.fonts = fonts;
        tracks.add(track);
    }

    /** A whole ASS file. */
    void add(CgMediaTrack info, byte[] script) {
        Track track = new Track(info);
        track.script = script;
        track.whole = true;
        tracks.add(track);
    }

    static boolean isAss(byte[] file) {
        int at = file.length > 3 && (file[0] & 0xFF) == 0xEF && (file[1] & 0xFF) == 0xBB && (file[2] & 0xFF) == 0xBF ? 3 : 0;
        String head = "[Script Info]";
        if (file.length - at < head.length()) return false;
        return new String(file, at, head.length(), StandardCharsets.US_ASCII).equalsIgnoreCase(head);
    }

    /** The renderer of the shown track where it is ASS, else null. Any thread. */
    CgMediaAss ass() {
        return ass;
    }

    /** Frees the renderer. */
    void close() {
        CgMediaAss old = ass;
        ass = null;
        if (old != null) old.close();
    }

    int showing() {
        return showing;
    }

    void show(int index) {
        int to = index < 0 || index >= tracks.size() ? -1 : index;
        if (to == showing) return;
        showing = to;
        close();
        Track track = to < 0 ? null : tracks.get(to);
        if (track == null || track.script == null) return;
        CgMediaAss made = new CgMediaAss(track.script, track.whole, track.fonts);
        for (CgMediaAss.Event event : track.events) made.add(event);
        ass = made;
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
        if (track.script != null) {
            // Read again after a seek
            if (track.events.size() < CgSubtitles.MOST && track.had.add(start * 1_000_003 + Arrays.hashCode(data))) {
                CgMediaAss.Event event = new CgMediaAss.Event(start, duration, data);
                track.events.add(event);
                if (ass != null && showing >= 0 && tracks.get(showing) == track) ass.add(event);
            }
            return;
        }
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
