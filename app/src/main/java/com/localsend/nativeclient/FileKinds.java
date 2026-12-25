package com.localsend.nativeclient;

import java.util.Locale;

/** Classifies files by type: used for sub-folders, icons and the grouped "Received files" view. */
public final class FileKinds {

    public static final int IMAGE = 0;
    public static final int VIDEO = 1;
    public static final int AUDIO = 2;
    public static final int DOCUMENT = 3;
    public static final int APK = 4;
    public static final int ARCHIVE = 5;
    public static final int OTHER = 6;
    /** Only used by the UI (folders being sent). */
    public static final int FOLDER = 7;
    public static final int COUNT = 7; // kinds a received file can have

    private static final String[] FOLDERS = {"Images", "Videos", "Audio", "Documents", "Apps", "Archives", "Other"};
    // Labels are localized: string-array "kind_labels", same order as the kinds.

    private static final String IMG = " jpg jpeg png gif webp heic heif bmp svg tif tiff avif ico raw dng ";
    private static final String VID = " mp4 mkv webm avi mov 3gp m4v wmv flv ts mpeg mpg ";
    private static final String AUD = " mp3 m4a aac flac ogg oga opus wav wma amr mid midi aiff ape ";
    private static final String DOC = " pdf doc docx xls xlsx ppt pptx odt ods odp txt rtf md csv tsv epub mobi json xml html htm log ini yaml yml ";
    private static final String ARC = " zip rar 7z tar gz tgz bz2 xz zst lz4 iso ";
    private static final String APKS = " apk apks xapk apkm ";

    private FileKinds() { }

    public static int of(String name, String mime) {
        String ext = extension(name);
        if (!ext.isEmpty()) {
            String e = " " + ext + " ";
            if (APKS.contains(e)) return APK;
            if (IMG.contains(e)) return IMAGE;
            if (VID.contains(e)) return VIDEO;
            if (AUD.contains(e)) return AUDIO;
            if (ARC.contains(e)) return ARCHIVE;
            if (DOC.contains(e)) return DOCUMENT;
        }
        if (mime != null) {
            String m = mime.toLowerCase(Locale.US);
            if (m.equals("application/vnd.android.package-archive")) return APK;
            if (m.startsWith("image/")) return IMAGE;
            if (m.startsWith("video/")) return VIDEO;
            if (m.startsWith("audio/")) return AUDIO;
            if (m.startsWith("text/") || m.equals("application/pdf") || m.contains("document")
                    || m.contains("msword") || m.contains("sheet") || m.contains("presentation")) return DOCUMENT;
            if (m.contains("zip") || m.contains("compressed") || m.contains("x-tar") || m.contains("x-7z")) return ARCHIVE;
        }
        return OTHER;
    }

    public static String extension(String name) {
        if (name == null) return "";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int dot = name.lastIndexOf('.');
        if (dot <= slash + 1 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.US);
    }

    /** Sub-folder of the save folder used when grouping by type. */
    public static String folderName(int kind) {
        return FOLDERS[kind >= 0 && kind < FOLDERS.length ? kind : OTHER];
    }

    public static String label(int kind) {
        String[] labels = L.array(R.array.kind_labels);
        return labels[kind >= 0 && kind < labels.length ? kind : OTHER];
    }

    public static int icon(int kind) {
        switch (kind) {
            case IMAGE: return R.drawable.ic_image;
            case VIDEO: return R.drawable.ic_movie;
            case AUDIO: return R.drawable.ic_music;
            case DOCUMENT: return R.drawable.ic_file;
            case APK: return R.drawable.ic_android;
            case ARCHIVE: return R.drawable.ic_archive;
            case FOLDER: return R.drawable.ic_folder;
            default: return R.drawable.ic_category;
        }
    }

    /** Accent colour per type (ARGB), readable on light and dark surfaces. */
    public static int tint(int kind) {
        switch (kind) {
            case IMAGE: return 0xFF3E8EDE;
            case VIDEO: return 0xFFD9534F;
            case AUDIO: return 0xFF9C5BD3;
            case DOCUMENT: return 0xFF2F9E8F;
            case APK: return 0xFF3DAA4B;
            case ARCHIVE: return 0xFFD08B1F;
            case FOLDER: return 0xFFE0A526;
            default: return 0xFF7A8582;
        }
    }
}
