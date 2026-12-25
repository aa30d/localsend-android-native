package com.localsend.nativeclient;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Tiny read-only FileProvider replacement (no AndroidX): lets other apps open received files
 * through content:// URIs, required on Android 7+ where file:// URIs are rejected.
 * Not exported; access is granted per URI with FLAG_GRANT_READ_URI_PERMISSION.
 */
public final class FilesProvider extends ContentProvider {

    static String authority(Context c) {
        return c.getPackageName() + ".files";
    }

    /** A URI other apps can open for {@code f} (file:// before Android 7, where it is fine). */
    public static Uri uriFor(Context c, File f) {
        if (Build.VERSION.SDK_INT < 24) return Uri.fromFile(f);
        return new Uri.Builder().scheme("content").authority(authority(c))
                .appendPath("f").appendEncodedPath(Uri.encode(f.getAbsolutePath(), "/").substring(1)).build();
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        String path = uri.getPath();
        if (path == null || !path.startsWith("/f/")) throw new FileNotFoundException(String.valueOf(uri));
        File f = new File(path.substring(2));
        try {
            String canon = f.getCanonicalPath();
            if (!allowed(canon)) throw new FileNotFoundException("Not shareable: " + canon);
            return new File(canon);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    /** Only files below the save folders (the public one, a custom one, or the app's). */
    private boolean allowed(String canon) throws IOException {
        Context c = getContext();
        File[] roots = {
                LocalSendApp.getSaveDir(), LocalSendApp.publicSaveDir(),
                c != null ? LocalSendApp.privateSaveDir(c) : null,
                android.os.Environment.getExternalStorageDirectory(),
        };
        for (File r : roots) {
            if (r == null) continue;
            String rp = r.getCanonicalPath();
            if (canon.equals(rp) || canon.startsWith(rp + "/")) return true;
        }
        return false;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f;
        try {
            f = fileFor(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] cols = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
        }
        c.addRow(row);
        return c;
    }

    @Override
    public String getType(Uri uri) {
        String p = uri.getLastPathSegment();
        return p == null ? "application/octet-stream" : Engine.guessMime(p);
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && mode.contains("w")) throw new SecurityException("read-only");
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
