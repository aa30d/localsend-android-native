package com.localsend.nativeclient;

import android.annotation.TargetApi;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Storage Access Framework helpers (Android 5.0+): writing received files into a folder the
 * user picked in Settings, and reading folder trees picked for sending.
 */
@TargetApi(21)
final class SafStorage {

    private static final String TAG = "SafStorage";
    private static final String DIR = DocumentsContract.Document.MIME_TYPE_DIR;
    /** parentDocUri + "/" + name -> directory document URI. */
    private static final Map<String, Uri> dirCache = new ConcurrentHashMap<>();

    private SafStorage() { }

    static Uri rootDocument(Uri tree) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }

    /** Creates {@code dirs/name} below the tree (providers rename on collisions); returns its URI. */
    static String createFile(Context c, String treeUri, List<String> dirs, String name) throws IOException {
        Uri tree = Uri.parse(treeUri);
        ContentResolver cr = c.getContentResolver();
        Uri parent = rootDocument(tree);
        for (String d : dirs) parent = findOrCreateDir(cr, tree, parent, d);
        Uri doc;
        try {
            // octet-stream: providers keep the name as is (no extension appended).
            doc = DocumentsContract.createDocument(cr, parent, "application/octet-stream", name);
        } catch (Exception e) {
            throw new IOException("Cannot create " + name + ": " + e.getMessage(), e);
        }
        if (doc == null) throw new IOException("Cannot create " + name + " in the chosen folder");
        return doc.toString();
    }

    private static Uri findOrCreateDir(ContentResolver cr, Uri tree, Uri parent, String name) throws IOException {
        String key = parent + "/" + name;
        Uri cached = dirCache.get(key);
        if (cached != null) return cached;
        Uri found = null;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
        Cursor cur = null;
        try {
            cur = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            while (cur != null && cur.moveToNext()) {
                if (name.equals(cur.getString(1)) && DIR.equals(cur.getString(2))) {
                    found = DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0));
                    break;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "list " + parent + ": " + e);
        } finally {
            if (cur != null) cur.close();
        }
        if (found == null) {
            try {
                found = DocumentsContract.createDocument(cr, parent, DIR, name);
            } catch (Exception e) {
                throw new IOException("Cannot create folder " + name + ": " + e.getMessage(), e);
            }
            if (found == null) throw new IOException("Cannot create folder " + name);
        }
        dirCache.put(key, found);
        return found;
    }

    static String displayName(Context c, String uri, String fallback) {
        String n = queryString(c, Uri.parse(uri), DocumentsContract.Document.COLUMN_DISPLAY_NAME);
        return n != null ? n : fallback;
    }

    static long size(Context c, String uri) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Uri.parse(uri),
                    new String[]{DocumentsContract.Document.COLUMN_SIZE}, null, null, null);
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getLong(0);
        } catch (Exception ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return -1;
    }

    private static String queryString(Context c, Uri uri, String column) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, new String[]{column}, null, null, null);
            if (cur != null && cur.moveToFirst()) return cur.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return null;
    }

    static void delete(Context c, String uri) {
        try {
            DocumentsContract.deleteDocument(c.getContentResolver(), Uri.parse(uri));
        } catch (Exception e) {
            Log.w(TAG, "delete " + uri + ": " + e);
        }
    }

    static boolean exists(Context c, String uri) {
        return queryString(c, Uri.parse(uri), DocumentsContract.Document.COLUMN_DOCUMENT_ID) != null;
    }

    /** Name of the folder a tree URI points to. */
    static String treeName(Context c, String treeUri) {
        try {
            String n = queryString(c, rootDocument(Uri.parse(treeUri)), DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            if (n != null) return n;
        } catch (Exception ignored) { }
        return "Folder";
    }

    /** Human readable location, e.g. "Internal storage/Download/LocalSend". */
    static String describe(Context c, String treeUri) {
        try {
            String id = DocumentsContract.getTreeDocumentId(Uri.parse(treeUri));
            int colon = id.indexOf(':');
            if (colon >= 0) {
                String vol = id.substring(0, colon);
                String path = id.substring(colon + 1);
                String volName = "primary".equalsIgnoreCase(vol) ? L.s(R.string.internal_storage) : vol;
                return path.isEmpty() ? volName : volName + "/" + path;
            }
            return treeName(c, treeUri);
        } catch (Exception e) {
            return treeUri;
        }
    }

    /** Adds every file below a picked tree as "prefix/relative/path" upload specs. */
    static void listTree(Context c, String treeUri, String prefix, List<Models.FileSpec> out) {
        Uri tree = Uri.parse(treeUri);
        walk(c.getContentResolver(), tree, DocumentsContract.getTreeDocumentId(tree), prefix, out, 0);
    }

    private static void walk(ContentResolver cr, Uri tree, String docId, String prefix,
                             List<Models.FileSpec> out, int depth) {
        if (depth > 32) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        Cursor cur = null;
        try {
            cur = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null);
            while (cur != null && cur.moveToNext()) {
                String id = cur.getString(0);
                String name = cur.getString(1);
                String mime = cur.getString(2);
                if (name == null) continue;
                String rel = prefix + "/" + name.replace('/', '_');
                if (DIR.equals(mime)) {
                    walk(cr, tree, id, rel, out, depth + 1);
                } else {
                    long size = cur.isNull(3) ? 0 : cur.getLong(3);
                    Models.FileSpec fs = new Models.FileSpec(null, rel, size,
                            mime != null ? mime : Engine.guessMime(name));
                    fs.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString();
                    fs.modified = cur.isNull(4) ? 0 : cur.getLong(4);
                    out.add(fs);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "walk " + docId + ": " + e);
        } finally {
            if (cur != null) cur.close();
        }
    }
}
