package cz.cartkit.app.lists;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.FileNotFoundException;
import java.io.IOException;

/** The standalone test APK serves only generated PNGs. Neither URI resolves to a file. */
public class TestImageProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "image/png"; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        boolean large = "/large.png".equals(uri.getPath());
        if (!"r".equals(mode) || (!large && !"/small.png".equals(uri.getPath()))) {
            throw new FileNotFoundException();
        }
        return openPipeHelper(uri, "image/png", null, large, (pipe, unused, mime, options, big) -> {
            Bitmap bitmap = Bitmap.createBitmap(big ? 3000 : 100, big ? 2000 : 120, Bitmap.Config.ARGB_8888);
            try (ParcelFileDescriptor.AutoCloseOutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(pipe)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
            } catch (IOException ignored) {
                // A cancelled reader can close its end of the pipe.
            } finally {
                bitmap.recycle();
            }
        });
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
