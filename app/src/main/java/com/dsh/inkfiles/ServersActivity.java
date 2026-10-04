package com.dsh.inkfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import com.dsh.inkfiles.data.ServerConfig;
import com.dsh.inkfiles.data.ServerStore;

import java.util.ArrayList;
import java.util.List;
import com.dsh.inkfiles.android.AppDialogs;

/** Lists, opens, edits and deletes the saved WebDAV connections. */
public class ServersActivity extends Activity {

    private ServerStore store;
    private ListView list;
    private TextView empty;
    private final List<ServerConfig> servers = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_servers);
        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
            getActionBar().setTitle(R.string.title_manage_servers);
        }
        store = new ServerStore(this);
        list = (ListView) findViewById(R.id.server_list);
        empty = (TextView) findViewById(R.id.server_empty);
        list.setEmptyView(empty);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                open(servers.get(position));
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                showActions(servers.get(position));
                return true;
            }
        });
        ((Button) findViewById(R.id.btn_add_server)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ServersActivity.this, ConnectActivity.class));
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        servers.clear();
        servers.addAll(store.load());
        final List<String> titles = new ArrayList<>();
        final List<String> subtitles = new ArrayList<>();
        for (ServerConfig config : servers) {
            String host = config.serverName();
            titles.add(config.displayName());
            subtitles.add((host == null || host.isEmpty() ? config.reference() : host)
                    + (config.anonymous ? "  -  anonymous" : "  -  " + config.username));
        }
        list.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_2,
                android.R.id.text1, titles) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                TextView first = (TextView) view.findViewById(android.R.id.text1);
                TextView second = (TextView) view.findViewById(android.R.id.text2);
                first.setText(titles.get(position));
                second.setText(position < subtitles.size() ? subtitles.get(position) : "");
                return view;
            }
        });
        empty.setText(R.string.servers_empty);
    }

    private void open(final ServerConfig config) {
        store.setLastServerUrl(config.reference());
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        finish();
    }

    private void showActions(final ServerConfig config) {
        String[] actions = {getString(R.string.action_open), getString(R.string.action_edit),
                getString(R.string.action_delete)};
        AppDialogs.builder(this)
                .setTitle(config.displayName())
                .setItems(actions, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            open(config);
                        } else if (which == 1) {
                            Intent intent = new Intent(ServersActivity.this, ConnectActivity.class);
                            intent.putExtra(ConnectActivity.EXTRA_SERVER_ID, config.id);
                            startActivity(intent);
                        } else {
                            confirmDelete(config);
                        }
                    }
                })
                .show();
    }

    private void confirmDelete(final ServerConfig config) {
        AppDialogs.builder(this)
                .setTitle(R.string.action_delete)
                .setMessage(getString(R.string.message_delete_server, config.displayName()))
                .setPositiveButton(R.string.action_delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        store.delete(config.id);
                        reload();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, 1, 0, R.string.title_add_server);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == 1) {
            startActivity(new Intent(this, ConnectActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
