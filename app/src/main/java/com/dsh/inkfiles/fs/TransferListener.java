package com.dsh.inkfiles.fs;

/** Progress callback for uploads and downloads. */
public interface TransferListener {

    /**
     * @param total -1 when the total size is unknown
     * @return false to abort
     */
    boolean onProgress(long transferred, long total);

    /**
     * Asked before a step that moves no bytes, such as walking into a folder to copy its
     * children.
     *
     * <p>{@link #onProgress} cannot answer this: a folder is copied by listing it and recursing,
     * and on a slow server that listing can take a while with no bytes moving at all. Without
     * this the cancel button of a running transfer looked dead for as long as the walk lasted.</p>
     *
     * @return false to abort, the same as {@link #onProgress}
     */
    default boolean isCancelled() {
        return false;
    }

    TransferListener NONE = new TransferListener() {
        @Override
        public boolean onProgress(long transferred, long total) {
            return true;
        }
    };
}
