package com.dsh.inkfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.util.DisplayMetrics;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.dsh.inkfiles.android.AppDialogs;
import com.dsh.inkfiles.android.BackgroundTask;
import com.dsh.inkfiles.android.FileSystems;
import com.dsh.inkfiles.android.TransferTask;
import com.dsh.inkfiles.android.ZoomImageView;
import com.dsh.inkfiles.core.Compat;
import com.dsh.inkfiles.core.Format;
import com.dsh.inkfiles.core.MimeUtil;
import com.dsh.inkfiles.data.ServerStore;
import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;
import com.dsh.inkfiles.fs.ReadOnlyFileSystem;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.util.List;

/**
 * Viewer / editor for one resource. Text files can be edited and saved back to the phone
 * or to the WebDAV server; images get zoom and pan; everything else is handed to another
 * app with an "Open with" action.
 */
public class ViewerActivity extends Activity {

    public static final String EXTRA_FS_REMOTE = "fs_remote";
    public static final String EXTRA_FS_LABEL = "fs_label";
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_MIME = "mime";
    public static final String EXTRA_SIZE = "size";
    public static final String EXTRA_EDIT = "edit";
    public static final String EXTRA_IS_NEW = "is_new";
    public static final String EXTRA_LOCAL_FILE = "local_file";
    /** Root of the local volume that holds the file, so saving writes back in place. */
    public static final String EXTRA_LOCAL_ROOT = "local_root";
    /** Base URL of the WebDAV collection that holds the file. */
    public static final String EXTRA_FS_URL = "fs_url";

    private static final long TEXT_LIMIT = 2L * 1024L * 1024L;
    private static final long IMAGE_LIMIT = 32L * 1024L * 1024L;

    private FileSystem fs;
    /**
     * Loads and saves still running against {@link #fs}. "Save" on the unsaved-changes dialog
     * finishes the activity right after starting the write, so closing the file system in
     * onDestroy would cut that write off; it is closed when the last one is done instead.
     */
    private int tasksInFlight;
    private boolean destroyed;
    private String path;
    private String name;
    private String mime;
    private boolean remote;
    private boolean newFile;
    private boolean editing;
    private boolean dirty;
    private boolean savedSomething;
    /** Set when saving must not be offered: a read-only connection, or bytes that are not UTF-8. */
    private boolean locked;

    private byte[] data;
    private Bitmap bitmap;

    private ProgressBar progress;
    private View content;
    private ZoomImageView imageView;
    private TextView textView;
    private EditText editView;
    private TextView infoView;
    private Button openWith;

    private ServerStore store;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new ServerStore(this);
        setContentView(R.layout.activity_viewer);
        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
        }

        progress = (ProgressBar) findViewById(R.id.viewer_progress);
        content = findViewById(R.id.viewer_content);
        imageView = (ZoomImageView) findViewById(R.id.viewer_image);
        textView = (TextView) findViewById(R.id.viewer_text);
        editView = (EditText) findViewById(R.id.viewer_edit);
        infoView = (TextView) findViewById(R.id.viewer_info);
        openWith = (Button) findViewById(R.id.viewer_open_with);
        textView.setMovementMethod(new ScrollingMovementMethod());
        openWith.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWithOtherApp();
            }
        });

        Intent intent = getIntent();
        mime = intent.getStringExtra(EXTRA_MIME);
        newFile = intent.getBooleanExtra(EXTRA_IS_NEW, false);
        editing = intent.getBooleanExtra(EXTRA_EDIT, false);

        String localPath = intent.getStringExtra(EXTRA_LOCAL_FILE);
        String localRoot = intent.getStringExtra(EXTRA_LOCAL_ROOT);
        if (localPath != null) {
            File file = new File(localPath);
            File root = localRoot != null ? new File(localRoot)
                    : (file.getParentFile() == null ? file : file.getParentFile());
            fs = new LocalFileSystem(root, intent.getStringExtra(EXTRA_FS_LABEL) == null
                    ? "Local" : intent.getStringExtra(EXTRA_FS_LABEL), "storage");
            path = relativeTo(root, file);
            name = file.getName();
            remote = false;
        } else {
            remote = intent.getBooleanExtra(EXTRA_FS_REMOTE, false);
            path = intent.getStringExtra(EXTRA_PATH);
            name = intent.getStringExtra(EXTRA_NAME);
            if (remote) {
                try {
                    fs = FileSystems.forRemote(intent.getStringExtra(EXTRA_FS_URL), store);
                } catch (IOException e) {
                    // A connection that cannot be built at all is worth saying out loud rather
                    // than opening an empty viewer over. The viewer closes when the message is
                    // dismissed: finishing now would take the dialog down before it is read.
                    showErrorAndFinish("Cannot open " + name + ": " + TransferTask.message(e));
                    return;
                }
            } else {
                String root = intent.getStringExtra(EXTRA_LOCAL_ROOT);
                fs = new LocalFileSystem(root == null ? new File("/sdcard") : new File(root),
                        "Local", "storage");
            }
        }
        if (name == null) {
            name = com.dsh.inkfiles.core.JvmNames.name(path);
            name = name == null || name.isEmpty() ? "file" : name;
        }
        if (mime == null) {
            mime = MimeUtil.forName(name);
        }
        editView.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                if (editView.getVisibility() == View.VISIBLE) {
                    dirty = true;
                }
            }
        });
        showInfo();
        load();
    }

    private static String relativeTo(File root, File file) {
        String rootPath = root.getAbsolutePath();
        String filePath = file.getAbsolutePath();
        if (filePath.startsWith(rootPath)) {
            String relative = filePath.substring(rootPath.length());
            if (relative.isEmpty()) {
                return "/";
            }
            return relative.startsWith("/") ? relative : "/" + relative;
        }
        return "/" + file.getName();
    }

    private void showInfo() {
        StringBuilder sb = new StringBuilder();
        if (name != null) {
            sb.append(name);
        }
        if (mime != null) {
            sb.append(sb.length() > 0 ? "  -  " : "").append(mime);
        }
        long size = getIntent().getLongExtra(EXTRA_SIZE, -1L);
        if (size > 0) {
            sb.append("  -  ").append(Format.bytes(size));
        }
        sb.append(remote ? "  -  WebDAV" : "");
        infoView.setText(sb.toString());
    }

    private void load() {
        if (newFile) {
            data = new byte[0];
            showText("", true);
            return;
        }
        progress.setVisibility(View.VISIBLE);
        content.setVisibility(View.GONE);
        final boolean image = MimeUtil.isImage(mime);
        final long limit = image ? IMAGE_LIMIT : TEXT_LIMIT;
        tasksInFlight++;
        new BackgroundTask<Void, byte[]>(this) {
            @Override
            protected byte[] run(Void param) throws Exception {
                byte[] raw = readAll(limit);
                if (image) {
                    DisplayMetrics metrics = getResources().getDisplayMetrics();
                    bitmap = ZoomImageView.decodeSampled(raw, metrics.widthPixels, metrics.heightPixels);
                }
                return raw;
            }

            @Override
            protected void done(byte[] result, Exception failure) {
                taskFinished();
                progress.setVisibility(View.GONE);
                content.setVisibility(View.VISIBLE);
                if (failure != null) {
                    if (isBinary()) {
                        showBinaryNotice(failure);
                        return;
                    }
                    showError("Cannot open " + name + ": " + TransferTask.message(failure));
                    return;
                }
                data = result;
                if (bitmap != null) {
                    imageView.setBitmap(bitmap);
                    imageView.setVisibility(View.VISIBLE);
                } else if (isBinary()) {
                    showBinaryNotice(null);
                } else {
                    boolean utf8 = isUtf8(result);
                    if (!utf8) {
                        // Saving would replace every byte it could not decode.
                        Toast.makeText(ViewerActivity.this, R.string.not_utf8, Toast.LENGTH_LONG).show();
                    }
                    locked = !utf8 || fs instanceof ReadOnlyFileSystem;
                    showText(decodeText(result), !locked && (editing || looksLikeText()));
                }
            }
        }.execute();
    }

    private byte[] readAll(long limit) throws Exception {
        if (fs instanceof LocalFileSystem) {
            File file = ((LocalFileSystem) fs).toFile(path);
            if (!file.exists()) {
                throw new java.io.FileNotFoundException(path);
            }
            if (file.length() > limit) {
                throw new Exception(Format.bytes(file.length()) + " is larger than the "
                        + Format.bytes(limit) + " preview limit");
            }
            Entry entry = ((LocalFileSystem) fs).stat(path);
            return com.dsh.inkfiles.core.FileOps.readAll(fs, entry, limit);
        }
        Entry entry = fs.stat(path);
        return com.dsh.inkfiles.core.FileOps.readAll(fs, entry, limit);
    }

    private boolean isBinary() {
        return mime != null && mime.equals("application/octet-stream");
    }

    private boolean looksLikeText() {
        return MimeUtil.isTextLike(mime, name);
    }

    private static boolean isUtf8(byte[] raw) {
        try {
            Charset.forName("UTF-8").newDecoder().decode(ByteBuffer.wrap(raw));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private String decodeText(byte[] raw) {
        try {
            return new String(raw, "UTF-8");
        } catch (Exception e) {
            return new String(raw);
        }
    }

    private void showText(String text, boolean asEditor) {
        editing = asEditor;
        if (asEditor) {
            editView.setText(text);
            editView.setVisibility(View.VISIBLE);
            textView.setVisibility(View.GONE);
        } else {
            textView.setText(text);
            textView.setVisibility(View.VISIBLE);
            editView.setVisibility(View.GONE);
        }
        invalidateOptionsMenu();
    }

    private void showBinaryNotice(Exception failure) {
        String message = "No preview available for this file type.";
        if (failure != null) {
            message = TransferTask.message(failure);
        }
        textView.setText(message + "\n\nUse \"Open with\" to hand the file to another app.");
        textView.setVisibility(View.VISIBLE);
        openWith.setVisibility(View.VISIBLE);
    }

    private void openWithOtherApp() {
        if (data == null && !(fs instanceof LocalFileSystem)) {
            showError("The file was not loaded, so it cannot be passed on. Download it first.");
            return;
        }
        File target;
        try {
            if (fs instanceof LocalFileSystem) {
                target = ((LocalFileSystem) fs).toFile(path);
            } else {
                target = Compat.tempFile(com.dsh.inkfiles.android.StorageUtil.cacheDir(this), "open",
                        Compat.extensionOf(name));
                OutputStream out = new FileOutputStream(target);
                try {
                    out.write(data);
                } finally {
                    out.close();
                }
            }
        } catch (Exception e) {
            showError("Cannot prepare the file: " + e.getMessage());
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(Uri.parse(Compat.publicContentUri(getPackageName() + ".files", target)),
                mime == null ? "*/*" : mime);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, "Open with"));
        } catch (Exception e) {
            showError("No app can open this file type");
        }
    }

    private void save(final boolean close) {
        if (!editing && editView.getVisibility() != View.VISIBLE) {
            return;
        }
        final String text = editView.getText().toString();
        final byte[] payload;
        try {
            payload = text.getBytes("UTF-8");
        } catch (Exception e) {
            showError("Cannot encode the text");
            return;
        }
        progress.setVisibility(View.VISIBLE);
        tasksInFlight++;
        new BackgroundTask<Void, Boolean>(this) {
            @Override
            protected Boolean run(Void param) throws Exception {
                fs.replace(path, payload);
                return Boolean.TRUE;
            }

            @Override
            protected void done(Boolean result, Exception failure) {
                taskFinished();
                progress.setVisibility(View.GONE);
                if (failure != null) {
                    showError("Save failed: " + TransferTask.message(failure));
                    return;
                }
                data = payload;
                // Typing may have gone on while the write ran.
                dirty = !text.equals(editView.getText().toString());
                savedSomething = true;
                setResult(RESULT_OK);
                Toast.makeText(ViewerActivity.this, R.string.saved, Toast.LENGTH_SHORT).show();
                if (close && !dirty) {
                    finish();
                }
            }
        }.execute();
    }

    /**
     * Reports a successful write back to the browser so its listing refreshes, even when the
     * user leaves with the Back key instead of finishing through a menu action.
     */
    @Override
    protected void onPause() {
        if (savedSomething) {
            setResult(RESULT_OK);
        }
        super.onPause();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (editView != null && editView.getVisibility() == View.VISIBLE) {
            menu.add(Menu.NONE, 1, 0, R.string.action_save);
            menu.add(Menu.NONE, 2, 1, R.string.action_cancel_edit);
        } else if (!isBinary() && !locked && bitmap == null && textView.getVisibility() == View.VISIBLE) {
            menu.add(Menu.NONE, 3, 0, R.string.action_edit);
        }
        menu.add(Menu.NONE, 4, 2, R.string.action_open_with);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                onBackPressed(); // asks about unsaved changes
                return true;
            case 1:
                save(false);
                return true;
            case 2:
                dirty = false;
                showText(decodeText(data == null ? new byte[0] : data), false);
                return true;
            case 3:
                showText(decodeText(data == null ? new byte[0] : data), true);
                return true;
            case 4:
                openWithOtherApp();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    @Override
    public void onBackPressed() {
        if (dirty && editing) {
            AppDialogs.builder(this)
                    .setTitle(R.string.title_unsaved)
                    .setMessage(R.string.message_unsaved)
                    .setPositiveButton(R.string.action_save, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            save(true); // closes only once the write has worked
                        }
                    })
                    .setNegativeButton(R.string.action_discard, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            finish();
                        }
                    })
                    .setNeutralButton(R.string.action_cancel, null)
                    .show();
            return;
        }
        super.onBackPressed();
    }

    private void showError(String message) {
        AppDialogs.builder(this)
                .setTitle(R.string.title_problem)
                .setMessage(message)
                .setPositiveButton(R.string.action_confirm, null)
                .show();
    }

    /** The same message, and the viewer closes once it has been read. */
    private void showErrorAndFinish(String message) {
        AppDialogs.builder(this)
                .setTitle(R.string.title_problem)
                .setMessage(message)
                .setPositiveButton(R.string.action_confirm, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        finish();
                    }
                })
                .show();
    }

    @Override
    protected void onDestroy() {
        if (bitmap != null) {
            bitmap.recycle();
            bitmap = null;
        }
        destroyed = true;
        closeWhenIdle();
        super.onDestroy();
    }

    private void taskFinished() {
        tasksInFlight--;
        closeWhenIdle();
    }

    /**
     * Closes the file system once the viewer is gone and nothing is using it. For an SMB share
     * this releases the connection and its threads, which would otherwise outlive the viewer.
     */
    private void closeWhenIdle() {
        if (destroyed && tasksInFlight <= 0 && fs != null) {
            fs.close();
            fs = null;
        }
    }
}
