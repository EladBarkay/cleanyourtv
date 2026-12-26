package com.gathin.tvhome;

import android.media.session.PlaybackState;

import java.util.List;

/** now_playing's decisions, free of Android calls: which session to show, with which controls, and where. */
final class NowPlayingRules {

    /** What the player knows of one media session, copied out of its metadata and playback state. */
    static final class Track {
        String pkg = "", title = "", artist = "";
        int state;
        long actions;
        /** PlaybackState's last update, on the elapsed-realtime clock: for a paused session, when it was paused. */
        long updated;
    }

    static final int HIDDEN = 0, LAST_PLAYED = 1, LIVE = 2;
    /** The controls as bits, in the order they stand on the card. */
    static final int PREVIOUS = 1, TOGGLE = 2, NEXT = 4, OPEN = 8;

    private NowPlayingRules() {
    }

    /** Playing or about to: buffering, connecting and skipping count, so the player holds still through Next. */
    static boolean playing(int state) {
        return state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_FAST_FORWARDING
                || state == PlaybackState.STATE_REWINDING || state == PlaybackState.STATE_BUFFERING
                || state == PlaybackState.STATE_CONNECTING || state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
                || state == PlaybackState.STATE_SKIPPING_TO_NEXT || state == PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM;
    }

    /**
     * The session to show: the first one playing (Android lists the most relevant first), else the one paused last,
     * else -1. One without a title says nothing worth showing, and stopped, failed or idle ones are over.
     */
    static int choose(List<Track> tracks) {
        int paused = -1;
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.get(i);
            if (t.title.isEmpty()) continue;
            if (playing(t.state)) return i;
            if (t.state == PlaybackState.STATE_PAUSED
                    && (paused < 0 || t.updated > tracks.get(paused).updated)) paused = i;
        }
        return paused;
    }

    /**
     * What the card shows. A live session wins the space over the race or game_day panel, and that panel wins it over
     * the last played title. Nothing shows without the notification access, or where the card has no room.
     */
    static int mode(boolean granted, boolean room, boolean live, boolean last, boolean panel) {
        if (!granted || !room) return HIDDEN;
        if (live) return LIVE;
        return last && !panel ? LAST_PLAYED : HIDDEN;
    }

    /**
     * The live controls. Previous and next only where the app says it takes them; play/pause also for an app that
     * declares nothing at all, but not for one that declares other actions without it (a live stream).
     */
    static int controls(int state, long actions, boolean canOpen) {
        int out = canOpen ? OPEN : 0;
        if ((actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0) out |= PREVIOUS;
        if ((actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0) out |= NEXT;
        long toggle = PlaybackState.ACTION_PLAY_PAUSE
                | (playing(state) ? PlaybackState.ACTION_PAUSE : PlaybackState.ACTION_PLAY);
        if (actions == 0 || (actions & toggle) != 0) out |= TOGGLE;
        return out;
    }

    /**
     * The controls to draw while {@code focused} holds focus (0 for none). Apps drop their skip actions for a moment
     * between tracks: a focused skip button stays until focus leaves it, or a second press of Next would hit Pause.
     */
    static int keepFocused(int controls, int focused) {
        return controls | (focused & (PREVIOUS | NEXT));
    }

    /** The control that takes focus on the way in, or when the focused one goes: play/pause, else open, else any. */
    static int entry(int controls) {
        if ((controls & TOGGLE) != 0) return TOGGLE;
        if ((controls & OPEN) != 0) return OPEN;
        return Integer.lowestOneBit(controls);
    }

    /** The next shown control to the right or left of {@code from}; {@code from} itself at the end of the row. */
    static int step(int controls, int from, boolean right) {
        for (int c = right ? from << 1 : from >> 1; c >= PREVIOUS && c <= OPEN; c = right ? c << 1 : c >> 1) {
            if ((controls & c) != 0) return c;
        }
        return from;
    }

    /** The card's top edge, {@code gap} above what is below it; -1 when that would run into the header. */
    static int top(int headerBottom, int below, int height, int gap) {
        int top = below - gap - height;
        return top >= headerBottom + gap / 2 ? top : -1;
    }

    /**
     * Opacity once the grid has scrolled the dock, and the card with it, up by {@code shift}: gone halfway
     * to the header, so no ghost of it stays above the dock while the first row below is browsed.
     */
    static float alpha(int shift, int top, int headerBottom) {
        return Math.max(0f, Math.min(1f, 1f - 2f * shift / Math.max(1, top - headerBottom)));
    }

    /**
     * A title or artist as one line. Line breaks and explicit bidi controls, which could reorder the text around
     * them, become spaces; the letters keep their own direction, and joiners (Persian, emoji) stay.
     */
    static String clean(CharSequence s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 200; i++) {
            char c = s.charAt(i);
            boolean blank = Character.isWhitespace(c) || Character.isISOControl(c)
                    || c >= '\u202A' && c <= '\u202E' || c >= '\u2066' && c <= '\u2069';
            if (!blank) b.append(c);
            else if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
        }
        return b.toString().trim();
    }

    /** The first of these with something in it. */
    static String first(CharSequence... texts) {
        for (CharSequence t : texts) {
            String s = clean(t);
            if (!s.isEmpty()) return s;
        }
        return "";
    }

    /** BitmapFactory's inSampleSize: the largest power of two that keeps the shorter side at {@code size} or more. */
    static int sample(int width, int height, int size) {
        int s = 1;
        while (Math.min(width, height) / (s * 2) >= size) s *= 2;
        return s;
    }
}
