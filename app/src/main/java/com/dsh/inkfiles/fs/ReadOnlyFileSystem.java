package com.dsh.inkfiles.fs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * A saved connection marked "Treat as read-only". The screens hide what writes; this is the
 * guarantee behind them, so a path they miss fails instead of changing the server.
 */
public final class ReadOnlyFileSystem implements FileSystem {

    private final FileSystem inner;

    public ReadOnlyFileSystem(FileSystem inner) {
        this.inner = inner;
    }

    private static IOException refuse() {
        return new IOException("This connection is read-only");
    }

    @Override public String getLabel() { return inner.getLabel(); }
    @Override public String getDisplayRoot() { return inner.getDisplayRoot(); }
    @Override public String getReference() { return inner.getReference(); }
    @Override public boolean isRemote() { return inner.isRemote(); }
    @Override public long getFreeSpace() { return inner.getFreeSpace(); }
    @Override public long getTotalSpace() { return inner.getTotalSpace(); }
    @Override public void close() { inner.close(); }

    @Override
    public List<Entry> list(String path, boolean includeHidden) throws IOException {
        return inner.list(path, includeHidden);
    }

    @Override public List<Entry> listAll(String path) throws IOException { return inner.listAll(path); }
    @Override public Entry stat(String path) throws IOException { return inner.stat(path); }
    @Override public boolean exists(String path) throws IOException { return inner.exists(path); }
    @Override public InputStream openInput(String path) throws IOException { return inner.openInput(path); }

    @Override
    public long readInto(String path, OutputStream sink, TransferListener listener) throws IOException {
        return inner.readInto(path, sink, listener);
    }

    @Override
    public OutputStream openOutput(String path, long length) throws IOException {
        throw refuse();
    }

    @Override
    public boolean writeFile(String path, InputStream source, long length, TransferListener listener)
            throws IOException {
        throw refuse();
    }

    @Override public boolean mkdir(String path) throws IOException { throw refuse(); }
    @Override public boolean delete(String path) throws IOException { throw refuse(); }
    @Override public boolean rename(String path, String newName) throws IOException { throw refuse(); }

    @Override
    public boolean moveTo(String path, FileSystem target, String targetPath) throws IOException {
        throw refuse();
    }

    @Override public void replace(String path, byte[] data) throws IOException { throw refuse(); }
}
