package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;
import android.text.BidiFormatter;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * now_playing: a small glass player between the clock and the dock. It shows what an app plays right now, from the
 * app's own MediaSession, with previous, play/pause, next and a button that opens the app; with no session it shows
 * what was last played, with that button alone. Which session, which controls and where: {@link NowPlayingRules}.
 *
 * Everything is a callback, nothing is polled, and nothing is registered while Home is off screen. Android lists
 * other apps' sessions only to an app with an allowed notification listener: {@link GuardRevival}, which reads no
 * notification. Without that access the player stays hidden. The session handling started from drkdw's
 * now_playing bar (cleanyourtv pull request 2730). One class for the listeners, rather than a lambda each, to keep
 * the APK small.
 */
final class NowPlaying extends RecyclerView.OnScrollListener implements MediaSessionManager.OnActiveSessionsChangedListener,
        View.OnClickListener, View.OnKeyListener, View.OnFocusChangeListener, View.OnLayoutChangeListener {

    private static final String PREFS = "now_playing", ART_FILE = "now_playing.png";
    /** Covers and the last played record, one task at a time; its thread only starts with the first one. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    /** The player of the Home on screen, for the notification listener's news. */
    private static NowPlaying visible;

    private final MainActivity home;
    private final Handler main;
    private final MediaSessionManager manager;
    private final ComponentName listener;
    private final RecyclerView grid;
    private final View header, hero, racePanel;
    private final ViewGroup card;
    private final ImageView art;
    private final TextView kicker, title, artist;
    /** Previous, play/pause, next, open: button i is the control 1 << i of NowPlayingRules. */
    private final TextView[] buttons = new TextView[4];
    private final float density;

    private final List<Session> sessions = new ArrayList<>();
    private final Runnable connect = this::connect, update = this::update, settle = this::settle;
    private boolean started, granted;
    private Session live;
    private Item last;
    /** The card's place, or -1 without room for it. */
    private int top = -1;
    /** The live player has the space, so the race panel stands back. */
    private boolean wins;
    /** The controls on the card now, as NowPlayingRules bits. */
    private int shown;
    /** The app of the live session as last looked up. */
    private App app;
    private Bitmap shownArt;
    private int toggleIcon;
    private long enteredAt;

    /** An app as the card names it, and what opens it: null when it has no screen, or is gone or disabled. */
    private static final class App {
        final String pkg, label;
        final Intent open;

        App(PackageManager pm, String pkg) {
            this.pkg = pkg;
            String name = "";
            try {
                name = NowPlayingRules.clean(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            } catch (PackageManager.NameNotFoundException e) {
                // Not visible to us: the card leaves its name out.
            }
            label = name;
            Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
            open = i != null ? i : pm.getLaunchIntentForPackage(pkg);
        }
    }

    /** What was last played. */
    private static final class Item {
        final App app;
        final String title, artist;
        final Bitmap art;

        Item(App app, String title, String artist, Bitmap art) {
            this.app = app;
            this.title = title;
            this.artist = artist;
            this.art = art;
        }

        boolean same(Item o) {
            return o != null && app.pkg.equals(o.app.pkg) && title.equals(o.title) && artist.equals(o.artist)
                    && (art == null ? o.art == null : o.art != null && art.sameAs(o.art));
        }
    }

    /** One followed session. The metadata itself is not kept: it carries the app's full-size cover. */
    private final class Session extends MediaController.Callback {
        final MediaController controller;
        final NowPlayingRules.Track track = new NowPlayingRules.Track();
        /** Counts metadata changes, so a cover that arrives late is not put on the next track. */
        int version = 1, asked;
        boolean artReady;
        Bitmap cover;

        Session(MediaController controller) {
            this.controller = controller;
            track.pkg = controller.getPackageName();
        }

        void read(PlaybackState s) {
            track.state = s == null ? PlaybackState.STATE_NONE : s.getState();
            track.actions = s == null ? 0 : s.getActions();
            track.updated = s == null ? 0 : s.getLastPositionUpdateTime();
        }

        void read(MediaMetadata m) {
            version++;
            track.title = m == null ? "" : NowPlayingRules.first(m.getText(MediaMetadata.METADATA_KEY_TITLE),
                    m.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
            track.artist = m == null ? "" : NowPlayingRules.first(m.getText(MediaMetadata.METADATA_KEY_ARTIST),
                    m.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                    m.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE));
        }

        @Override public void onPlaybackStateChanged(PlaybackState state) {
            if (!sessions.contains(this)) return;   // let go of while this was on its way
            read(state);
            choose();
        }

        @Override public void onMetadataChanged(MediaMetadata metadata) {
            if (!sessions.contains(this)) return;
            read(metadata);
            choose();
        }

        @Override public void onSessionDestroyed() {
            controller.unregisterCallback(this);
            if (sessions.remove(this)) choose();
        }
    }

    NowPlaying(MainActivity home, Handler main) {
        this.home = home;
        this.main = main;
        density = home.getResources().getDisplayMetrics().density;
        manager = home.getSystemService(MediaSessionManager.class);
        listener = new ComponentName(home, GuardRevival.class);
        grid = home.findViewById(R.id.grid);
        header = (View) home.findViewById(R.id.leftBlock).getParent();
        hero = home.findViewById(R.id.hero);
        racePanel = home.findViewById(R.id.racePanel);
        card = (ViewGroup) ((ViewStub) home.findViewById(R.id.nowPlaying)).inflate();
        card.setVisibility(View.GONE);
        art = card.findViewById(R.id.nowArt);
        ViewGroup texts = card.findViewById(R.id.nowTexts), controls = card.findViewById(R.id.nowControls);
        kicker = (TextView) texts.getChildAt(0);
        title = (TextView) texts.getChildAt(1);
        artist = (TextView) texts.getChildAt(2);
        for (int i = 0; i < buttons.length; i++) {
            TextView b = buttons[i] = (TextView) controls.getChildAt(i);
            b.setOnClickListener(this);
            b.setOnKeyListener(this);
            b.setOnFocusChangeListener(this);
        }
        if (home.getResources().getBoolean(R.bool.rtl_menu_bar)) {
            // Hebrew Home is mirrored by hand (layout-iw): the cover sits right, under the clock, the controls left.
            card.removeView(controls);
            card.addView(controls, 0);
            card.removeView(art);
            card.addView(art);
            for (int i = 0; i < 3; i++) ((TextView) texts.getChildAt(i)).setGravity(Gravity.RIGHT);
        }
        grid.addOnScrollListener(this);
        for (View v : new View[]{grid, header, hero}) v.addOnLayoutChangeListener(this);
    }

    // ---- sessions --------------------------------------------------------------------------------

    /**
     * Home is on screen. Reading the sessions takes a few binder calls, so it waits until the first frame is out, as
     * the pills do: the main thread holds a delayed message back while a scheduled frame has not been drawn.
     */
    void start() {
        started = true;
        visible = this;
        main.postDelayed(connect, 32);
    }

    /** Home is off screen: nothing stays registered, and whatever is still on its way is dropped. */
    void stop() {
        started = false;
        if (visible == this) visible = null;
        main.removeCallbacks(connect);
        disconnect();
    }

    /** The notification listener was connected (its access may be new) or let go of (it may be gone). */
    static void accessChanged(boolean connected) {
        if (visible != null && !(connected && visible.granted)) visible.connect();
    }

    /** An app was installed, removed, disabled or updated while Home is on screen. */
    void packagesChanged() {
        app = null;
        if (started) connect();
    }

    private void connect() {
        if (!started) return;
        disconnect();
        granted = false;
        try {
            if (manager != null) {
                manager.addOnActiveSessionsChangedListener(this, listener, main);
                List<MediaController> now = manager.getActiveSessions(listener);
                granted = true;
                loadLast();
                onActiveSessionsChanged(now);
                return;
            }
        } catch (SecurityException e) {
            // The access is not allowed, or no longer.
            disconnect();
        }
        choose();
    }

    private void disconnect() {
        if (manager != null) manager.removeOnActiveSessionsChangedListener(this);
        for (Session s : sessions) s.controller.unregisterCallback(s);
        sessions.clear();
    }

    /** Follows every session, so an app that starts playing after Home opened shows up too. */
    @Override public void onActiveSessionsChanged(List<MediaController> list) {
        if (!started) return;
        List<Session> old = new ArrayList<>(sessions);
        sessions.clear();
        if (list != null) {
            for (MediaController c : list) {
                Session s = null;
                for (Session o : old) if (o.controller.getSessionToken().equals(c.getSessionToken())) s = o;
                if (s == null) {
                    s = new Session(c);
                    c.registerCallback(s, main);   // before reading, so no change falls in between
                    s.read(c.getPlaybackState());
                    s.read(c.getMetadata());
                }
                old.remove(s);
                sessions.add(s);
            }
        }
        for (Session o : old) o.controller.unregisterCallback(o);
        choose();
    }

    private void choose() {
        List<NowPlayingRules.Track> tracks = new ArrayList<>();
        for (Session s : sessions) tracks.add(s.track);
        int i = NowPlayingRules.choose(tracks);
        live = i < 0 ? null : sessions.get(i);
        if (live != null) {
            if (app == null || !app.pkg.equals(live.track.pkg)) app = new App(home.getPackageManager(), live.track.pkg);
            loadCover(live, app);
        }
        update();
    }

    // ---- covers and the last played record -------------------------------------------------------

    /** The cover for the session's track, and with it the record of what was last played. */
    private void loadCover(Session s, App from) {
        if (s.asked == s.version) return;
        int version = s.asked = s.version;
        String name = s.track.title, by = s.track.artist;
        Item before = last;
        IO.execute(() -> {
            // Read again here: a full-size cover then never crosses over on the main thread's account.
            Bitmap b = NowPlayingArt.load(home, s.controller.getMetadata(), from.pkg, artSize());
            Item item = new Item(from, name, by, b);
            // An app without a screen of its own (a cast receiver) could not be opened from the record.
            boolean record = from.open != null;
            if (record && !item.same(before)) save(home, item);
            main.post(() -> {
                if (record) last = item;
                if (version != s.version) return;
                s.cover = b;
                s.artReady = true;
                if (started && live == s) show();
            });
        });
    }

    private void loadLast() {
        IO.execute(() -> {
            Item item = read();
            main.post(() -> {
                last = item;
                if (started) show();
            });
        });
    }

    private int artSize() {
        return Math.round(64 * density);
    }

    private static File artFile(Context ctx) {
        return new File(ctx.getFilesDir(), ART_FILE);
    }

    private static void save(Context ctx, Item item) {
        File file = artFile(ctx), fresh = new File(file.getPath() + ".new");
        boolean ok = false;
        if (item.art != null) {
            try (FileOutputStream out = new FileOutputStream(fresh)) {
                ok = item.art.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (IOException e) {
                // No room: the app's icon stands in for the cover next time.
            }
        }
        if (!ok || !fresh.renameTo(file)) {
            fresh.delete();
            file.delete();
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("package", item.app.pkg)
                .putString("title", item.title).putString("artist", item.artist).commit();
    }

    /** The record, or null when there is none or its app is no longer there to open. */
    private Item read() {
        SharedPreferences p = home.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String pkg = p.getString("package", null);
        if (pkg == null) return null;
        App a = new App(home.getPackageManager(), pkg);
        if (a.open == null) return null;
        Bitmap b = BitmapFactory.decodeFile(artFile(home).getPath());
        if (b == null) b = NowPlayingArt.load(home, null, pkg, artSize());
        return new Item(a, p.getString("title", ""), p.getString("artist", ""), b);
    }

    // ---- the card --------------------------------------------------------------------------------

    private int mode() {
        return NowPlayingRules.mode(granted, top >= 0, live != null, last != null,
                racePanel.getVisibility() == View.VISIBLE);
    }

    /** The live player has the race panel's space (MainActivity.updatePanel). */
    boolean wins() {
        return wins;
    }

    private void update() {
        boolean w = mode() == NowPlayingRules.LIVE;
        if (w == wins) {
            show();
            return;
        }
        wins = w;
        home.updatePanel();   // which shows the card too
    }

    /** Draws the card as things stand; views are only touched where something changed. */
    void show() {
        int mode = mode();
        if (mode == NowPlayingRules.HIDDEN) {
            if (card.getVisibility() == View.GONE) return;
            if (card.hasFocus()) home.focusDock();
            card.setVisibility(View.GONE);
            return;
        }
        boolean on = mode == NowPlayingRules.LIVE;
        App a = on ? app : last.app;
        text(kicker, on ? a.label : home.getString(R.string.now_last_played,
                BidiFormatter.getInstance().unicodeWrap(a.label)));
        text(title, on ? live.track.title : last.title);
        text(artist, on ? live.track.artist : last.artist);
        // The next track's cover takes a moment: the one before stays until it is there.
        Bitmap b = !on ? last.art : live.artReady ? live.cover : shownArt;
        if (b != shownArt) art.setImageBitmap(shownArt = b);
        boolean playing = on && NowPlayingRules.playing(live.track.state);
        int icon = playing ? R.drawable.ic_pause : R.drawable.ic_play;
        if (icon != toggleIcon) {
            toggleIcon = icon;
            buttons[1].setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            buttons[1].setContentDescription(home.getString(playing ? R.string.now_pause : R.string.now_play));
        }
        buttons[3].setContentDescription(home.getString(R.string.library_open) + " " + a.label);
        int focused = focused();
        showControls(!on ? NowPlayingRules.OPEN : NowPlayingRules.keepFocused(
                NowPlayingRules.controls(live.track.state, live.track.actions, a.open != null), focused), focused);
        card.setVisibility(View.VISIBLE);
    }

    /** Shows the new controls, moves focus off one that goes, and only then hides it. */
    private void showControls(int controls, int focused) {
        shown = controls;
        for (int i = 0; i < buttons.length; i++) if ((controls & 1 << i) != 0) buttons[i].setVisibility(View.VISIBLE);
        if ((focused & ~controls) != 0) {
            if (controls == 0) home.focusDock();
            else button(NowPlayingRules.entry(controls)).requestFocus();
        }
        for (int i = 0; i < buttons.length; i++) if ((controls & 1 << i) == 0) buttons[i].setVisibility(View.GONE);
    }

    private static void text(TextView v, String text) {
        if (!text.contentEquals(v.getText())) v.setText(text);
        v.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private TextView button(int control) {
        return buttons[Integer.numberOfTrailingZeros(control)];
    }

    /** The control with focus, or 0. */
    private int focused() {
        for (int i = 0; i < buttons.length; i++) if (buttons[i].isFocused()) return 1 << i;
        return 0;
    }

    /** Just above the dock (or the dock's title), riding up with the tiles and gone well before it meets the clock. */
    private void place() {
        int below = ((View) grid.getParent()).getTop() + grid.getPaddingTop();
        // The title sits 40dp above the dock tiles (MainActivity.showHero), and those 14dp into the dock band.
        if (hero.getVisibility() == View.VISIBLE) below -= Math.round(26 * density) + hero.getHeight();
        int now = NowPlayingRules.top(header.getBottom(), below, card.getLayoutParams().height, Math.round(16 * density));
        boolean flipped = now >= 0 != top >= 0;
        top = now;
        if (flipped) main.post(update);   // not from here: this can run inside a layout pass
        int shift = 0;
        if (grid.canScrollVertically(-1)) {
            RecyclerView.ViewHolder dock = grid.findViewHolderForAdapterPosition(0);
            shift = dock == null ? grid.getHeight()
                    : Math.max(0, grid.getPaddingTop() + Math.round(6 * density) - dock.itemView.getTop());
        }
        card.setTranslationY(top - shift);
        card.setAlpha(NowPlayingRules.alpha(shift, top, header.getBottom()));
    }

    @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
        place();
    }

    @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
        place();
    }

    // ---- remote ----------------------------------------------------------------------------------

    /**
     * Up from the dock or Down from the top bar: onto play/pause, or open. False when there is nothing to focus.
     * The card blocks focus at any other time, or a Home that opens with nothing focused would start on it.
     */
    boolean takeFocus() {
        if (card.getVisibility() != View.VISIBLE || shown == 0) return false;
        card.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        enteredAt = SystemClock.uptimeMillis();
        return button(NowPlayingRules.entry(shown)).requestFocus();
    }

    @Override public void onFocusChange(View v, boolean focused) {
        if (!focused) main.post(settle);   // once the new focus is in place
    }

    private void settle() {
        if (!card.hasFocus()) card.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        show();   // a skip button kept only for its focus can go now
    }

    @Override public boolean onKey(View v, int code, KeyEvent event) {
        boolean up = code == KeyEvent.KEYCODE_DPAD_UP, right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean vertical = up || code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (event.getAction() != KeyEvent.ACTION_DOWN || !vertical && !right && code != KeyEvent.KEYCODE_DPAD_LEFT) {
            return false;
        }
        if (vertical) {
            // A remote's key helper can deliver the press that led here a second time.
            if (event.getEventTime() - enteredAt < 100) return true;
            if (up) home.focusTopBar();
            else home.focusDock();
            v.playSoundEffect(up ? SoundEffectConstants.NAVIGATION_UP : SoundEffectConstants.NAVIGATION_DOWN);
            return true;
        }
        int from = focused(), to = NowPlayingRules.step(shown, from, right);
        if (to != from) {
            button(to).requestFocus();
            v.playSoundEffect(right ? SoundEffectConstants.NAVIGATION_RIGHT : SoundEffectConstants.NAVIGATION_LEFT);
        }
        return true;
    }

    @Override public void onClick(View v) {
        boolean on = mode() == NowPlayingRules.LIVE;
        if (v == buttons[3]) {
            App a = on ? app : last == null ? null : last.app;
            if (a != null && a.open != null) home.open(new Intent(a.open));
            return;
        }
        if (!on) return;
        MediaController.TransportControls t = live.controller.getTransportControls();
        if (v == buttons[0]) t.skipToPrevious();
        else if (v == buttons[2]) t.skipToNext();
        else if (NowPlayingRules.playing(live.track.state)) t.pause();
        else t.play();
    }
}
