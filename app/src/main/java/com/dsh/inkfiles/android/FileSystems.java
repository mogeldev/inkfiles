package com.dsh.inkfiles.android;

import android.content.Context;

import com.dsh.inkfiles.core.Compat;
import com.dsh.inkfiles.data.ServerConfig;
import com.dsh.inkfiles.data.ServerStore;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;
import com.dsh.inkfiles.fs.SmbFileSystem;
import com.dsh.inkfiles.fs.WebDavFileSystem;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Builds the right {@link FileSystem} for a saved connection, so every activity configures it the same way. */
public final class FileSystems {

    /**
     * Timeouts for a remote back end. Generous on purpose: an e-reader on a home network talks to
     * a NAS that spins up its disks, and a listing of a large folder on old firmware is slow
     * enough to look like a hang at any tighter value.
     */
    private static final int CONNECT_TIMEOUT_MS = 20000;
    private static final int READ_TIMEOUT_MS = 45000;

    private FileSystems() {
    }

    /** The back end a saved connection describes. */
    public static FileSystem forRemote(ServerConfig config, ServerStore store) throws IOException {
        if (config.isSmb()) {
            return new SmbFileSystem(config.displayName(), config.host, config.port, config.share,
                    config.domain, config.anonymous ? null : config.username,
                    config.anonymous ? "" : config.password, config.anonymous, config.dialect,
                    CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        }
        return new WebDavFileSystem(config.displayName(), config.url,
                config.anonymous ? null : config.username,
                config.anonymous ? "" : config.password,
                config.allowSelfSigned || (store != null && store.trustAllCertificates()),
                CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, null, config.legacyTls);
    }

    /**
     * The back end for a saved connection's reference, which is what one activity hands the next.
     * A WebDAV address that matches nothing saved is opened anonymously: a bare address can only
     * mean one thing, and that keeps hand-typed links working. An SMB one cannot be, since its
     * credentials, domain and dialect live only in the saved connection - so a share whose
     * connection was edited or deleted meanwhile is reported as such rather than handed to the
     * WebDAV client as an smb:// URL.
     */
    public static FileSystem forRemote(String reference, ServerStore store) throws IOException {
        if (store != null) {
            for (ServerConfig candidate : store.load()) {
                if (reference != null && reference.equals(candidate.reference())) {
                    return forRemote(candidate, store);
                }
            }
        }
        if (reference != null && reference.toLowerCase(Locale.US).startsWith("smb:")) {
            throw new IOException("No saved connection for " + reference
                    + " any more - it was changed or removed");
        }
        ServerConfig fallback = new ServerConfig();
        fallback.url = reference;
        fallback.anonymous = true;
        return forRemote(fallback, store);
    }

    /** Wrap an absolute local path drawn from one of the browsable volumes. */
    public static FileSystem forLocalFile(File file) {
        return new LocalFileSystem(file.getParentFile() == null ? file : file.getParentFile(),
                "Local", "storage");
    }

    public static FileSystem forLocalRoot(Context context, File root) {
        return new LocalFileSystem(root, "Local", "storage");
    }

    /** The volume that contains {@code file}, falling back to its parent directory. */
    public static LocalFileSystem volumeFor(Context context, File file) {
        for (FileSystem fs : StorageUtil.localVolumes(context)) {
            LocalFileSystem local = (LocalFileSystem) fs;
            String root = local.getRoot().getAbsolutePath();
            if (file.getAbsolutePath().startsWith(root)) {
                return local;
            }
        }
        return new LocalFileSystem(file.getParentFile(), "Local", "storage");
    }

    /** The kind of back end in words, as the Details dialog shows it. */
    public static String describe(FileSystem fs) {
        if (fs instanceof SmbFileSystem) {
            return "SMB";
        }
        return fs.isRemote() ? "WebDAV" : "local storage";
    }

    public static String displayPath(FileSystem fs, String path) {
        return fs.getDisplayRoot() + ("/".equals(path) ? "" : path);
    }

    public static boolean isAndroid() {
        return Compat.sdkInt() > 0;
    }
}
