package com.dsh.inkfiles.android;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import com.dsh.inkfiles.R;
import com.dsh.inkfiles.data.ServerConfig;
import com.dsh.inkfiles.fs.FileSystem;

import java.util.ArrayList;
import java.util.List;

/**
 * The list the browser opens on: one row per local volume and per saved server, under a heading
 * for each group, with a final row that adds another server.
 *
 * <p>Cx File Explorer splits this across LOCAL and NETWORK tabs. One list with two headings says
 * the same thing in one screen, which on a 1404 x 1872 panel means no tab bar, no second tap and
 * no hidden half. A tap opens a row; nothing here is selectable, so the rows carry no
 * checkbox.</p>
 */
public class HomeAdapter extends BaseAdapter {

    private static final int TYPE_SECTION = 0;
    private static final int TYPE_ROW = 1;

    /** One row. A section carries only a title; a row carries a destination or the add action. */
    public static final class Item {
        public final String title;
        public final String subtitle;
        public final int icon;
        public final FileSystem fs;
        public final ServerConfig server;
        public final boolean add;
        public final boolean section;

        private Item(String title, String subtitle, int icon, FileSystem fs,
                     ServerConfig server, boolean add, boolean section) {
            this.title = title;
            this.subtitle = subtitle;
            this.icon = icon;
            this.fs = fs;
            this.server = server;
            this.add = add;
            this.section = section;
        }

        public static Item section(String title) {
            return new Item(title, null, 0, null, null, false, true);
        }

        public static Item volume(String title, String subtitle, int icon, FileSystem fs) {
            return new Item(title, subtitle, icon, fs, null, false, false);
        }

        public static Item server(String title, String subtitle, ServerConfig server) {
            return new Item(title, subtitle, R.drawable.ic_server, null, server, false, false);
        }

        public static Item add(String title, String subtitle) {
            return new Item(title, subtitle, R.drawable.ic_plus, null, null, true, false);
        }
    }

    private final Context context;
    private final List<Item> items = new ArrayList<>();

    public HomeAdapter(Context context) {
        this.context = context;
    }

    public void setItems(List<Item> rows) {
        items.clear();
        items.addAll(rows);
        notifyDataSetChanged();
    }

    public Item itemAt(int position) {
        return items.get(position);
    }

    public int getCount() {
        return items.size();
    }

    public Object getItem(int position) {
        return items.get(position);
    }

    public long getItemId(int position) {
        return position;
    }

    /** Section headings are labels, not destinations: a tap on one must do nothing. */
    public boolean isSection(int position) {
        return position >= 0 && position < items.size() && items.get(position).section;
    }

    @Override
    public int getViewTypeCount() {
        return 2;
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position).section ? TYPE_SECTION : TYPE_ROW;
    }

    @Override
    public boolean areAllItemsEnabled() {
        return false;
    }

    @Override
    public boolean isEnabled(int position) {
        return !isSection(position);
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Item item = items.get(position);
        if (item.section) {
            TextView label = convertView instanceof TextView
                    ? (TextView) convertView
                    : (TextView) LayoutInflater.from(context).inflate(R.layout.row_section, parent, false);
            label.setText(item.title);
            return label;
        }
        View view = convertView;
        if (view == null || view instanceof TextView) {
            view = LayoutInflater.from(context).inflate(R.layout.row_home, parent, false);
        }
        ((ImageView) view.findViewById(R.id.home_icon)).setImageResource(item.icon);
        ((TextView) view.findViewById(R.id.home_title)).setText(item.title);
        TextView subtitle = (TextView) view.findViewById(R.id.home_subtitle);
        if (item.subtitle == null || item.subtitle.length() == 0) {
            subtitle.setVisibility(View.GONE);
        } else {
            subtitle.setVisibility(View.VISIBLE);
            subtitle.setText(item.subtitle);
        }
        return view;
    }
}
