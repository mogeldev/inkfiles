package com.dsh.inkfiles.android;

import com.dsh.inkfiles.core.FileOps;
import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.TransferListener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs clipboard style transfers (paste, copy, move, download, upload) between two back
 * ends, reporting progress and collecting per-item failures instead of dying on the
 * first problem.
 */
public class TransferTask {

    public interface Callback {
        void onProgress(int index, int total, String name, long transferred, long totalBytes);

        /** @return false to abort the whole transfer */
        boolean isCancelled();
    }

    public static class Result {
        public int succeeded;
        public int failed;
        public long bytes;
        public final List<String> errors = new ArrayList<>();

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(succeeded).append(succeeded == 1 ? " item" : " items");
            if (bytes > 0) {
                sb.append(", ").append(com.dsh.inkfiles.core.Format.bytes(bytes));
            }
            if (failed > 0) {
                sb.append(", ").append(failed).append(" failed");
            }
            return sb.toString();
        }
    }

    /** Copies (or moves) a list of entries into {@code targetDir} on {@code targetFs}. */
    public Result transfer(FileSystem sourceFs, List<Entry> entries, FileSystem targetFs,
                           String targetDir, boolean move, boolean overwrite, final Callback callback) {
        Result result = new Result();
        int total = entries.size();
        for (int i = 0; i < total; i++) {
            if (callback != null && callback.isCancelled()) {
                result.errors.add("Cancelled");
                break;
            }
            Entry entry = entries.get(i);
            final String name = entry.name;
            final int index = i;
            try {
                // Moving something into the folder it is already in changes nothing.
                String parent = JvmNames.parent(entry.path);
                if (move && FileOps.isSameOrInside(sourceFs, parent, targetFs, targetDir)
                        && FileOps.isSameOrInside(targetFs, targetDir, sourceFs, parent)) {
                    result.succeeded++;
                    continue;
                }
                if (sourceFs == targetFs && isSameParent(entry.path, targetDir) && !move && exists(targetFs, JvmNames.join(targetDir, name)) && !overwrite) {
                    throw new IOException("Already exists");
                }
                String uniqueName = overwrite ? name
                        : FileOps.uniqueTargetName(targetFs, targetDir, name);
                String targetPath = JvmNames.join(targetDir, uniqueName);
                final long[] lastTransfer = new long[1];
                TransferListener listener = callback == null ? TransferListener.NONE : new TransferListener() {
                    @Override
                    public boolean onProgress(long transferred, long totalBytes) {
                        lastTransfer[0] = transferred;
                        callback.onProgress(index, total, name, transferred, totalBytes);
                        return !callback.isCancelled();
                    }

                    @Override
                    public boolean isCancelled() {
                        // Asked while a folder is being walked, where no bytes move and
                        // onProgress would never be called.
                        return callback.isCancelled();
                    }
                };
                if (move) {
                    FileOps.move(sourceFs, entry, targetFs, targetPath, listener);
                } else {
                    FileOps.copy(sourceFs, entry, targetFs, targetPath, listener);
                }
                result.bytes += lastTransfer[0];
                result.succeeded++;
            } catch (Exception e) {
                result.failed++;
                result.errors.add(name + ": " + message(e));
            }
        }
        return result;
    }

    /** Deletes a list of entries, including non-empty folders. */
    public Result delete(FileSystem fs, List<Entry> entries, final Callback callback) {
        Result result = new Result();
        TransferListener listener = callback == null ? null : new TransferListener() {
            @Override
            public boolean onProgress(long transferred, long total) {
                return !callback.isCancelled();
            }

            @Override
            public boolean isCancelled() {
                return callback.isCancelled();
            }
        };
        for (int i = 0; i < entries.size(); i++) {
            if (callback != null && callback.isCancelled()) {
                result.errors.add("Cancelled");
                break;
            }
            Entry entry = entries.get(i);
            if (callback != null) {
                callback.onProgress(i, entries.size(), entry.name, 0, 0);
            }
            try {
                FileOps.delete(fs, entry, listener);
                result.succeeded++;
            } catch (Exception e) {
                result.failed++;
                result.errors.add(entry.name + ": " + message(e));
            }
        }
        return result;
    }

    private static boolean isSameParent(String path, String dir) {
        return JvmNames.parent(JvmNames.normalize(path)).equals(JvmNames.normalize(dir));
    }

    private static boolean exists(FileSystem fs, String path) {
        try {
            return fs.exists(path);
        } catch (IOException e) {
            return false;
        }
    }

    public static String message(Throwable t) {
        String message = t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = t.getClass().getSimpleName();
        }
        return message;
    }
}
