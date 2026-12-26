package com.gathin.tvhome;

import static com.gathin.tvhome.NowPlayingRules.HIDDEN;
import static com.gathin.tvhome.NowPlayingRules.LAST_PLAYED;
import static com.gathin.tvhome.NowPlayingRules.LIVE;
import static com.gathin.tvhome.NowPlayingRules.NEXT;
import static com.gathin.tvhome.NowPlayingRules.OPEN;
import static com.gathin.tvhome.NowPlayingRules.PREVIOUS;
import static com.gathin.tvhome.NowPlayingRules.TOGGLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.session.PlaybackState;

import org.junit.Test;

import java.text.Bidi;
import java.util.Arrays;
import java.util.Collections;

/** Plain JVM tests for now_playing: the session it shows, its controls, the D-pad between them and its place. */
public class NowPlayingRulesTest {
    private static final long SKIPS = PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SKIP_TO_NEXT;

    private static NowPlayingRules.Track track(String title, int state, long updated) {
        NowPlayingRules.Track t = new NowPlayingRules.Track();
        t.title = title;
        t.state = state;
        t.updated = updated;
        return t;
    }

    private static int choose(NowPlayingRules.Track... tracks) {
        return NowPlayingRules.choose(Arrays.asList(tracks));
    }

    // ---- which session ---------------------------------------------------------------------------

    @Test
    public void aPlayingSessionBeatsAPausedOneWhateverTheOrder() {
        assertEquals(1, choose(track("a", PlaybackState.STATE_PAUSED, 900), track("b", PlaybackState.STATE_PLAYING, 1)));
        assertEquals(0, choose(track("a", PlaybackState.STATE_PLAYING, 1), track("b", PlaybackState.STATE_PLAYING, 900)));
    }

    @Test
    public void amongPausedOnesTheLastPausedShows() {
        assertEquals(1, choose(track("a", PlaybackState.STATE_PAUSED, 100), track("b", PlaybackState.STATE_PAUSED, 300),
                track("c", PlaybackState.STATE_PAUSED, 200)));
        // The same time, or none given: Android's own order.
        assertEquals(0, choose(track("a", PlaybackState.STATE_PAUSED, 0), track("b", PlaybackState.STATE_PAUSED, 0)));
    }

    @Test
    public void bufferingAndSkippingCountAsPlaying() {
        for (int s : new int[]{PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
                PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
                PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM, PlaybackState.STATE_FAST_FORWARDING,
                PlaybackState.STATE_REWINDING}) assertTrue(NowPlayingRules.playing(s));
        assertFalse(NowPlayingRules.playing(PlaybackState.STATE_PAUSED));
        assertFalse(NowPlayingRules.playing(PlaybackState.STATE_ERROR));
    }

    @Test
    public void idleFailedStoppedAndUntitledSessionsAreSkipped() {
        // com.android.bluetooth keeps such a session on many TVs.
        assertEquals(-1, choose(track("a", PlaybackState.STATE_ERROR, 9), track("b", PlaybackState.STATE_NONE, 9),
                track("c", PlaybackState.STATE_STOPPED, 9), track("", PlaybackState.STATE_PLAYING, 9)));
        assertEquals(2, choose(track("", PlaybackState.STATE_PLAYING, 9), track("b", PlaybackState.STATE_ERROR, 9),
                track("c", PlaybackState.STATE_PAUSED, 1)));
        assertEquals(-1, NowPlayingRules.choose(Collections.emptyList()));
    }

    // ---- what shows ------------------------------------------------------------------------------

    @Test
    public void liveThenThePanelThenLastPlayed() {
        assertEquals(LIVE, NowPlayingRules.mode(true, true, true, true, true));
        assertEquals(LIVE, NowPlayingRules.mode(true, true, true, false, false));
        assertEquals(HIDDEN, NowPlayingRules.mode(true, true, false, true, true));
        assertEquals(LAST_PLAYED, NowPlayingRules.mode(true, true, false, true, false));
        assertEquals(HIDDEN, NowPlayingRules.mode(true, true, false, false, false));
    }

    @Test
    public void nothingShowsWithoutTheAccessOrTheRoom() {
        assertEquals(HIDDEN, NowPlayingRules.mode(false, true, true, true, false));
        assertEquals(HIDDEN, NowPlayingRules.mode(true, false, true, true, false));
    }

    // ---- controls --------------------------------------------------------------------------------

    @Test
    public void controlsFollowTheDeclaredActions() {
        int playing = PlaybackState.STATE_PLAYING, paused = PlaybackState.STATE_PAUSED;
        assertEquals(PREVIOUS | TOGGLE | NEXT | OPEN,
                NowPlayingRules.controls(playing, SKIPS | PlaybackState.ACTION_PAUSE, true));
        assertEquals(TOGGLE | NEXT,
                NowPlayingRules.controls(paused, PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_PLAY_PAUSE, false));
        // A live stream that takes only Stop, and one that says it can play while it already does.
        assertEquals(OPEN, NowPlayingRules.controls(playing, PlaybackState.ACTION_STOP, true));
        assertEquals(OPEN, NowPlayingRules.controls(playing, PlaybackState.ACTION_PLAY, true));
        // Nothing declared at all: play/pause is worth a try.
        assertEquals(TOGGLE | OPEN, NowPlayingRules.controls(playing, 0, true));
        assertEquals(TOGGLE, NowPlayingRules.controls(playing, 0, false));
    }

    @Test
    public void aFocusedSkipButtonOutlastsTheGapBetweenTracks() {
        assertEquals(TOGGLE | NEXT | OPEN, NowPlayingRules.keepFocused(TOGGLE | OPEN, NEXT));
        assertEquals(TOGGLE | OPEN, NowPlayingRules.keepFocused(TOGGLE | OPEN, 0));
        // Play/pause and open are not kept: focus moves on to what is left.
        assertEquals(OPEN, NowPlayingRules.keepFocused(OPEN, TOGGLE));
    }

    @Test
    public void focusEntersOnPlayPauseElseOpen() {
        assertEquals(TOGGLE, NowPlayingRules.entry(PREVIOUS | TOGGLE | NEXT | OPEN));
        assertEquals(OPEN, NowPlayingRules.entry(PREVIOUS | OPEN));
        assertEquals(NEXT, NowPlayingRules.entry(NEXT));
        assertEquals(0, NowPlayingRules.entry(0));
    }

    @Test
    public void leftAndRightWalkTheShownControlsAndStopAtTheEnds() {
        int all = PREVIOUS | TOGGLE | NEXT | OPEN;
        assertEquals(NEXT, NowPlayingRules.step(all, TOGGLE, true));
        assertEquals(PREVIOUS, NowPlayingRules.step(all, TOGGLE, false));
        assertEquals(OPEN, NowPlayingRules.step(all, OPEN, true));
        assertEquals(PREVIOUS, NowPlayingRules.step(all, PREVIOUS, false));
        // Hidden ones are stepped over.
        assertEquals(OPEN, NowPlayingRules.step(TOGGLE | OPEN, TOGGLE, true));
        assertEquals(TOGGLE, NowPlayingRules.step(TOGGLE | OPEN, OPEN, false));
        assertEquals(OPEN, NowPlayingRules.step(OPEN, OPEN, false));
    }

    // ---- place -----------------------------------------------------------------------------------

    @Test
    public void theCardSitsAboveTheDockAndNeedsRoomUnderTheHeader() {
        // 1080p at density 2: the header ends about 216, the dock band starts about 734; the card is 176 high.
        assertEquals(734 - 32 - 176, NowPlayingRules.top(216, 734, 176, 32));
        assertEquals(232, NowPlayingRules.top(216, 440, 176, 32));
        assertEquals(-1, NowPlayingRules.top(216, 439, 176, 32));
        assertEquals(-1, NowPlayingRules.top(216, 240, 176, 32));   // dock_row off: the grid starts at the top
    }

    @Test
    public void itIsGoneHalfwayToTheHeader() {
        assertEquals(1f, NowPlayingRules.alpha(0, 526, 216), 0f);
        assertEquals(0.5f, NowPlayingRules.alpha(77, 526, 216), 0.01f);
        assertEquals(0f, NowPlayingRules.alpha(155, 526, 216), 0f);
        assertEquals(0f, NowPlayingRules.alpha(267, 526, 216), 0f);   // one row down with five columns
        assertEquals(0f, NowPlayingRules.alpha(5000, 526, 216), 0f);
    }

    // ---- texts and covers ------------------------------------------------------------------------

    @Test
    public void theFirstTextWithSomethingInIt() {
        assertEquals("Song", NowPlayingRules.first(null, "  ", " Song "));
        assertEquals("", NowPlayingRules.first(null, "\n"));
        assertEquals("", NowPlayingRules.first());
    }

    @Test
    public void lineBreaksAndBidiControlsGoAndTheLettersStay() {
        assertEquals("a b", NowPlayingRules.clean("a\n\u202E b\u2069"));
        assertEquals("\u05E9\u05DC\u05D5\u05DD (Live)", NowPlayingRules.clean("\u202B\u05E9\u05DC\u05D5\u05DD (Live)\u202C"));
        assertEquals("\u0645\u06CC\u200C\u062E", NowPlayingRules.clean("\u0645\u06CC\u200C\u062E"));   // Persian joiner
        assertEquals(200, NowPlayingRules.clean(String.join("", Collections.nCopies(300, "x"))).length());
    }

    /** What the card relies on: the first strong letter sets a line's direction, whatever language Home is in. */
    @Test
    public void aCleanedHebrewTitleStillReadsRightToLeft() {
        String hebrew = NowPlayingRules.clean("\u202A\u05E9\u05DC\u05D5\u05DD Remix");
        assertFalse(new Bidi(hebrew, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight());
        String english = NowPlayingRules.clean("Remix \u05E9\u05DC\u05D5\u05DD");
        assertTrue(new Bidi(english, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight());
    }

    @Test
    public void coversAreDecodedNoLargerThanNeeded() {
        assertEquals(1, NowPlayingRules.sample(128, 128, 128));
        assertEquals(1, NowPlayingRules.sample(200, 255, 128));
        assertEquals(4, NowPlayingRules.sample(640, 640, 128));
        assertEquals(16, NowPlayingRules.sample(3000, 4000, 128));
        assertEquals(1, NowPlayingRules.sample(16, 16, 128));
    }
}
