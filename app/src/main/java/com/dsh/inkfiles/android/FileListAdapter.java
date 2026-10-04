package com.dsh.inkfiles.android;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.dsh.inkfiles.R;
import com.dsh.inkfiles.core.Format;
import com.dsh.inkfiles.core.MimeUtil;
import com.dsh.inkfiles.fs.Entry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Renders one folder listing in either of the two shapes Cx File Explorer offers: a list of rows
 * with a size under each name, or a grid of cells.
 *
 * <p>Both shapes carry a checkbox on every entry. Tapping the box starts or extends a selection;
 * tapping anywhere else opens the entry, and a long press selects it as well. The adapter owns the
 * selection, so a screen rotation or a re-listing cannot leave the action bar describing entries
 * that are no longer on screen.</p>
 */
public class FileListAdapter extends BaseAdapter {

    /** Told when the user taps the checkbox of a row, which the list views do not report. */
    public interface CheckListener {
        void onCheckTapped(int position);
    }

    private final Context context;
    private final List<Entry> entries = new ArrayList<>();
    private final List<Entry> selected = new ArrayList<>();
    private boolean selectionMode;
    private boolean gridMode;
    private String sortMode = "name";
    private boolean ascending = true;
    private CheckListener checkListener;

    public FileListAdapter(Context context) {
        this.context = context;
    }

    public void setCheckListener(CheckListener listener) {
        this.checkListener = listener;
    }

    public void setGridMode(boolean grid) {
        if (gridMode == grid) {
            return;
        }
        gridMode = grid;
        notifyDataSetChanged();
    }

    public boolean isGridMode() {
        return gridMode;
    }

    public void setEntries(List<Entry> items) {
        // A re-listing must not silently drop what was selected: entries that are still there keep
        // their tick, and the ones that are gone stop being selected.
        List<Entry> stillThere = new ArrayList<>();
        for (Entry kept : selected) {
            for (Entry candidate : items) {
                if (candidate.path.equals(kept.path)) {
                    stillThere.add(candidate);
                    break;
                }
            }
        }
        selected.clear();
        selected.addAll(stillThere);
        selectionMode = !selected.isEmpty();

        entries.clear();
        entries.addAll(items);
        sort();
        notifyDataSetChanged();
    }

    public void setSort(String mode, boolean asc) {
        this.sortMode = mode == null ? "name" : mode;
        this.ascending = asc;
        sort();
        notifyDataSetChanged();
    }

    public List<Entry> getEntries() {
        return entries;
    }

    public int getCount() {
        return entries.size();
    }

    public Object getItem(int position) {
        return entries.get(position);
    }

    public long getItemId(int position) {
        return position;
    }

    public Entry entryAt(int position) {
        return entries.get(position);
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public List<Entry> getSelected() {
        return selected;
    }

    public int getSelectedCount() {
        return selected.size();
    }

    public void setSelectionMode(boolean enabled) {
        if (selectionMode == enabled) {
            return;
        }
        selectionMode = enabled;
        if (!enabled) {
            selected.clear();
        }
        notifyDataSetChanged();
    }

    /** @return true when the entry ended up selected */
    public boolean toggleSelection(int position) {
        if (position < 0 || position >= entries.size()) {
            return false;
        }
        Entry entry = entries.get(position);
        int at = indexOfSelected(entry);
        boolean nowSelected;
        if (at >= 0) {
            selected.remove(at);
            nowSelected = false;
        } else {
            selected.add(entry);
            nowSelected = true;
        }
        selectionMode = !selected.isEmpty();
        notifyDataSetChanged();
        return nowSelected;
    }

    public void selectAll(boolean select) {
        selected.clear();
        if (select) {
            selected.addAll(entries);
        }
        selectionMode = !selected.isEmpty();
        notifyDataSetChanged();
    }

    public void clearSelection() {
        selected.clear();
        selectionMode = false;
        notifyDataSetChanged();
    }

    private int indexOfSelected(Entry entry) {
        for (int i = 0; i < selected.size(); i++) {
            if (selected.get(i).path.equals(entry.path)) {
                return i;
            }
        }
        return -1;
    }

    private void sort() {
        final boolean asc = ascending;
        final String mode = sortMode;
        Collections.sort(entries, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                if (a.directory != b.directory) {
                    return a.directory ? -1 : 1; // folders always first
                }
                int result;
                if ("size".equals(mode)) {
                    result = Long.valueOf(a.size).compareTo(b.size);
                } else if ("date".equals(mode)) {
                    result = Long.valueOf(a.lastModified).compareTo(b.lastModified);
                } else if ("type".equals(mode)) {
                    result = typeOf(a).compareTo(typeOf(b));
                } else {
                    result = a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
                }
                if (result == 0) {
                    result = a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
                }
                return asc ? result : -result;
            }
        });
    }

    private static String typeOf(Entry entry) {
        return entry.directory ? "" : MimeUtil.extensionOf(entry.name);
    }

    @Override
    public int getViewTypeCount() {
        return 2;
    }

    @Override
    public int getItemViewType(int position) {
        return gridMode ? 1 : 0;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View view = convertView;
        // The same adapter instance feeds both the list and the grid, and their recycled views are
        // not interchangeable, so a view from the other shape is thrown away rather than reused.
        if (view != null && isGrid(view) != gridMode) {
            view = null;
        }
        if (view == null) {
            view = LayoutInflater.from(context).inflate(
                    gridMode ? R.layout.grid_item : R.layout.row_entry, parent, false);
            view.setTag(gridMode ? new Holder(view, true) : new Holder(view, false));
        }
        Holder holder = (Holder) view.getTag();
        final int index = position;
        Entry entry = entries.get(position);
        final boolean isSelected = selectionMode && indexOfSelected(entry) >= 0;

        holder.name.setText(entry.name);
        holder.icon.setImageResource(iconFor(entry));
        holder.subtitle.setText(subtitleFor(entry));
        holder.subtitle.setVisibility(holder.subtitle.getText().length() == 0 ? View.GONE : View.VISIBLE);
        holder.check.setImageResource(isSelected ? R.drawable.ic_check_on : R.drawable.ic_check_off);
        view.setBackgroundResource(isSelected
                ? R.drawable.row_background_selected : R.drawable.row_background);
        if (holder.accent != null) {
            holder.accent.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        }
        holder.checkBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (checkListener != null) {
                    checkListener.onCheckTapped(index);
                }
            }
        });
        return view;
    }

    private static boolean isGrid(View view) {
        return view.getTag() instanceof Holder && ((Holder) view.getTag()).grid;
    }

    /**
     * The line under the name, the way Cx writes it: how big a file is, and when a folder was
     * touched. A WebDAV collection does not report how many children it has, so a count is not
     * offered rather than guessed.
     */
    private String subtitleFor(Entry entry) {
        if (entry.directory) {
            return entry.lastModified > 0 ? Format.date(entry.lastModified)
                    : context.getString(R.string.row_folder);
        }
        if (entry.size >= 0) {
            return Format.bytes(entry.size);
        }
        return entry.lastModified > 0 ? Format.date(entry.lastModified) : "";
    }

    private int iconFor(Entry entry) {
        if (entry.directory) {
            return R.drawable.ic_folder;
        }
        String mime = entry.mimeType != null ? entry.mimeType : MimeUtil.forName(entry.name);
        if (mime.startsWith("image/")) {
            return R.drawable.ic_image;
        }
        if (mime.startsWith("audio/")) {
            return R.drawable.ic_audio;
        }
        if (mime.startsWith("video/")) {
            return R.drawable.ic_video;
        }
        if (mime.contains("zip") || mime.contains("rar") || mime.contains("tar")
                || mime.contains("gzip") || mime.contains("7z") || mime.contains("bzip")) {
            return R.drawable.ic_archive;
        }
        if (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")) {
            return R.drawable.ic_text;
        }
        if (mime.contains("pdf") || mime.contains("word") || mime.contains("document")
                || mime.contains("sheet") || mime.contains("presentation")) {
            return R.drawable.ic_document;
        }
        if (mime.startsWith("application/vnd.android")) {
            return R.drawable.ic_apk;
        }
        return R.drawable.ic_file;
    }

    private static final class Holder {
        final ImageView icon;
        final TextView name;
        final TextView subtitle;
        final ImageView check;
        final FrameLayout checkBox;
        final View accent;
        final boolean grid;

        Holder(View view, boolean grid) {
            this.grid = grid;
            if (grid) {
                icon = (ImageView) view.findViewById(R.id.grid_icon);
                name = (TextView) view.findViewById(R.id.grid_name);
                subtitle = (TextView) view.findViewById(R.id.grid_subtitle);
                check = (ImageView) view.findViewById(R.id.grid_check);
                checkBox = (FrameLayout) view.findViewById(R.id.grid_check_box);
                accent = null;
            } else {
                icon = (ImageView) view.findViewById(R.id.row_icon);
                name = (TextView) view.findViewById(R.id.row_name);
                subtitle = (TextView) view.findViewById(R.id.row_subtitle);
                check = (ImageView) view.findViewById(R.id.row_check);
                checkBox = (FrameLayout) view.findViewById(R.id.row_check_box);
                accent = view.findViewById(R.id.row_accent);
            }
        }
    }
}
