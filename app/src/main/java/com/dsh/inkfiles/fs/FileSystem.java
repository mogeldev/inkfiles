package com.dsh.inkfiles.fs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * A browsable tree. Implemented by {@link LocalFileSystem} and {@link WebDavFileSystem}
 * so the UI can treat a phone folder and a WebDAV server identically.
 */
public interface FileSystem {

    /**
     * Implemented by a back end that can write an entry it cannot open itself, by pulling the
     * bytes straight from another back end.
     *
     * <p>Without this, a cross-back-end copy has to read the whole source into memory first,
     * because {@link #openInput} has to hand back an {@link InputStream} that the caller can
     * read at its own pace. On a phone that caps every transfer at the heap, which for a large
     * PDF means it simply does not arrive. A back end that can do better says so here.</p>
     */
    interface StreamTarget {

        /**
         * Copies {@code source} (an entry of {@code sourceFs}) to {@code targetPath} on this
         * back end, streaming, without ever holding the whole file in memory.
         *
         * @return the number of bytes written
         */
        long receiveFrom(FileSystem sourceFs, Entry source, String targetPath,
                         TransferListener listener) throws IOException;
    }

    /** Short label for the UI, e.g. "Internal storage" or "Box". */
    String getLabel();

    /** Root shown in the breadcrumb, e.g. "Local" or "dav://box". */
    String getDisplayRoot();

    /**
     * The string a saved connection is found by - a WebDAV URL or an {@code smb://} address - or
     * null for a local volume, which is not a saved connection. It is what the browser remembers
     * as the last server and what it hands the viewer, so neither has to know the protocol.
     */
    String getReference();

    /** True when this backend needs the network. */
    boolean isRemote();

    /**
     * Lists the children of {@code path}.
     *
     * @param includeHidden when false, dot-files and other hidden entries are dropped
     */
    List<Entry> list(String path, boolean includeHidden) throws IOException;

    /** Every child, hidden ones too, and an error rather than a silent gap. What a copy reads. */
    List<Entry> listAll(String path) throws IOException;

    Entry stat(String path) throws IOException;

    boolean exists(String path) throws IOException;

    InputStream openInput(String path) throws IOException;

    OutputStream openOutput(String path, long length) throws IOException;

    /** @return true when the write really landed (used to keep the caller honest) */
    boolean writeFile(String path, InputStream source, long length, TransferListener listener) throws IOException;

    long readInto(String path, OutputStream sink, TransferListener listener) throws IOException;

    boolean mkdir(String path) throws IOException;

    boolean delete(String path) throws IOException;

    /** Renames within the folder. Never replaces an existing entry. */
    boolean rename(String path, String newName) throws IOException;

    /**
     * Moves to {@code targetPath} of {@code target} without transferring the bytes, never
     * replacing an existing entry.
     *
     * @return false when this pair cannot do that, so the caller has to copy and delete
     */
    boolean moveTo(String path, FileSystem target, String targetPath) throws IOException;

    /** Writes a whole file, keeping the old content until the new one is complete. */
    void replace(String path, byte[] data) throws IOException;

    /** Free bytes, or -1 when unknown. */
    long getFreeSpace();

    /** Total bytes, or -1 when unknown. */
    long getTotalSpace();

    /** Releases sockets and cached state. */
    void close();
}
