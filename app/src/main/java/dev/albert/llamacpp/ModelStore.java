package dev.albert.llamacpp;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Model library stored in the app's private files directory. */
final class ModelStore {

    static final String DIR = "models";
    private static final long SPACE_HEADROOM = 64L * 1024L * 1024L;

    private ModelStore() {
    }

    static File dir(Context context) {
        File dir = new File(context.getFilesDir(), DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("Cannot create model directory");
        }
        return dir;
    }

    static List<Model> list(Context context) {
        File dir = dir(context);
        cleanupParts(dir);
        File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.US).endsWith(".gguf")
                && new File(d, name).isFile());
        List<Model> models = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
            for (File file : files) {
                models.add(new Model(file));
            }
        }
        return models;
    }

    private static void cleanupParts(File dir) {
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        if (parts == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - 60L * 60L * 1000L;
        for (File part : parts) {
            if (part.isFile() && part.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    static Model importFromUri(Context context, Uri uri, ProgressListener listener) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String displayName = null;
        long total = -1L;
        try (Cursor cursor = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    displayName = cursor.getString(nameIndex);
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    total = cursor.getLong(sizeIndex);
                }
            }
        } catch (RuntimeException ignored) {
            // Some document providers do not implement metadata queries.
        }

        if (!hasGgufMagic(resolver, uri)) {
            throw new NotGgufException(context.getString(R.string.not_gguf));
        }

        File dir = dir(context);
        if (total > 0) {
            long free = dir.getUsableSpace();
            if (free > 0 && free < total + SPACE_HEADROOM) {
                throw new IOException(context.getString(R.string.not_enough_space,
                        formatBytes(total), formatBytes(free)));
            }
        }

        File finalFile = uniqueFile(dir, displayName);
        // Copy to a .part file first: a killed import must never appear in the model
        // picker as a usable GGUF.
        File tempFile = File.createTempFile("import-", ".part", dir);
        if (listener != null) {
            listener.onProgress(0L, total);
        }

        boolean ok = false;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                throw new IOException("Cannot open " + uri);
            }
            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                byte[] buffer = new byte[1024 * 1024];
                long copied = 0L;
                long lastReport = 0L;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                    copied += read;
                    long now = System.currentTimeMillis();
                    if (listener != null && (now - lastReport > 150L || copied == total)) {
                        listener.onProgress(copied, total);
                        lastReport = now;
                    }
                }
                fos.getFD().sync();
                if (total > 0 && tempFile.length() != total) {
                    throw new IOException("Incomplete copy: expected " + total + " bytes, got " + tempFile.length());
                }
            }
            if (listener != null) {
                listener.onProgress(tempFile.length(), tempFile.length());
            }
            if (!tempFile.renameTo(finalFile)) {
                throw new IOException("Cannot finalize " + finalFile.getName());
            }
            ok = true;
            return new Model(finalFile);
        } finally {
            if (!ok) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }
    }

    static boolean hasGgufMagic(ContentResolver resolver, Uri uri) {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                return false;
            }
            byte[] magic = new byte[4];
            int off = 0;
            while (off < 4) {
                int read = in.read(magic, off, 4 - off);
                if (read < 0) {
                    return false;
                }
                off += read;
            }
            return magic[0] == 'G' && magic[1] == 'G' && magic[2] == 'U' && magic[3] == 'F';
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static File uniqueFile(File dir, String displayName) {
        String name = displayName == null ? "model.gguf" : displayName;
        name = name.replace('\\', '_').replace('/', '_');
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.isEmpty() || name.equals("_")) {
            name = "model.gguf";
        }
        if (!name.toLowerCase(Locale.US).endsWith(".gguf")) {
            name += ".gguf";
        }
        if (name.length() > 96) {
            name = name.substring(name.length() - 96);
        }
        File file = new File(dir, name);
        if (!file.exists()) {
            return file;
        }
        String stem = name.substring(0, name.length() - 5);
        for (int i = 1; i < 10000; i++) {
            File candidate = new File(dir, stem + "-" + i + ".gguf");
            if (!candidate.exists()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Too many models with the same name");
    }

    static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "?";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024.0 && unit < units.length - 1);
        return String.format(Locale.US, value >= 100 ? "%.0f %s" : "%.1f %s", value, units[unit]);
    }

    interface ProgressListener {
        void onProgress(long copied, long total) throws IOException;
    }

    static final class NotGgufException extends IOException {
        NotGgufException(String message) {
            super(message);
        }
    }

    static final class Model {
        final File file;

        Model(File file) {
            this.file = file;
        }

        String name() {
            return file.getName();
        }

        long size() {
            return file.length();
        }

        String path() {
            return file.getAbsolutePath();
        }
    }
}
