package com.dsh.inkfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.TextView;
import android.widget.Toast;

import com.dsh.inkfiles.android.AppDialogs;
import com.dsh.inkfiles.android.EinkRefresh;
import com.dsh.inkfiles.android.StorageUtil;
import com.dsh.inkfiles.core.Format;
import com.dsh.inkfiles.data.ServerStore;
import com.dsh.inkfiles.fs.FileSystem;

import java.io.File;

/** Preferences plus a plain-language about section for this build. */
public class SettingsActivity extends Activity {

    private ServerStore store;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
            getActionBar().setTitle(R.string.title_settings);
        }
        store = new ServerStore(this);

        final CheckBox hidden = (CheckBox) findViewById(R.id.setting_hidden);
        hidden.setChecked(store.showHidden());
        hidden.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                store.setShowHidden(isChecked);
            }
        });

        final CheckBox trustAll = (CheckBox) findViewById(R.id.setting_trust_all);
        trustAll.setChecked(store.trustAllCertificates());
        trustAll.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                store.setTrustAllCertificates(isChecked);
            }
        });

        final CheckBox descending = (CheckBox) findViewById(R.id.setting_descending);
        descending.setChecked(!store.sortAscending());
        descending.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                store.setSortAscending(!isChecked);
            }
        });

        final CheckBox flash = (CheckBox) findViewById(R.id.setting_eink_flash);
        flash.setChecked(store.einkFlash());
        flash.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                store.setEinkFlash(isChecked);
            }
        });
        ((TextView) findViewById(R.id.setting_eink_panel))
                .setText(getString(R.string.setting_eink_panel, EinkRefresh.describePanel()));

        ((Button) findViewById(R.id.btn_clear_cache)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearCache();
            }
        });

        StringBuilder storage = new StringBuilder();
        for (FileSystem fs : StorageUtil.localVolumes(this)) {
            File root = ((com.dsh.inkfiles.fs.LocalFileSystem) fs).getRoot();
            long[] space = StorageUtil.space(root.getAbsolutePath());
            storage.append(fs.getLabel()).append(": ").append(root.getAbsolutePath())
                    .append(" - ").append(Format.bytes(space[0])).append(" free of ")
                    .append(Format.bytes(space[1])).append('\n');
        }
        ((TextView) findViewById(R.id.settings_storage)).setText(storage.toString().trim());

        ((TextView) findViewById(R.id.settings_about)).setText(getString(R.string.about_text));
    }

    private void clearCache() {
        AppDialogs.builder(this)
                .setTitle(R.string.action_clear_cache)
                .setMessage(R.string.message_clear_cache)
                .setPositiveButton(R.string.action_confirm, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        long freed = deleteRecursive(getCacheDir());
                        File viewer = new File(getCacheDir(), "viewer");
                        freed += deleteRecursive(viewer);
                        Toast.makeText(SettingsActivity.this,
                                "Freed " + Format.bytes(freed), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private long deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return 0L;
        }
        long total = 0;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    total += deleteRecursive(child);
                }
            }
        }
        long size = file.length();
        return file.delete() ? total + size : total;
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
