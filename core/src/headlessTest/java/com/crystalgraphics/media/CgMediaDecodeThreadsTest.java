package com.crystalgraphics.media;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class CgMediaDecodeThreadsTest {

    @Test
    public void threadsFollowTheSizeAndStayWithinHalfTheCores() {
        assertEquals(2, CgMediaPlayer.decodeThreads(1280, 720, 16));
        assertEquals(3, CgMediaPlayer.decodeThreads(1920, 1080, 16));
        assertEquals(8, CgMediaPlayer.decodeThreads(3840, 2160, 16));
        assertEquals(12, CgMediaPlayer.decodeThreads(3840, 2160, 32));
        assertEquals(1, CgMediaPlayer.decodeThreads(3840, 2160, 2));
    }
}
