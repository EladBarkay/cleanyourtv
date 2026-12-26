package com.gathin.tvhome;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;

/** now_playing's small rounded cover. Everything here runs off the main thread, and nothing goes online. */
final class NowPlayingArt {
    private static final String[] BITMAPS = {MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON};
    private static final String[] URIS = {MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI};

    private NowPlayingArt() {
    }

    /** The session's own picture, from a bitmap or a content:// address, else the app's icon, else null. */
    static Bitmap load(Context ctx, MediaMetadata m, String pkg, int size) {
        try {
            if (m != null) {
                for (String key : BITMAPS) {
                    Bitmap b = m.getBitmap(key);
                    if (b != null) return cover(b, size);
                }
                for (String key : URIS) {
                    Bitmap b = read(ctx.getContentResolver(), m.getString(key), size);
                    if (b != null) return cover(b, size);
                }
            }
        } catch (RuntimeException e) {
            // A broken picture: the icon stands in for it.
        }
        return icon(ctx, pkg, size);
    }

    private static Bitmap read(ContentResolver cr, String address, int size) {
        if (address == null) return null;
        Uri uri = Uri.parse(address);
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return null;   // https: no network here
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try {
            try (InputStream in = cr.openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            o.inJustDecodeBounds = false;
            o.inSampleSize = NowPlayingRules.sample(o.outWidth, o.outHeight, size);
            try (InputStream in = cr.openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, o);
            }
        } catch (IOException | RuntimeException e) {
            return null;   // gone, or the app keeps it to itself
        }
    }

    /** The middle square of the picture, scaled down and rounded; the original is not kept. */
    private static Bitmap cover(Bitmap b, int size) {
        // A hardware bitmap cannot be drawn into a software one.
        if (b.getConfig() == Bitmap.Config.HARDWARE) b = b.copy(Bitmap.Config.ARGB_8888, false);
        // Halve it while it is much larger: one bilinear step from 640 px down to 128 leaves jagged edges.
        for (int s = NowPlayingRules.sample(b.getWidth(), b.getHeight(), size); s > 1; s /= 2) {
            b = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
        }
        float scale = size / (float) Math.min(b.getWidth(), b.getHeight());
        Matrix fit = new Matrix();
        fit.setScale(scale, scale);
        fit.postTranslate((size - b.getWidth() * scale) / 2, (size - b.getHeight() * scale) / 2);
        BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        shader.setLocalMatrix(fit);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        paint.setShader(shader);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawRoundRect(0, 0, size, size, radius(size), radius(size), paint);
        return out;
    }

    /** The square icon rather than the wide banner, which a square would cut the app's name off. */
    private static Bitmap icon(Context ctx, String pkg, int size) {
        try {
            Drawable icon = ctx.getPackageManager().getApplicationIcon(pkg);
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Path round = new Path();
            round.addRoundRect(0, 0, size, size, radius(size), radius(size), Path.Direction.CW);
            c.clipPath(round);
            icon.setBounds(0, 0, size, size);
            icon.draw(c);
            return out;
        } catch (Exception e) {
            return null;   // not visible to us, or an icon that does not draw: the card shows the text alone
        }
    }

    /** 9dp at 64dp: the card's 21dp corner less its 12dp padding, so the two curves run parallel. */
    private static float radius(int size) {
        return size * 9 / 64f;
    }
}
