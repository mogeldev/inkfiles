package com.dsh.inkfiles.android;

import android.content.Context;
import android.os.AsyncTask;

/**
 * Thin wrapper over {@link AsyncTask}: guards against touching a dead activity and turns
 * exceptions into one place.
 */
public abstract class BackgroundTask<Param, Result> extends AsyncTask<Param, Object, Result> {

    /** Log tag: the same one the connection report uses, so one filter shows everything. */
    private static final String TAG = "Inkfiles";

    public interface Progress {
        void onProgress(int percent, String message);
    }

    private final Context context;
    private Exception failure;

    protected BackgroundTask(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
    }

    /** Work off the UI thread. */
    protected abstract Result run(Param param) throws Exception;

    /** Called on the UI thread with the result, or the failure when one happened. */
    protected void done(Result result, Exception error) {
    }

    /** Called on the UI thread before {@link #run}. */
    protected void before() {
    }

    protected void progress(String message) {
        publishProgress(message);
    }

    protected void progress(int percent, String message) {
        publishProgress(percent, message);
    }

    protected Context context() {
        return context;
    }

    public Exception getFailure() {
        return failure;
    }

    @Override
    protected final void onPreExecute() {
        before();
    }

    @Override
    protected final Result doInBackground(Param... params) {
        try {
            return run(params.length > 0 ? params[0] : null);
        } catch (Exception e) {
            android.util.Log.w(TAG, "background work failed", e);
            failure = e;
            return null;
        } catch (OutOfMemoryError e) {
            android.util.Log.w(TAG, "background work ran out of memory", e);
            failure = new Exception("Out of memory - the file is too large for this device");
            return null;
        } catch (Throwable t) {
            // A linkage or verification Error is not an Exception, and AsyncTask turns an
            // uncaught one into "An error occurred while executing doInBackground()" thrown on
            // the worker thread - which kills the process with nothing shown to the user. On a
            // device whose class loading can fail, reporting it beats crashing: the user gets a
            // message and the log gets the class or method that was missing.
            android.util.Log.e(TAG, "background work failed with " + t, t);
            failure = new Exception(String.valueOf(t), t);
            return null;
        }
    }

    @Override
    protected final void onProgressUpdate(Object... values) {
        onProgress(values);
    }

    /** Override to react to {@link #progress} calls. */
    protected void onProgress(Object... values) {
    }

    @Override
    protected final void onPostExecute(Result result) {
        done(result, failure);
    }
}
