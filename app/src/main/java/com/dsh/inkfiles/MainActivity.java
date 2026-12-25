package com.dsh.inkfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;

import com.dsh.inkfiles.android.AppDialogs;
import com.dsh.inkfiles.android.BackgroundTask;
import com.dsh.inkfiles.android.CrumbBar;
import com.dsh.inkfiles.android.EinkRefresh;
import com.dsh.inkfiles.android.FileListAdapter;
import com.dsh.inkfiles.android.FileSystems;
import com.dsh.inkfiles.android.HomeAdapter;
import com.dsh.inkfiles.android.StorageGaugeView;
import com.dsh.inkfiles.android.StorageUtil;
import com.dsh.inkfiles.android.TransferPanel;
import com.dsh.inkfiles.android.TransferTask;
import com.dsh.inkfiles.core.Compat;
import com.dsh.inkfiles.core.FileOps;
import com.dsh.inkfiles.core.Format;
import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.core.MimeUtil;
import com.dsh.inkfiles.core.ZipUtil;
import com.dsh.inkfiles.data.ConnectionFile;
import com.dsh.inkfiles.data.ServerConfig;
import com.dsh.inkfiles.data.ServerStore;
import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;
import com.dsh.inkfiles.fs.ReadOnlyFileSystem;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The file browser: one screen that walks either a local volume or a WebDAV collection,
 * because both are just {@link FileSystem}s to this activity.
 *
 * <p>The shape of the screen follows Cx File Explorer. A header names the place that is open and
 * carries the view switch and the overflow; a breadcrumb row under it shows the path and the free
 * space; the listing fills the middle, every entry carrying a checkbox. Whatever the current
 * selection or the clipboard can do appears in a bar at the bottom, and a running transfer takes
 * over the whole window with its own page.</p>
 */
public class MainActivity extends Activity {

    private static final int REQUEST_STORAGE = 41;
    private static final int REQUEST_OPEN_FILES = 42;
    private static final int REQUEST_VIEWER = 43;
    private static final int REQUEST_IMPORT_FILE = 44;

    /** Where an export lands, and what an import offers first. Same name for both directions. */
    private static final String CONNECTIONS_FILE = "inkfiles-connections.txt";
    /** A connection list past this size is not one; reading it whole would only waste memory. */
    private static final int CONNECTIONS_MAX_BYTES = 1024 * 1024;
    /**
     * Action identifiers for the selection menus.
     *
     * <p>These are deliberately not {@code R.id.*} values: the id spaces are kept apart so a
     * chosen action can never collide with an entry of the options menu.</p>
     */
    private static final int ACTION_OPEN = 1001;
    private static final int ACTION_VIEW = 1002;
    private static final int ACTION_EDIT = 1003;
    private static final int ACTION_RENAME = 1004;
    private static final int ACTION_COPY = 1005;
    private static final int ACTION_MOVE = 1006;
    private static final int ACTION_DELETE = 1007;
    private static final int ACTION_DOWNLOAD = 1008;
    private static final int ACTION_UPLOAD_HERE = 1009;
    private static final int ACTION_ZIP = 1010;
    private static final int ACTION_INFO = 1011;
    private static final int ACTION_SELECT_ALL = 1012;

    /** How long a result stays on screen before it takes itself away. */
    private static final long SNACKBAR_MS = 12000L;

    /** How long a listing may take before it says that it is working on it. */
    private static final long LOADING_HINT_MS = 250L;

    private ServerStore store;
    private FileListAdapter adapter;
    private HomeAdapter homeAdapter;
    private ListView listView;
    private GridView gridView;
    private ListView homeList;
    private View titleGroup;
    private ImageButton btnBack;
    private ImageButton btnView;
    private ImageButton btnMore;
    private TextView headerTitle;
    private View headerChevron;
    private TextView headerCount;
    private View crumbBarView;
    private CrumbBar crumbBar;
    private TextView storageChip;
    private View gaugePanel;
    private View gaugeRule;
    private StorageGaugeView storageGauge;
    private TextView emptyView;
    private View actionBar;
    private View barRule;
    private View selActions;
    private View clipActions;
    private TextView clipPasteLabel;
    private TransferPanel transferPanel;
    private View snackbar;
    private TextView snackbarText;
    private final Handler handler = new Handler();
    private final Runnable hideSnackbar = new Runnable() {
        @Override
        public void run() {
            snackbar.setVisibility(View.GONE);
        }
    };

    private FileSystem currentFs;
    private String currentPath = "/";
    private final List<String> backStackPaths = new ArrayList<>();
    private final List<FileSystem> backStackFs = new ArrayList<>();

    /** The location list is on screen instead of a folder listing. */
    private boolean atHome = true;
    /** The listing is drawn as a grid of cells rather than a list of rows. */
    private boolean gridMode;
    /** True when there is a local volume for the gauge on the location list to describe. */
    private boolean gaugeShown;
    private List<FileSystem> homeVolumes = new ArrayList<>();
    /**
     * The server address that was already known when this activity started. A *change* to the
     * stored address means the user just added or picked a server, and that one is opened.
     */
    private String knownServerUrl = "";

    private List<Entry> clipboard = new ArrayList<>();
    private FileSystem clipboardFs;
    private boolean clipboardCut;

    /**
     * Bumped for every listing that is started. A listing that comes back with an older number
     * belongs to a folder the user has already left and is discarded.
     */
    private int listingGeneration;

    private ProgressDialog progressDialog;
    private volatile boolean cancelled;
    private BackgroundTask<?, ?> runningTask;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
        }
        setContentView(R.layout.activity_main);

        store = new ServerStore(this);
        gridMode = "grid".equals(store.viewMode());
        adapter = new FileListAdapter(this);
        adapter.setSort(store.sortMode(), store.sortAscending());
        adapter.setGridMode(gridMode);
        adapter.setCheckListener(new FileListAdapter.CheckListener() {
            @Override
            public void onCheckTapped(int position) {
                toggleSelectionAt(position);
            }
        });
        homeAdapter = new HomeAdapter(this);

        listView = (ListView) findViewById(R.id.list);
        gridView = (GridView) findViewById(R.id.grid);
        homeList = (ListView) findViewById(R.id.home_list);
        titleGroup = findViewById(R.id.title_group);
        btnBack = (ImageButton) findViewById(R.id.btn_back);
        btnView = (ImageButton) findViewById(R.id.btn_view);
        btnMore = (ImageButton) findViewById(R.id.btn_more);
        headerTitle = (TextView) findViewById(R.id.header_title);
        headerChevron = findViewById(R.id.header_chevron);
        headerCount = (TextView) findViewById(R.id.header_count);
        crumbBarView = findViewById(R.id.crumb_bar);
        crumbBar = (CrumbBar) findViewById(R.id.crumb_scroll);
        storageChip = (TextView) findViewById(R.id.storage_chip);
        gaugePanel = findViewById(R.id.gauge_panel);
        gaugeRule = findViewById(R.id.gauge_rule);
        storageGauge = (StorageGaugeView) findViewById(R.id.storage_gauge);
        emptyView = (TextView) findViewById(R.id.empty);
        actionBar = findViewById(R.id.action_bar);
        barRule = findViewById(R.id.bar_rule);
        selActions = findViewById(R.id.sel_actions);
        clipActions = findViewById(R.id.clip_actions);
        clipPasteLabel = (TextView) findViewById(R.id.clip_paste_label);
        transferPanel = (TransferPanel) findViewById(R.id.transfer_page);
        snackbar = findViewById(R.id.snackbar);
        snackbarText = (TextView) findViewById(R.id.snackbar_text);

        // The two listings share one adapter; only one of them is ever on screen, and the adapter
        // refuses to reuse a view that was built for the other shape.
        listView.setAdapter(adapter);
        gridView.setAdapter(adapter);
        listView.setOnItemClickListener(rowClickListener());
        gridView.setOnItemClickListener(rowClickListener());
        listView.setOnItemLongClickListener(rowLongClickListener());
        gridView.setOnItemLongClickListener(rowLongClickListener());

        homeList.setAdapter(homeAdapter);
        homeList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                onLocationClicked(position);
            }
        });

        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (adapter.isSelectionMode()) {
                    clearSelection();
                } else {
                    navigateUp();
                }
            }
        });
        titleGroup.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterHome();
            }
        });
        btnView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setGridMode(!gridMode);
            }
        });
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMenuDialog();
            }
        });

        crumbBar.setListener(new CrumbBar.Listener() {
            @Override
            public void onHomeClicked() {
                enterHome();
            }

            @Override
            public void onCrumbClicked(String path) {
                if (currentFs != null) {
                    switchTo(currentFs, path, true);
                }
            }
        });

        findViewById(R.id.act_copy).setOnClickListener(selectionAction(ACTION_COPY));
        findViewById(R.id.act_move).setOnClickListener(selectionAction(ACTION_MOVE));
        findViewById(R.id.act_rename).setOnClickListener(selectionAction(ACTION_RENAME));
        findViewById(R.id.act_delete).setOnClickListener(selectionAction(ACTION_DELETE));
        findViewById(R.id.act_more).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (adapter.getSelectedCount() > 0) {
                    showActionsDialog(new ArrayList<>(adapter.getSelected()));
                }
            }
        });
        findViewById(R.id.clip_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearClipboard();
            }
        });
        findViewById(R.id.clip_paste).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                paste();
            }
        });

        findViewById(R.id.snackbar_close).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                snackbar.setVisibility(View.GONE);
            }
        });

        // The bar sits on solid ink, and the icons are drawn in ink for the white rows above it,
        // so they are recoloured here rather than shipped twice.
        tintForDarkBar(findViewById(R.id.act_copy));
        tintForDarkBar(findViewById(R.id.act_move));
        tintForDarkBar(findViewById(R.id.act_rename));
        tintForDarkBar(findViewById(R.id.act_delete));
        tintForDarkBar(findViewById(R.id.act_more));
        tintForDarkBar(findViewById(R.id.clip_cancel));
        tintForDarkBar(findViewById(R.id.clip_paste));

        if (!StorageUtil.hasStoragePermission(this)) {
            requestPermissions(new String[]{
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_STORAGE);
        }

        // The app opens on the list of locations. A server picked earlier is remembered so the
        // app can reopen it, but the list is still where the app starts: it is the level above
        // every volume, local or remote.
        knownServerUrl = store.lastServerUrl();
        enterHome();
    }

    private AdapterView.OnItemClickListener rowClickListener() {
        return new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                onRowClicked(position);
            }
        };
    }

    private AdapterView.OnItemLongClickListener rowLongClickListener() {
        return new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                toggleSelectionAt(position);
                return true;
            }
        };
    }

    private View.OnClickListener selectionAction(final int action) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<Entry> selected = new ArrayList<>(adapter.getSelected());
                if (selected.isEmpty()) {
                    return;
                }
                if (action == ACTION_RENAME && selected.size() != 1) {
                    showMessage(getString(R.string.rename_one_at_a_time));
                    return;
                }
                if (action == ACTION_COPY || action == ACTION_MOVE) {
                    setClipboard(selected, action == ACTION_MOVE);
                    return;
                }
                dispatchAction(action, selected);
            }
        };
    }

    /** Recolours a drawn-in-ink icon for the black bar. SRC_IN keeps the shape and drops the hue. */
    private void tintForDarkBar(View container) {
        if (!(container instanceof android.view.ViewGroup)) {
            return;
        }
        android.view.ViewGroup group = (android.view.ViewGroup) container;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ImageView) {
                ((ImageView) child).setColorFilter(
                        getResources().getColor(R.color.paper), PorterDuff.Mode.SRC_IN);
            }
        }
    }

    // ------------------------------------------------------------ home screen

    /** Shows the list of locations, the level above every volume. */
    private void enterHome() {
        atHome = true;
        // A listing that was still on its way must not print "Loading..." over the list of
        // locations a moment after arriving here.
        handler.removeCallbacks(showLoadingHint);
        List<FileSystem> dropped = new ArrayList<>(backStackFs);
        backStackPaths.clear();
        backStackFs.clear();
        releaseAll(dropped);
        clearSelection();
        refreshHome();
    }

    /** Rebuilds the location list. */
    private void refreshHome() {
        final List<ServerConfig> servers = store.load();
        homeVolumes = StorageUtil.localVolumes(this);
        List<HomeAdapter.Item> items = new ArrayList<>();

        items.add(HomeAdapter.Item.section(getString(R.string.home_section_device)));
        for (FileSystem fs : homeVolumes) {
            long free = fs.getFreeSpace();
            String subtitle = free > 0 ? getString(R.string.storage_free, Format.bytes(free)) : null;
            int icon = "sdcard".equals(kindOf(fs)) ? R.drawable.ic_sdcard : R.drawable.ic_storage;
            items.add(HomeAdapter.Item.volume(fs.getLabel(), subtitle, icon, fs));
        }

        items.add(HomeAdapter.Item.section(getString(R.string.home_section_servers)));
        for (ServerConfig config : servers) {
            items.add(HomeAdapter.Item.server(config.displayName(),
                    config.serverName(), config));
        }
        items.add(HomeAdapter.Item.add(getString(R.string.home_tile_add),
                getString(R.string.home_server_subtitle)));

        homeAdapter.setItems(items);
        updateGauge();
        emptyView.setText(homeVolumes.isEmpty() && servers.isEmpty()
                ? R.string.home_no_local : R.string.empty_folder);
        rebuildCrumbs();
        updateHeader();
        applyMode();
    }

    /** Everything that differs between the location list, the list view and the grid view. */
    private void applyMode() {
        homeList.setVisibility(atHome ? View.VISIBLE : View.GONE);
        listView.setVisibility(!atHome && !gridMode ? View.VISIBLE : View.GONE);
        gridView.setVisibility(!atHome && gridMode ? View.VISIBLE : View.GONE);
        crumbBarView.setVisibility(atHome ? View.GONE : View.VISIBLE);
        // The gauge belongs to the location list: inside a folder the breadcrumb row already
        // carries the free space of whatever is open.
        boolean gauge = atHome && gaugeShown;
        gaugePanel.setVisibility(gauge ? View.VISIBLE : View.GONE);
        gaugeRule.setVisibility(gauge ? View.VISIBLE : View.GONE);
        if (atHome) {
            emptyView.setVisibility(homeAdapter.getCount() == 0 ? View.VISIBLE : View.GONE);
        }
        updateActionBar();
        updateHeader();
    }

    /**
     * Fills the gauge with how full the device is.
     *
     * <p>The first local volume is the internal storage, which is the one Cx File Explorer puts in
     * that ring. A device that reports no size gets an empty ring and a dash rather than a guess.</p>
     */
    private void updateGauge() {
        FileSystem primary = null;
        for (FileSystem fs : homeVolumes) {
            if (fs instanceof LocalFileSystem) {
                primary = fs;
                break;
            }
        }
        gaugeShown = primary != null;
        if (!gaugeShown) {
            return;
        }
        long free = primary.getFreeSpace();
        long total = primary.getTotalSpace();
        if (free >= 0 && total > 0) {
            long used = total - free;
            storageGauge.setUsage(
                    getString(R.string.storage_percent, Math.round(used * 100f / total)),
                    primary.getLabel(),
                    getString(R.string.storage_chip_free_total,
                            Format.bytes(used), Format.bytes(total)),
                    (float) used / (float) total);
        } else {
            storageGauge.setUsage(getString(R.string.storage_unknown_short),
                    primary.getLabel(), "", -1f);
        }
    }

    /**
     * The title row and the back button change shape with the state of the screen: the volume
     * name normally, the selection counter while entries are ticked, and a close mark instead of
     * an arrow at the same time - the same three states Cx puts in that row.
     */
    private void updateHeader() {
        boolean selecting = adapter.isSelectionMode() && !atHome;
        titleGroup.setVisibility(selecting ? View.GONE : View.VISIBLE);
        headerCount.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (selecting) {
            headerCount.setText(getString(R.string.selection_count,
                    adapter.getSelectedCount(), adapter.getCount()));
        }
        btnBack.setVisibility(atHome ? View.GONE : View.VISIBLE);
        btnBack.setImageResource(selecting ? R.drawable.ic_close : R.drawable.ic_back);
        btnBack.setContentDescription(getString(
                selecting ? R.string.action_close : R.string.action_back));
        btnView.setVisibility(atHome ? View.GONE : View.VISIBLE);
        btnView.setImageResource(gridMode ? R.drawable.ic_view_list : R.drawable.ic_view_grid);
        headerChevron.setVisibility(atHome ? View.GONE : View.VISIBLE);
        headerTitle.setText(atHome ? getString(R.string.app_name)
                : (currentFs == null ? "" : currentFs.getLabel()));
    }

    private void rebuildCrumbs() {
        crumbBar.setPath(atHome ? null : currentFs, atHome ? "/" : currentPath);
    }

    /**
     * The chip on the right of the breadcrumb row.
     *
     * <p>A local volume reports what fraction of it is in use; a WebDAV collection reports free
     * space against its quota, which is the pair Cx shows for a remote place. A server that
     * refuses to answer a quota request gets a dash rather than a guess.</p>
     */
    private void updateStorageChip(long free, long total) {
        if (atHome || currentFs == null) {
            storageChip.setText("");
            return;
        }
        if (currentFs.isRemote()) {
            if (free >= 0 && total > 0) {
                storageChip.setText(getString(R.string.storage_chip_free_total,
                        Format.bytes(free), Format.bytes(total)));
            } else if (free > 0) {
                storageChip.setText(Format.bytes(free));
            } else {
                storageChip.setText(R.string.storage_unknown_short);
            }
            return;
        }
        if (free >= 0 && total > 0) {
            storageChip.setText(getString(R.string.storage_percent,
                    (int) Math.round((total - free) * 100d / (double) total)));
        } else {
            storageChip.setText(R.string.storage_unknown_short);
        }
    }

    private static String kindOf(FileSystem fs) {
        return fs instanceof LocalFileSystem ? ((LocalFileSystem) fs).getKind() : "storage";
    }

    private void onLocationClicked(int position) {
        if (position < 0 || position >= homeAdapter.getCount() || homeAdapter.isSection(position)) {
            return;
        }
        HomeAdapter.Item item = homeAdapter.itemAt(position);
        if (item.add) {
            startActivity(new Intent(this, ConnectActivity.class));
        } else if (item.fs != null) {
            switchTo(item.fs, "/", false);
        } else if (item.server != null) {
            openServer(item.server, false);
        }
    }

    private void setGridMode(boolean grid) {
        gridMode = grid;
        store.setViewMode(grid ? "grid" : "list");
        adapter.setGridMode(grid);
        applyMode();
    }

    // ------------------------------------------------------------- navigation

    /**
     * Opens a folder. Every path through the browser ends up here, so this is also where the
     * activity leaves the home grid and where a remote collection is remembered for next launch.
     */
    private void switchTo(FileSystem fs, String path, boolean keepHistory) {
        List<FileSystem> dropped = new ArrayList<>();
        if (!keepHistory) {
            dropped.addAll(backStackFs);
            backStackPaths.clear();
            backStackFs.clear();
        } else if (currentFs != null) {
            backStackPaths.add(currentPath);
            backStackFs.add(currentFs);
        }
        if (currentFs != null && currentFs != fs) {
            dropped.add(currentFs);
        }
        currentFs = fs;
        // After the switch, so the check sees the new current folder and the new way back.
        releaseAll(dropped);
        currentPath = JvmNames.normalize(path);
        atHome = false;
        adapter.clearSelection();
        if (fs instanceof LocalFileSystem) {
            store.setLastLocalPath(currentPath);
        } else if (fs.getReference() != null) {
            rememberServer(fs.getReference());
        }
        showListingPending();
        applyMode();
        listView.setSelection(0);
        gridView.setSelection(0);
        refresh();
    }

    /**
     * Notes which remote connection the browser is in, so the next launch can reopen it. The
     * reference is a WebDAV URL or an {@code smb://} address - whichever protocol it is, it is
     * the same string that connection would save.
     */
    private void rememberServer(String reference) {
        store.setLastServerUrl(reference);
        knownServerUrl = reference;
    }

    /**
     * Closes a file system the browser has let go of, unless something still holds it: the open
     * folder, the way back, or the clipboard.
     *
     * <p>Closing used to be harmless - WebDAV has nothing to tear down - so a back end on the back
     * stack or on the clipboard was closed and then used again. An SMB share's close is real and
     * final, so only a file system nothing refers to any more may be closed.</p>
     */
    private void release(FileSystem fs) {
        if (fs == null || fs == currentFs || fs == clipboardFs || backStackFs.contains(fs)) {
            return;
        }
        fs.close();
    }

    private void releaseAll(List<FileSystem> dropped) {
        for (FileSystem fs : dropped) {
            release(fs);
        }
    }

    private void openServer(ServerConfig config, boolean keepHistory) {
        FileSystem fs;
        try {
            fs = FileSystems.forRemote(config, store);
        } catch (IOException e) {
            showError("Cannot open " + config.displayName() + "\n" + TransferTask.message(e));
            return;
        }
        knownServerUrl = config.reference();
        switchTo(fs, "/", keepHistory);
    }

    public void refresh() {
        if (atHome) {
            refreshHome();
            return;
        }
        if (currentFs == null) {
            enterHome();
            return;
        }
        updateBreadcrumb();
        // Listings are slow enough over WebDAV that two of them can overlap. Each one carries the
        // number it was started with, and only the newest is allowed to touch the list.
        final int generation = ++listingGeneration;
        final FileSystem fs = currentFs;
        final String path = currentPath;
        final boolean hidden = store.showHidden();
        new BackgroundTask<Void, List<Entry>>(this) {
            private Exception error;
            private long freeSpace = -1L;
            private long totalSpace = -1L;

            @Override
            protected List<Entry> run(Void param) throws Exception {
                try {
                    List<Entry> entries = fs.list(path, hidden);
                    // Read the space figures here, not in done(): they are requests to the server
                    // when the file system is remote, and done() runs on the UI thread.
                    try {
                        freeSpace = fs.getFreeSpace();
                        totalSpace = fs.getTotalSpace();
                    } catch (Exception ignored) {
                        freeSpace = -1L; // a server without quota support is not a failure
                        totalSpace = -1L;
                    }
                    return entries;
                } catch (Exception e) {
                    error = e;
                    throw e;
                }
            }

            @Override
            protected void done(List<Entry> result, Exception failure) {
                if (generation != listingGeneration) {
                    // The user moved on while this listing was in flight. Showing it now would put
                    // one folder's entries under another folder's path.
                    return;
                }
                handler.removeCallbacks(showLoadingHint);
                if (failure != null) {
                    showError("Cannot open " + currentPath + "\n" + TransferTask.message(failure));
                    if (adapter.getCount() == 0) {
                        emptyView.setText("Empty or unreadable");
                        emptyView.setVisibility(View.VISIBLE);
                    }
                    return;
                }
                adapter.setEntries(result);
                adapter.setSort(store.sortMode(), store.sortAscending());
                emptyView.setText(R.string.empty_folder);
                emptyView.setVisibility(result.isEmpty() ? View.VISIBLE : View.GONE);
                updateStorageChip(freeSpace, totalSpace);
                updateHeader();
                updateActionBar();
                // A new folder is exactly the kind of full-screen change an e-paper panel shows
                // traces of, so this is where a refresh is worth its cost.
                EinkRefresh.flashWhenEnabled(MainActivity.this, store.einkFlash());
            }
            // Not the default serial queue: there one hanging server holds up every folder.
        }.executeOnExecutor(android.os.AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /**
     * Empties the listing while a folder is on its way.
     *
     * <p>The list keeps its adapter data across a navigation, so without this the folder that was
     * open before stayed on screen under the new path: opening a WebDAV server from the location
     * list showed the local folder from earlier, for as long as the server took to answer, before
     * snapping to the right listing.</p>
     *
     * <p>The notice itself is delayed. A local folder answers in milliseconds, and printing
     * "Loading..." for one frame on an e-paper panel is a flash of text for nothing; a server
     * that takes seconds gets the words.</p>
     */
    private void showListingPending() {
        handler.removeCallbacks(showLoadingHint);
        adapter.setEntries(new ArrayList<Entry>());
        emptyView.setVisibility(View.GONE);
        updateActionBar();
        handler.postDelayed(showLoadingHint, LOADING_HINT_MS);
    }

    private final Runnable showLoadingHint = new Runnable() {
        @Override
        public void run() {
            emptyView.setText(R.string.loading);
            emptyView.setVisibility(View.VISIBLE);
        }
    };

    private void updateBreadcrumb() {
        rebuildCrumbs();
        updateHeader();
        // Until the listing comes back the quota is unknown; a stale figure from the previous
        // folder would be worse than a dash.
        storageChip.setText(R.string.storage_unknown_short);
    }

    private void navigateUp() {
        if (!backStackPaths.isEmpty()) {
            String path = backStackPaths.remove(backStackPaths.size() - 1);
            FileSystem fs = backStackFs.remove(backStackFs.size() - 1);
            if (fs != currentFs) {
                FileSystem left = currentFs;
                currentFs = fs;
                release(left);
            }
            currentPath = path;
            listView.setSelection(0);
            gridView.setSelection(0);
            showListingPending();
            refresh();
            return;
        }
        if (!"/".equals(currentPath)) {
            currentPath = JvmNames.parent(currentPath);
            listView.setSelection(0);
            gridView.setSelection(0);
            showListingPending();
            refresh();
            return;
        }
        // At the top of a location, "up" leaves it rather than closing the app: the tile grid is
        // the level above a volume or a server.
        enterHome();
    }

    private void onRowClicked(int position) {
        if (position < 0 || position >= adapter.getCount()) {
            return;
        }
        Entry entry = adapter.entryAt(position);
        if (adapter.isSelectionMode()) {
            adapter.toggleSelection(position);
            updateActionBar();
            updateHeader();
            return;
        }
        if (entry.directory) {
            switchTo(currentFs, entry.path, true);
        } else {
            openEntry(entry);
        }
    }

    /** Tapping a checkbox, or a long press anywhere on the row, starts or extends a selection. */
    private void toggleSelectionAt(int position) {
        if (position < 0 || position >= adapter.getCount()) {
            return;
        }
        boolean selected = adapter.toggleSelection(position);
        updateActionBar();
        updateHeader();
        if (!adapter.isSelectionMode() && !selected) {
            return;
        }
        // A selection is a mode the user has to notice, so the panel is cleared for it once.
        EinkRefresh.flashWhenEnabled(this, store.einkFlash());
    }

    private void clearSelection() {
        adapter.clearSelection();
        updateActionBar();
        updateHeader();
    }

    /**
     * The bar at the bottom, which is either the actions for the current selection, the clipboard,
     * or absent. Cx puts both in the same place, and so does this: the bar never changes height,
     * so showing or hiding it does not move the listing under the user's finger.
     */
    private void updateActionBar() {
        boolean selecting = !atHome && adapter.isSelectionMode();
        boolean clipReady = clipboardFs != null && !clipboard.isEmpty();
        selActions.setVisibility(selecting ? View.VISIBLE : View.GONE);
        clipActions.setVisibility(!selecting && clipReady ? View.VISIBLE : View.GONE);
        boolean visible = selecting || clipReady;
        actionBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        barRule.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (clipReady) {
            clipPasteLabel.setText(clipboardCut ? R.string.action_move_here : R.string.action_paste);
        }
    }

    /** Refreshes both bars after the selection changed. */
    private void updateSelectionBar() {
        updateActionBar();
        updateHeader();
    }

    // ------------------------------------------------------------ open / view

    /** Fills the extras that ViewerActivity needs to reopen the same resource. */
    private Intent viewerIntent(Entry entry, String mime, boolean edit, boolean isNew) {
        Intent intent = new Intent(this, ViewerActivity.class);
        intent.putExtra(ViewerActivity.EXTRA_FS_REMOTE, entry.fs.isRemote());
        intent.putExtra(ViewerActivity.EXTRA_FS_LABEL, entry.fs.getLabel());
        intent.putExtra(ViewerActivity.EXTRA_PATH, entry.path);
        intent.putExtra(ViewerActivity.EXTRA_NAME, entry.name);
        intent.putExtra(ViewerActivity.EXTRA_MIME, mime);
        intent.putExtra(ViewerActivity.EXTRA_SIZE, entry.size);
        intent.putExtra(ViewerActivity.EXTRA_EDIT, edit);
        intent.putExtra(ViewerActivity.EXTRA_IS_NEW, isNew);
        if (entry.fs instanceof LocalFileSystem) {
            File root = ((LocalFileSystem) entry.fs).getRoot();
            intent.putExtra(ViewerActivity.EXTRA_LOCAL_ROOT, root.getAbsolutePath());
            intent.putExtra(ViewerActivity.EXTRA_LOCAL_FILE,
                    ((LocalFileSystem) entry.fs).toFile(entry.path).getAbsolutePath());
        }
        if (entry.fs.getReference() != null) {
            intent.putExtra(ViewerActivity.EXTRA_FS_URL, entry.fs.getReference());
        }
        return intent;
    }

    private void openEntry(final Entry entry) {
        String mime = entry.mimeType != null ? entry.mimeType : MimeUtil.forName(entry.name);
        if (MimeUtil.isTextLike(mime, entry.name) || "application/octet-stream".equals(mime)) {
            startActivityForResult(viewerIntent(entry, mime, false, false), REQUEST_VIEWER);
            return;
        }
        openWithSystem(entry);
    }

    /** Hands the file to whatever app can display it, caching remote files locally first. */
    private void openWithSystem(final Entry entry) {
        if (entry.fs instanceof LocalFileSystem) {
            File file = ((LocalFileSystem) entry.fs).toFile(entry.path);
            if (!file.exists()) {
                showError("File no longer exists");
                return;
            }
            startViewerForFile(file, entry.mimeType != null ? entry.mimeType : MimeUtil.forName(entry.name));
            return;
        }
        final File cacheDir = StorageUtil.cacheDir(this);
        showProgress("Downloading", entry.name + " for viewing");
        final BackgroundTask<Void, File> task = new BackgroundTask<Void, File>(this) {
            @Override
            protected File run(Void param) throws Exception {
                File target = Compat.tempFile(cacheDir, "view", Compat.extensionOf(entry.name));
                OutputStream out = new FileOutputStream(target);
                try {
                    currentFs.readInto(entry.path, out, new com.dsh.inkfiles.fs.TransferListener() {
                        @Override
                        public boolean onProgress(long transferred, long total) {
                            if (total > 0) {
                                progress((int) (transferred * 100 / total), entry.name);
                            }
                            return !cancelled;
                        }
                    });
                } finally {
                    out.close();
                }
                return target;
            }

            @Override
            protected void done(File result, Exception failure) {
                dismissProgress();
                if (failure != null) {
                    showError("Download failed: " + TransferTask.message(failure));
                    return;
                }
                startViewerForFile(result, entry.mimeType != null ? entry.mimeType : MimeUtil.forName(entry.name));
            }
        };
        startTask(task);
    }

    private void startViewerForFile(File file, String mime) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        Uri uri = Uri.parse(Compat.publicContentUri(getPackageName() + ".files", file));
        intent.setDataAndType(uri, mime == null ? "*/*" : mime);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, "Open with"));
        } catch (android.content.ActivityNotFoundException e) {
            // No app claims this type: fall back to our own text/image viewer.
            Intent fallback = new Intent(this, ViewerActivity.class);
            fallback.putExtra(ViewerActivity.EXTRA_LOCAL_FILE, file.getAbsolutePath());
            fallback.putExtra(ViewerActivity.EXTRA_NAME, file.getName());
            fallback.putExtra(ViewerActivity.EXTRA_MIME, mime);
            startActivity(fallback);
        } catch (Exception e) {
            showError("Cannot open " + file.getName() + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ action sheet

    private void showActionsDialog(final List<Entry> selected) {
        final List<String> labels = new ArrayList<>();
        final List<Integer> ids = new ArrayList<>();
        Entry first = selected.get(0);
        boolean writable = !(currentFs instanceof ReadOnlyFileSystem);
        labels.add(getString(R.string.action_open));
        ids.add(ACTION_OPEN);
        if (selected.size() == 1 && !first.directory) {
            labels.add(getString(R.string.action_view));
            ids.add(ACTION_VIEW);
            if (writable) {
                labels.add(getString(R.string.action_edit));
                ids.add(ACTION_EDIT);
            }
        }
        labels.add(getString(R.string.action_copy));
        ids.add(ACTION_COPY);
        if (writable) {
            labels.add(getString(R.string.action_move));
            ids.add(ACTION_MOVE);
        }
        if (writable && selected.size() == 1) {
            labels.add(getString(R.string.action_rename));
            ids.add(ACTION_RENAME);
        }
        if (writable) {
            labels.add(getString(R.string.action_delete));
            ids.add(ACTION_DELETE);
        }
        if (currentFs != null && currentFs.isRemote()) {
            labels.add(getString(R.string.action_download));
            ids.add(ACTION_DOWNLOAD);
        }
        if (currentFs != null && !currentFs.isRemote()) {
            labels.add(getString(R.string.action_upload));
            ids.add(ACTION_UPLOAD_HERE);
            labels.add(getString(R.string.action_zip));
            ids.add(ACTION_ZIP);
        }
        labels.add(getString(R.string.action_info));
        ids.add(ACTION_INFO);

        AppDialogs.builder(this)
                .setTitle(selected.size() == 1 ? first.name : Format.count(selected.size(), "item"))
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        // Choosing from the sheet ends selection mode, exactly like a
                        // context menu selection does; the action still gets the full list.
                        int action = ids.get(which);
                        List<Entry> chosen = new ArrayList<>(selected);
                        adapter.clearSelection();
                        updateSelectionBar();
                        dispatchAction(action, chosen);
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /** Single place that turns a chosen action id into work, shared by both menus. */
    private void dispatchAction(int action, List<Entry> selected) {
        if (selected.isEmpty()) {
            return;
        }
        switch (action) {
            case ACTION_OPEN: {
                Entry first = selected.get(0);
                adapter.clearSelection();
                updateSelectionBar();
                if (first.directory) {
                    switchTo(currentFs, first.path, true);
                } else {
                    openEntry(first);
                }
                break;
            }
            case ACTION_VIEW:
                adapter.clearSelection();
                updateSelectionBar();
                openEntry(selected.get(0));
                break;
            case ACTION_EDIT:
                adapter.clearSelection();
                updateSelectionBar();
                editEntry(selected.get(0));
                break;
            case ACTION_COPY:
                setClipboard(selected, false);
                break;
            case ACTION_MOVE:
                setClipboard(selected, true);
                break;
            case ACTION_RENAME:
                promptRename(selected.get(0));
                break;
            case ACTION_DELETE:
                confirmDelete(selected);
                break;
            case ACTION_DOWNLOAD:
                downloadEntries(selected);
                break;
            case ACTION_UPLOAD_HERE:
                pickFilesToUpload();
                break;
            case ACTION_ZIP:
                zipSelection(selected);
                break;
            case ACTION_SELECT_ALL:
                adapter.selectAll(true);
                updateSelectionBar();
                break;
            case ACTION_INFO:
                showInfo(selected.get(0));
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------ file actions

    private void editEntry(Entry entry) {
        if (refuseReadOnly(currentFs)) {
            return;
        }
        startActivityForResult(viewerIntent(entry, entry.mimeType, true, false), REQUEST_VIEWER);
    }

    /**
     * Puts the selection on the clipboard and leaves the folder.
     *
     * <p>Cx goes back to the top level here, and so does this: what is on the clipboard has to be
     * pasted somewhere else, and on this device "somewhere else" is usually a different volume -
     * the internal storage, a card, another server. The clipboard bar then stays at the bottom
     * until the entries are pasted or the clipboard is dropped.</p>
     */
    private void setClipboard(List<Entry> entries, boolean cut) {
        if (cut && refuseReadOnly(currentFs)) {
            return;
        }
        clipboard = new ArrayList<>(entries);
        FileSystem previous = clipboardFs;
        clipboardFs = currentFs;
        clipboardCut = cut;
        release(previous);
        clearSelection();
        enterHome();
        showMessage(Format.count(entries.size(), "item") + (cut ? " ready to move" : " ready to copy")
                + ". Open the target folder, then Paste.");
    }

    /** Drops the clipboard, which removes the paste bar from the bottom of the screen. */
    private void clearClipboard() {
        clipboard.clear();
        FileSystem previous = clipboardFs;
        clipboardFs = null;
        clipboardCut = false;
        release(previous);
        updateActionBar();
    }

    public void paste() {
        if (clipboard.isEmpty() || clipboardFs == null) {
            showMessage("Nothing to paste");
            return;
        }
        if (currentFs == null || atHome) {
            showMessage(getString(R.string.paste_needs_folder));
            return;
        }
        final List<Entry> items = new ArrayList<>(clipboard);
        final FileSystem sourceFs = clipboardFs;
        final boolean move = clipboardCut;
        if (refuseReadOnly(currentFs) || move && refuseReadOnly(sourceFs)) {
            return;
        }
        final FileSystem targetFs = currentFs;
        final String targetDir = currentPath;

        beginTransfer(move ? R.string.transfer_moving : R.string.transfer_copying,
                sourceLabel(sourceFs, items), locationOf(targetFs, targetDir), items.size());
        final TransferTask transfer = new TransferTask();
        final BackgroundTask<Void, TransferTask.Result> task = new BackgroundTask<Void, TransferTask.Result>(this) {
            @Override
            protected TransferTask.Result run(Void param) {
                return transfer.transfer(sourceFs, items, targetFs, targetDir, move, false,
                        new TransferTask.Callback() {
                            @Override
                            public void onProgress(int index, int total, String name, long transferred, long totalBytes) {
                                publishProgress(index, total, transferred, totalBytes);
                            }

                            @Override
                            public boolean isCancelled() {
                                return cancelled;
                            }
                        });
            }

            @Override
            protected void done(TransferTask.Result result, Exception failure) {
                transferPanel.hide();
                if (failure != null) {
                    showError("Transfer failed: " + TransferTask.message(failure));
                    return;
                }
                // A cancelled run is not a failure report: what the user asked for happened.
                if (cancelled) {
                    showMessage(getString(R.string.transfer_cancelled));
                    refresh();
                    return;
                }
                if (move && result.failed == 0) {
                    clearClipboard();
                }
                reportResult(move ? R.string.verb_moved : R.string.verb_copied, result, items,
                        targetFs, targetDir);
                refresh();
            }

            @Override
            protected void onProgress(Object... values) {
                transferPanel.progress(valueAt(values, 0, 0), valueAt(values, 1, 1),
                        longAt(values, 2), longAt(values, 3));
            }
        };
        startTask(task);
    }

    /** Says so and returns true when {@code fs} is a connection that must not be changed. */
    private boolean refuseReadOnly(FileSystem fs) {
        if (fs instanceof ReadOnlyFileSystem) {
            showMessage(getString(R.string.read_only_refused));
            return true;
        }
        return false;
    }

    /** Puts the transfer page on screen and arms its cancel button. */
    private void beginTransfer(int titleRes, String from, String to, int itemCount) {
        cancelled = false;
        transferPanel.begin(titleRes, from, to, itemCount);
        transferPanel.setCancelListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelled = true;
            }
        });
    }

    /** "Internal storage /Download", the shape Cx prints under From and To. */
    private static String locationOf(FileSystem fs, String path) {
        String label = fs == null ? "" : fs.getLabel();
        String normalized = JvmNames.normalize(path);
        if ("/".equals(normalized)) {
            return label;
        }
        return label.length() == 0 ? normalized : label + " " + normalized;
    }

    /** What is being moved away from: the file itself, or the folder it was picked in. */
    private static String sourceLabel(FileSystem fs, List<Entry> items) {
        if (items.size() == 1) {
            return locationOf(fs, items.get(0).path);
        }
        return locationOf(fs, JvmNames.parent(items.get(0).path))
                + " (" + items.size() + " items)";
    }

    private void promptRename(final Entry entry) {
        if (refuseReadOnly(currentFs)) {
            return;
        }
        final EditText input = new EditText(this);
        input.setText(entry.name);
        input.setSelection(entry.name.length());
        AppDialogs.builder(this)
                .setTitle(R.string.action_rename)
                .setView(input)
                .setPositiveButton(R.string.action_confirm, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String newName = input.getText().toString().trim();
                        if (newName.isEmpty() || newName.equals(entry.name)) {
                            adapter.clearSelection();
                            updateSelectionBar();
                            return;
                        }
                        runSimple("Renaming", new TaskBody() {
                            @Override
                            public String run() throws Exception {
                                currentFs.rename(entry.path, newName);
                                return "Renamed to " + newName;
                            }
                        });
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void confirmDelete(final List<Entry> entries) {
        if (refuseReadOnly(currentFs)) {
            return;
        }
        AppDialogs.builder(this)
                .setTitle(R.string.action_delete)
                .setMessage("Delete " + Format.count(entries.size(), "item") + " permanently?"
                        + (currentFs != null && currentFs.isRemote() ? "\n\nThis deletes it on the server." : ""))
                .setPositiveButton(R.string.action_delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        deleteEntries(entries);
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void confirmDeleteSelection() {
        List<Entry> selected = new ArrayList<>(adapter.getSelected());
        if (!selected.isEmpty()) {
            confirmDelete(selected);
        }
    }

    private void deleteEntries(final List<Entry> entries) {
        final FileSystem fs = currentFs;
        beginTransfer(R.string.transfer_deleting, sourceLabel(fs, entries), null, entries.size());
        final TransferTask transfer = new TransferTask();
        final BackgroundTask<Void, TransferTask.Result> task = new BackgroundTask<Void, TransferTask.Result>(this) {
            @Override
            protected TransferTask.Result run(Void param) {
                return transfer.delete(fs, entries, new TransferTask.Callback() {
                    @Override
                    public void onProgress(int index, int total, String name, long transferred, long totalBytes) {
                        publishProgress(index, total, 0L, 0L);
                    }

                    @Override
                    public boolean isCancelled() {
                        return cancelled;
                    }
                });
            }

            @Override
            protected void done(TransferTask.Result result, Exception failure) {
                transferPanel.hide();
                adapter.clearSelection();
                updateSelectionBar();
                if (failure != null) {
                    showError("Delete failed: " + TransferTask.message(failure));
                    return;
                }
                if (cancelled) {
                    showMessage(getString(R.string.transfer_cancelled));
                    refresh();
                    return;
                }
                reportResult(R.string.verb_deleted, result, entries, null, null);
                refresh();
            }

            @Override
            protected void onProgress(Object... values) {
                transferPanel.progress(valueAt(values, 0, 0), valueAt(values, 1, 1),
                        longAt(values, 2), longAt(values, 3));
            }
        };
        startTask(task);
    }

    private void downloadEntries(final List<Entry> entries) {
        if (currentFs == null || !currentFs.isRemote()) {
            showMessage("Downloads apply to server files; use Copy for local files");
            return;
        }
        final File target = StorageUtil.downloadDir(this);
        final List<Entry> items = new ArrayList<>(entries);
        final FileSystem sourceFs = currentFs;
        final FileSystem local = new LocalFileSystem(target, "Download", "Download");
        beginTransfer(R.string.transfer_downloading, sourceLabel(sourceFs, items),
                locationOf(local, "/"), items.size());
        final TransferTask transfer = new TransferTask();
        final BackgroundTask<Void, TransferTask.Result> task = new BackgroundTask<Void, TransferTask.Result>(this) {
            @Override
            protected TransferTask.Result run(Void param) {
                return transfer.transfer(sourceFs, items, local, "/", false, false, new TransferTask.Callback() {
                    @Override
                    public void onProgress(int index, int total, String name, long transferred, long totalBytes) {
                        publishProgress(index, total, transferred, totalBytes);
                    }

                    @Override
                    public boolean isCancelled() {
                        return cancelled;
                    }
                });
            }

            @Override
            protected void onProgress(Object... values) {
                transferPanel.progress(valueAt(values, 0, 0), valueAt(values, 1, 1),
                        longAt(values, 2), longAt(values, 3));
            }

            @Override
            protected void done(TransferTask.Result result, Exception failure) {
                transferPanel.hide();
                adapter.clearSelection();
                updateSelectionBar();
                if (failure != null) {
                    showError("Download failed: " + TransferTask.message(failure));
                    return;
                }
                if (cancelled) {
                    showMessage(getString(R.string.transfer_cancelled));
                    refresh();
                    return;
                }
                // The pasted-to place is the real directory, not the label the panel shows.
                reportResult(R.string.verb_saved, result, items, local, "/");
            }
        };
        startTask(task);
    }

    private void zipSelection(final List<Entry> entries) {
        final List<Entry> items = new ArrayList<>(entries);
        String suggested = items.size() == 1 ? JvmNames.splitExtension(items.get(0).name)[0] + ".zip" : "archive.zip";
        final String name;
        try {
            name = FileOps.uniqueTargetName(currentFs, currentPath, suggested);
        } catch (IOException e) {
            showError("Zip failed: " + TransferTask.message(e));
            return;
        }
        final FileSystem fs = currentFs;
        beginTransfer(R.string.transfer_zipping, sourceLabel(fs, items),
                locationOf(fs, JvmNames.join(currentPath, name)), items.size());
        final BackgroundTask<Void, Long> task = new BackgroundTask<Void, Long>(this) {
            @Override
            protected Long run(Void param) throws Exception {
                return ZipUtil.zip(fs, items, JvmNames.join(currentPath, name), name,
                        new com.dsh.inkfiles.fs.TransferListener() {
                            @Override
                            public boolean onProgress(long transferred, long total) {
                                return !cancelled;
                            }

                            @Override
                            public boolean isCancelled() {
                                return cancelled;
                            }
                        });
            }

            @Override
            protected void done(Long result, Exception failure) {
                transferPanel.hide();
                adapter.clearSelection();
                updateSelectionBar();
                if (cancelled) {
                    showMessage(getString(R.string.transfer_cancelled));
                    refresh();
                    return;
                }
                if (failure != null) {
                    showError("Zip failed: " + TransferTask.message(failure));
                    return;
                }
                showMessage(getString(R.string.snackbar_one, name, getString(R.string.verb_created))
                        + " (" + Format.bytes(result == null ? 0 : result) + ")");
                refresh();
            }
        };
        startTask(task);
    }

    private void showInfo(final Entry entry) {
        final StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(entry.name).append('\n');
        sb.append("Location: ").append(entry.fs.getDisplayRoot()).append(entry.path).append('\n');
        sb.append("Type: ").append(entry.directory ? "Folder"
                : (entry.mimeType != null ? entry.mimeType : MimeUtil.forName(entry.name))).append('\n');
        if (!entry.directory && entry.size >= 0) {
            sb.append("Size: ").append(Format.bytes(entry.size))
                    .append(" (").append(entry.size).append(" bytes)\n");
        }
        if (entry.lastModified > 0) {
            sb.append("Modified: ").append(Format.dateTime(entry.lastModified)).append('\n');
        }
        if (entry.etag != null && !entry.etag.isEmpty()) {
            sb.append("ETag: ").append(entry.etag).append('\n');
        }
        sb.append("Backend: ").append(FileSystems.describe(entry.fs));
        AppDialogs.builder(this)
                .setTitle(R.string.action_info)
                .setMessage(sb.toString())
                .setPositiveButton(R.string.action_confirm, null)
                .show();
    }

    // ------------------------------------------------------------- new content

    private void promptNewFolder() {
        if (currentFs == null || refuseReadOnly(currentFs)) {
            return;
        }
        final EditText input = new EditText(this);
        input.setHint("Folder name");
        AppDialogs.builder(this)
                .setTitle(R.string.action_new_folder)
                .setView(input)
                .setPositiveButton(R.string.action_create, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String name = input.getText().toString().trim();
                        if (name.isEmpty()) {
                            return;
                        }
                        runSimple("Creating folder", new TaskBody() {
                            @Override
                            public String run() throws Exception {
                                currentFs.mkdir(JvmNames.join(currentPath, name));
                                return "Created " + name;
                            }
                        });
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void promptNewFile() {
        if (currentFs == null || refuseReadOnly(currentFs)) {
            return;
        }
        final EditText input = new EditText(this);
        input.setHint("notes.txt");
        AppDialogs.builder(this)
                .setTitle(R.string.action_new_file)
                .setView(input)
                .setPositiveButton(R.string.action_create, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String name = input.getText().toString().trim();
                        if (name.isEmpty()) {
                            return;
                        }
                        final Entry placeholder = new Entry(currentFs, JvmNames.join(currentPath, name),
                                name, false, -1L, System.currentTimeMillis(),
                                MimeUtil.forName(name), null);
                        runSimple("Creating file", new TaskBody() {
                            @Override
                            public String run() throws Exception {
                                if (placeholder.fs.exists(placeholder.path)) {
                                    throw new IOException("A file or folder with that name already exists");
                                }
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        startActivityForResult(viewerIntent(placeholder,
                                                placeholder.mimeType, true, true), REQUEST_VIEWER);
                                    }
                                });
                                return null;
                            }
                        });
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void pickFilesToUpload() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, getString(R.string.action_upload)), REQUEST_OPEN_FILES);
        } catch (Exception e) {
            showError("No file picker available on this device");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_OPEN_FILES && resultCode == RESULT_OK) {
            if (data != null && data.getData() != null) {
                uploadUri(data.getData());
            } else if (data != null && data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    uploadUri(data.getClipData().getItemAt(i).getUri());
                }
            }
        } else if (requestCode == REQUEST_IMPORT_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            String name = queryDisplayName(uri);
            importFrom(new TextSource() {
                @Override
                public String read() throws IOException {
                    return readUri(uri);
                }
            }, name == null ? "" : name);
        } else if (requestCode == REQUEST_VIEWER) {
            // The viewer may have saved an edit or created a new file.
            refresh();
        }
    }

    /** Uploads one picked document into the current folder, over any back end. */
    private void uploadUri(final Uri uri) {
        final FileSystem targetFs = currentFs;
        final String targetDir = currentPath;
        if (targetFs == null || uri == null) {
            return;
        }
        long reportedSize = querySize(uri);
        String displayName = queryDisplayName(uri);
        // The name comes from another app.
        if (!JvmNames.isSafeName(displayName)) {
            displayName = "upload-" + System.currentTimeMillis();
        }
        final String name;
        try {
            name = FileOps.uniqueTargetName(targetFs, targetDir, displayName);
        } catch (IOException e) {
            showError("Upload failed: " + TransferTask.message(e));
            return;
        }
        final long size = reportedSize;
        beginTransfer(R.string.transfer_uploading, displayName,
                locationOf(targetFs, JvmNames.join(targetDir, name)), 1);
        final BackgroundTask<Void, Long> task = new BackgroundTask<Void, Long>(this) {
            @Override
            protected Long run(Void param) throws Exception {
                InputStream in = openInput(uri);
                if (in == null) {
                    throw new Exception("Cannot read the selected file");
                }
                try {
                    final long[] written = new long[1];
                    targetFs.writeFile(JvmNames.join(targetDir, name), in, size,
                            new com.dsh.inkfiles.fs.TransferListener() {
                                @Override
                                public boolean onProgress(long transferred, long total) {
                                    written[0] = transferred;
                                    publishProgress(0, 1, transferred, total > 0 ? total : size);
                                    return !cancelled;
                                }
                            });
                    return written[0];
                } finally {
                    in.close();
                }
            }

            @Override
            protected void onProgress(Object... values) {
                transferPanel.progress(valueAt(values, 0, 0), valueAt(values, 1, 1),
                        longAt(values, 2), longAt(values, 3));
            }

            @Override
            protected void done(Long result, Exception failure) {
                transferPanel.hide();
                if (cancelled) {
                    showMessage(getString(R.string.transfer_cancelled));
                    refresh();
                    return;
                }
                if (failure != null) {
                    showError("Upload failed: " + TransferTask.message(failure));
                    return;
                }
                showMessage(getString(R.string.snackbar_one_to, name,
                        getString(R.string.verb_uploaded), locationOf(targetFs, targetDir)));
                refresh();
            }
        };
        startTask(task);
    }

    /** API 19 has no ContentResolver.openInputStream(Uri, CancellationSignal); the plain
     *  overload is present from API 1 and is all this build needs. */
    @SuppressWarnings("deprecation")
    private InputStream openInput(Uri uri) throws java.io.FileNotFoundException {
        return getContentResolver().openInputStream(uri);
    }

    private long querySize(Uri uri) {
        android.database.Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index);
                }
            }
        } catch (Exception ignored) {
            // size stays unknown, the upload then streams chunked
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return -1L;
    }

    private String queryDisplayName(Uri uri) {
        android.database.Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    return cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
            // fall back to the last path segment
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        String path = uri.getLastPathSegment();
        if (path == null) {
            return null;
        }
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    // -------------------------------------------------------- location pickers

    private void showPathDialog() {
        if (currentFs == null) {
            return;
        }
        final EditText input = new EditText(this);
        input.setText(currentPath);
        input.setSelection(currentPath.length());
        AppDialogs.builder(this)
                .setTitle(R.string.title_go_to_path)
                .setView(input)
                .setPositiveButton(R.string.action_go, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String path = JvmNames.normalize(input.getText().toString().trim());
                        switchTo(currentFs, path, true);
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    // ---------------------------------------------------------------- options

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        return true;
    }

    /**
     * Opens the menu as a list dialog.
     *
     * <p>The browser hides the framework action bar so it can draw the Cx-style header, which
     * leaves the ⋮ button as the only way in. A dropdown would be a small target on a slow panel,
     * and a list dialog also lets a submenu be folded into one flat list. The entries still come
     * from the same menu resource as the hardware menu key uses, so the two cannot drift apart.</p>
     */
    private void showMenuDialog() {
        // The popup is a way to obtain a Menu instance without an action bar; it is never shown.
        PopupMenu holder = new PopupMenu(this, findViewById(R.id.btn_more));
        Menu menu = holder.getMenu();
        onCreateOptionsMenu(menu);
        onPrepareOptionsMenu(menu);
        if (atHome) {
            // These need an open folder as their target.
            hideMenuItem(menu, R.id.menu_new_folder);
            hideMenuItem(menu, R.id.menu_new_file);
            hideMenuItem(menu, R.id.menu_upload);
            hideMenuItem(menu, R.id.menu_paste);
            hideMenuItem(menu, R.id.menu_select_all);
            hideMenuItem(menu, R.id.menu_sort);
            hideMenuItem(menu, R.id.menu_hidden);
            hideMenuItem(menu, R.id.menu_view);
            hideMenuItem(menu, R.id.menu_go_to_path);
        }
        final List<MenuItem> items = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        flattenMenu(menu, null, items, labels);
        if (items.isEmpty()) {
            return;
        }
        AppDialogs.builder(this)
                .setTitle(R.string.action_more)
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        onOptionsItemSelected(items.get(which));
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private static void hideMenuItem(Menu menu, int id) {
        MenuItem item = menu.findItem(id);
        if (item != null) {
            item.setVisible(false);
        }
    }

    /** Flattens submenus into "Parent: Child" so everything fits one dialog. */
    private static void flattenMenu(Menu menu, String prefix, List<MenuItem> items, List<String> labels) {
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            if (!item.isVisible() || !item.isEnabled()) {
                continue;
            }
            if (item.hasSubMenu()) {
                flattenMenu(item.getSubMenu(), item.getTitle().toString(), items, labels);
            } else {
                items.add(item);
                labels.add(prefix == null
                        ? item.getTitle().toString()
                        : prefix + ": " + item.getTitle());
            }
        }
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem paste = menu.findItem(R.id.menu_paste);
        if (paste != null) {
            paste.setEnabled(clipboardFs != null && !clipboard.isEmpty());
            paste.setTitle(clipboardCut ? R.string.action_move_here : R.string.action_paste);
        }
        MenuItem upload = menu.findItem(R.id.menu_upload);
        if (upload != null) {
            upload.setVisible(currentFs == null || !currentFs.isRemote());
        }
        for (int id : new int[]{R.id.menu_new_folder, R.id.menu_new_file}) {
            MenuItem create = menu.findItem(id);
            if (create != null) {
                create.setVisible(!(currentFs instanceof ReadOnlyFileSystem));
            }
        }
        if (paste != null) {
            paste.setVisible(!(currentFs instanceof ReadOnlyFileSystem));
        }
        MenuItem hidden = menu.findItem(R.id.menu_hidden);
        if (hidden != null) {
            hidden.setTitle(store.showHidden() ? R.string.hide_hidden : R.string.show_hidden);
        }
        MenuItem order = menu.findItem(R.id.menu_sort_order);
        if (order != null) {
            order.setTitle(store.sortAscending() ? R.string.sort_descending : R.string.sort_ascending);
        }
        MenuItem view = menu.findItem(R.id.menu_view);
        if (view != null) {
            // The entry offers the shape that is not showing, which is how the header button reads
            // as well: one control, one meaning.
            view.setTitle(gridMode ? R.string.action_view_list : R.string.action_view_grid);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            navigateUp();
            return true;
        }
        if (id == R.id.menu_refresh) {
            refresh();
            return true;
        }
        if (id == R.id.menu_refresh_screen) {
            EinkRefresh.flash(this);
            return true;
        }
        if (id == R.id.menu_view) {
            setGridMode(!gridMode);
            return true;
        }
        if (id == R.id.menu_go_to_path) {
            showPathDialog();
            return true;
        }
        if (id == R.id.menu_new_folder) {
            promptNewFolder();
            return true;
        }
        if (id == R.id.menu_new_file) {
            promptNewFile();
            return true;
        }
        if (id == R.id.menu_upload) {
            pickFilesToUpload();
            return true;
        }
        if (id == R.id.menu_paste) {
            paste();
            return true;
        }
        if (id == R.id.menu_select_all) {
            adapter.selectAll(true);
            updateSelectionBar();
            return true;
        }
        if (id == R.id.menu_add_server) {
            startActivity(new Intent(this, ConnectActivity.class));
            return true;
        }
        if (id == R.id.menu_manage_servers) {
            startActivity(new Intent(this, ServersActivity.class));
            return true;
        }
        if (id == R.id.menu_export_connections) {
            exportConnections();
            return true;
        }
        if (id == R.id.menu_import_connections) {
            importConnections();
            return true;
        }
        if (id == R.id.menu_sort_name) {
            setSort("name");
            return true;
        }
        if (id == R.id.menu_sort_size) {
            setSort("size");
            return true;
        }
        if (id == R.id.menu_sort_date) {
            setSort("date");
            return true;
        }
        if (id == R.id.menu_sort_type) {
            setSort("type");
            return true;
        }
        if (id == R.id.menu_sort_order) {
            store.setSortAscending(!store.sortAscending());
            adapter.setSort(store.sortMode(), store.sortAscending());
            refresh();
            return true;
        }
        if (id == R.id.menu_hidden) {
            store.setShowHidden(!store.showHidden());
            refresh();
            return true;
        }
        if (id == R.id.menu_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        if (id == R.id.menu_about) {
            showAbout();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /**
     * The credit and the version.
     *
     * <p>The number is read from the package rather than written into a string, so a build with a
     * new version name cannot leave this screen claiming the old one.</p>
     */
    private void showAbout() {
        String message = getString(R.string.about_heading,
                getString(R.string.app_name), versionName())
                + "\n" + getString(R.string.about_credit)
                + "\n\n" + getString(R.string.about_text);
        AppDialogs.builder(this)
                .setTitle(R.string.title_about)
                .setMessage(message)
                .setPositiveButton(R.string.action_confirm, null)
                .show();
    }

    private String versionName() {
        try {
            android.content.pm.PackageInfo info =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            if (info != null && info.versionName != null && !info.versionName.isEmpty()) {
                return info.versionName;
            }
        } catch (Exception e) {
            // A version name this build cannot read is not worth failing the About screen over.
            android.util.Log.w("Inkfiles", "cannot read the version name", e);
        }
        return "1.0";
    }

    // ------------------------------------------- exporting and importing connections

    /**
     * Writes every saved connection to one text file.
     *
     * <p>It goes to the Download folder so the app's own browser can reach it, which also means a
     * copy can be handed to the import again, or edited first. The file carries the passwords, so
     * the header says so.</p>
     */
    private void exportConnections() {
        final List<ServerConfig> servers = store.load();
        if (servers.isEmpty()) {
            showMessage(getString(R.string.connections_none));
            return;
        }
        final File target = new File(StorageUtil.downloadDir(this), CONNECTIONS_FILE);
        runSimple(getString(R.string.connections_exporting), new TaskBody() {
            @Override
            public String run() throws Exception {
                writeText(target, ConnectionFile.write(servers));
                return getString(R.string.connections_exported, servers.size(),
                        target.getAbsolutePath());
            }
        });
    }

    /**
     * Offers the file the export writes, and otherwise asks for one.
     *
     * <p>The same format goes in and out, so the usual case is a round trip through the file in
     * the Download folder and needs no picker at all - which matters, because a KitKat reader may
     * have no file chooser on it.</p>
     */
    private void importConnections() {
        final File exported = new File(StorageUtil.downloadDir(this), CONNECTIONS_FILE);
        if (!exported.isFile()) {
            pickConnectionsFile();
            return;
        }
        AppDialogs.builder(this)
                .setTitle(R.string.connections_import_title)
                .setItems(new String[]{
                        getString(R.string.connections_import_default, exported.getAbsolutePath()),
                        getString(R.string.connections_import_pick)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    importFrom(new TextSource() {
                                        @Override
                                        public String read() throws IOException {
                                            return readText(exported);
                                        }
                                    }, exported.getName());
                                } else {
                                    pickConnectionsFile();
                                }
                            }
                        })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void pickConnectionsFile() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(
                    Intent.createChooser(intent, getString(R.string.connections_import_title)),
                    REQUEST_IMPORT_FILE);
        } catch (Exception e) {
            showError(getString(R.string.connections_no_picker));
        }
    }

    /** Where the text of an import comes from: a file in the Download folder, or a picked one. */
    private interface TextSource {
        String read() throws IOException;
    }

    private void importFrom(final TextSource source, final String label) {
        startProgress(getString(R.string.connections_importing), label);
        final BackgroundTask<Void, String> task = new BackgroundTask<Void, String>(this) {
            private ConnectionFile.Parsed parsed;

            @Override
            protected String run(Void param) throws Exception {
                parsed = ConnectionFile.read(source.read());
                if (!parsed.hasServers()) {
                    return null;
                }
                return mergeConnections(parsed);
            }

            @Override
            protected void done(String result, Exception failure) {
                dismissProgress();
                if (failure != null) {
                    showError(getString(R.string.connections_import_failed) + ": "
                            + TransferTask.message(failure));
                    return;
                }
                if (result == null) {
                    showMessage(getString(R.string.connections_import_empty));
                    return;
                }
                showMessage(result);
                refreshHome();
                if (parsed != null && !parsed.problems.isEmpty()) {
                    showImportProblems(parsed.problems);
                }
            }
        };
        startTask(task);
    }

    /**
     * Adds what is new and updates what is already there, matched by address: importing an edited
     * copy of an export is then a restore rather than a second set of the same servers.
     */
    private String mergeConnections(ConnectionFile.Parsed parsed) {
        List<ServerConfig> existing = store.load();
        int added = 0;
        int updated = 0;
        for (ServerConfig incoming : parsed.servers) {
            ServerConfig match = null;
            for (ServerConfig candidate : existing) {
                String candidateReference = candidate.reference();
                if (candidateReference != null && !candidateReference.isEmpty()
                        && candidateReference.equals(incoming.reference())) {
                    match = candidate;
                    break;
                }
            }
            if (match == null) {
                existing.add(incoming);
                added++;
            } else {
                incoming.id = match.id;
                existing.set(existing.indexOf(match), incoming);
                updated++;
            }
        }
        store.save(existing);
        StringBuilder sb = new StringBuilder(getString(R.string.connections_imported, added));
        if (updated > 0) {
            sb.append(getString(R.string.connections_import_updated, updated));
        }
        if (parsed.skipped > 0) {
            sb.append(getString(R.string.connections_import_skipped, parsed.skipped));
        }
        return sb.toString();
    }

    /** The lines that did not parse, so a hand-written file can be corrected. */
    private void showImportProblems(List<String> problems) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String problem : problems) {
            if (shown++ >= 6) {
                sb.append("...\n");
                break;
            }
            sb.append("- ").append(problem).append('\n');
        }
        AppDialogs.builder(this)
                .setTitle(R.string.connections_import_problems)
                .setMessage(sb.toString())
                .setPositiveButton(R.string.action_confirm, null)
                .show();
    }

    private static void writeText(File target, String text) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent.getAbsolutePath());
        }
        OutputStream out = new FileOutputStream(target);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    private String readText(File file) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            return readAllText(in);
        } finally {
            in.close();
        }
    }

    private String readUri(Uri uri) throws IOException {
        InputStream in = openInput(uri);
        if (in == null) {
            throw new IOException("Cannot read the selected file");
        }
        try {
            return readAllText(in);
        } finally {
            in.close();
        }
    }

    private String readAllText(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
            if (buffer.size() > CONNECTIONS_MAX_BYTES) {
                throw new IOException(getString(R.string.connections_too_large));
            }
        }
        return new String(buffer.toByteArray(), "UTF-8");
    }

    private void setSort(String mode) {
        if (mode.equals(store.sortMode())) {
            store.setSortAscending(!store.sortAscending());
        }
        store.setSortMode(mode);
        adapter.setSort(store.sortMode(), store.sortAscending());
        refresh();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // While a transfer owns the screen, Back is the cancel button: leaving the page up
            // with no way out of it would be worse than letting the transfer finish.
            if (transferPanel.getVisibility() == View.VISIBLE) {
                cancelled = true;
                return true;
            }
            if (snackbar.getVisibility() == View.VISIBLE) {
                snackbar.setVisibility(View.GONE);
                return true;
            }
            if (adapter.isSelectionMode()) {
                clearSelection();
                return true;
            }
            if (!atHome) {
                // Walks up one folder, and leaves the whole location at its top level. Back on
                // the location list still means "leave the app", so that stays with the framework.
                navigateUp();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A *new* server address means the connect screen just saved one, so open it. The address
        // that was already there at start-up is not re-opened: that is what the home screen is for.
        String lastServer = store.lastServerUrl();
        if (!TextUtils.isEmpty(lastServer) && !lastServer.equals(knownServerUrl)) {
            knownServerUrl = lastServer;
            for (ServerConfig candidate : store.load()) {
                if (lastServer.equals(candidate.reference())) {
                    openServer(candidate, false);
                    return;
                }
            }
        }
        if (listNeedsRefresh) {
            listNeedsRefresh = false;
            refresh();
        }
        if (atHome) {
            refreshHome();
        }
    }

    private boolean listNeedsRefresh;

    public void markDirty() {
        listNeedsRefresh = true;
    }

    // -------------------------------------------------------------- utilities

    private interface TaskBody {
        String run() throws Exception;
    }

    /** Runs a short blocking operation with a spinner and reports the outcome. */
    private void runSimple(String title, final TaskBody body) {
        startProgress(title, null);
        final BackgroundTask<Void, String> task = new BackgroundTask<Void, String>(this) {
            @Override
            protected String run(Void param) throws Exception {
                return body.run();
            }

            @Override
            protected void done(String result, Exception failure) {
                dismissProgress();
                adapter.clearSelection();
                updateSelectionBar();
                if (failure != null) {
                    showError(title + " failed: " + TransferTask.message(failure));
                    return;
                }
                if (result != null) {
                    showMessage(result);
                }
                refresh();
            }
        };
        startTask(task);
    }

    /**
     * The line shown after a transfer, in the shape Cx uses: the name, what happened to it, and
     * where it ended up. When something went wrong the list of what failed is more useful than
     * one line, so a dialog carries that instead.
     */
    private void reportResult(int verbRes, TransferTask.Result result, List<Entry> items,
                              FileSystem targetFs, String targetDir) {
        String verb = getString(verbRes);
        String line;
        boolean hasTarget = targetFs != null && targetDir != null;
        if (items.size() == 1) {
            line = hasTarget
                    ? getString(R.string.snackbar_one_to, items.get(0).name, verb,
                            locationOf(targetFs, targetDir))
                    : getString(R.string.snackbar_one, items.get(0).name, verb);
        } else {
            line = hasTarget
                    ? getString(R.string.snackbar_many_to, items.size(), verb,
                            locationOf(targetFs, targetDir))
                    : getString(R.string.snackbar_many, items.size(), verb);
        }
        if (result.failed > 0) {
            line = line + getString(R.string.snackbar_failed, result.failed);
        }
        if (result.errors.isEmpty()) {
            showMessage(line);
            return;
        }
        StringBuilder detail = new StringBuilder(line).append('\n');
        int shown = 0;
        for (String error : result.errors) {
            if (shown++ >= 5) {
                detail.append("...\n");
                break;
            }
            detail.append("- ").append(error).append('\n');
        }
        showMessage(line);
        AppDialogs.builder(this)
                .setTitle(verb)
                .setMessage(detail.toString())
                .setPositiveButton(R.string.action_confirm, null)
                .show();
    }

    private void startTask(BackgroundTask<?, ?> task) {
        runningTask = task;
        task.execute();
    }

    /**
     * A spinner for the short operations - renaming, creating a folder. Anything that moves bytes
     * uses the transfer page instead, which has room for the two paths and the clocks.
     */
    private void startProgress(String title, String message) {
        cancelled = false;
        progressDialog = new ProgressDialog(this);
        progressDialog.setTitle(title);
        if (message != null) {
            progressDialog.setMessage(message);
        }
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setMax(100);
        progressDialog.setIndeterminate(true);
        progressDialog.setCancelable(true);
        progressDialog.setButton(DialogInterface.BUTTON_NEGATIVE, getString(R.string.action_cancel),
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        cancelled = true;
                    }
                });
        progressDialog.show();
    }

    private void showProgress(String title, String message) {
        startProgress(title, message);
    }

    /** Treats a published progress value as an int, whatever boxed type it arrived in. */
    private static int valueAt(Object[] values, int index, int fallback) {
        if (values == null || index >= values.length || !(values[index] instanceof Number)) {
            return fallback;
        }
        return ((Number) values[index]).intValue();
    }

    /** The same, for a byte count, which arrives as a Long and must not be truncated. */
    private static long longAt(Object[] values, int index) {
        if (values == null || index >= values.length || !(values[index] instanceof Number)) {
            return -1L;
        }
        return ((Number) values[index]).longValue();
    }

    /**
     * Shows a transfer's percentage and current item.
     *
     * <p>The first real percentage also turns the dialog determinate: it starts as a spinner
     * because a folder's total size is not known until its listing has been walked, and a
     * spinner that quietly stays at 0 % is worse than no progress bar at all.</p>
     */
    private void dismissProgress() {
        if (progressDialog != null) {
            try {
                progressDialog.dismiss();
            } catch (Exception ignored) {
                // the activity may already be finishing
            }
            progressDialog = null;
        }
    }

    private void showError(String message) {
        if (isFinishing()) {
            return;
        }
        AppDialogs.builder(this)
                .setTitle(R.string.title_problem)
                .setMessage(message)
                .setPositiveButton(R.string.action_confirm, null)
                .show();
    }

    /**
     * The short result bar, Cx's snackbar: a line of text on ink at the bottom of the screen with
     * a close mark. It replaces a toast because a toast on this panel sits where the system puts
     * it, unreadable against whatever is behind it, and cannot be dismissed on purpose.
     */
    private void showMessage(String message) {
        if (isFinishing() || message == null || message.length() == 0) {
            return;
        }
        snackbarText.setText(message);
        snackbar.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideSnackbar);
        handler.postDelayed(hideSnackbar, SNACKBAR_MS);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(hideSnackbar);
        handler.removeCallbacks(showLoadingHint);
        dismissProgress();
        // Nothing outlives the browser, so every connection it still holds is closed here: an SMB
        // context left behind keeps its transport threads and idle timer running.
        List<FileSystem> held = new ArrayList<>(backStackFs);
        held.add(currentFs);
        held.add(clipboardFs);
        for (FileSystem fs : held) {
            if (fs != null) {
                fs.close();
            }
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STORAGE) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                showError("Storage access is required to browse files. You can still use WebDAV servers.");
            }
            refresh();
        }
    }
}
