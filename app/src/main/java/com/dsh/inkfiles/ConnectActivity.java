package com.dsh.inkfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.dsh.inkfiles.android.AppDialogs;
import com.dsh.inkfiles.android.BackgroundTask;
import com.dsh.inkfiles.android.FileSystems;
import com.dsh.inkfiles.android.TransferTask;
import com.dsh.inkfiles.data.ServerConfig;
import com.dsh.inkfiles.data.ServerStore;
import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.SslCompat;
import com.dsh.inkfiles.dav.SslCompat.TlsInfo;
import com.dsh.inkfiles.dav.TlsProbe;
import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.SmbFileSystem;

import java.util.List;

/**
 * Add or edit a connection - a WebDAV collection or an SMB share - with a real connection test
 * so the user finds out about typos, wrong credentials and self-signed certificates before
 * saving. Which of the two it is decides which fields the screen shows and how the test is
 * carried out; everything after that is the same screen.
 */
public class ConnectActivity extends Activity {

    public static final String EXTRA_SERVER_ID = "server_id";

    private EditText nameField;
    private EditText urlField;
    private EditText userField;
    private EditText passwordField;
    private EditText hostField;
    private EditText shareField;
    private EditText portField;
    private EditText domainField;
    private EditText dialectField;
    private CheckBox webdavBox;
    private CheckBox smbBox;
    private View groupWebdav;
    private View groupSmb;
    private View groupTls;
    private CheckBox anonymousBox;
    private CheckBox selfSignedBox;
    private CheckBox legacyTlsBox;
    private CheckBox readOnlyBox;
    private CheckBox showPasswordBox;
    private TextView hintView;
    private Button testButton;

    private ServerStore store;
    private ServerConfig existing;
    private ServerConfig tested;
    /** Set by a successful test that needed the legacy TLS handshake. */
    private volatile boolean usedLegacyTls;
    /** Raw-socket probe result for a failed handshake, filled in on the worker thread. */
    private volatile String probeReport;
    /** How the host name gets into the ClientHello on this device, resolved on the worker thread. */
    private volatile String sniReport;
    /** What the SMB test found in the share root, or -1 when it was never listed. */
    private volatile int listedFolders = -1;
    private volatile int listedFiles = -1;
    /** Log tag: the whole report is written here, so it can be copied instead of photographed. */
    private static final String TAG = "Inkfiles";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_connect);
        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
        }
        store = new ServerStore(this);

        nameField = (EditText) findViewById(R.id.field_name);
        urlField = (EditText) findViewById(R.id.field_url);
        userField = (EditText) findViewById(R.id.field_user);
        passwordField = (EditText) findViewById(R.id.field_password);
        hostField = (EditText) findViewById(R.id.field_host);
        shareField = (EditText) findViewById(R.id.field_share);
        portField = (EditText) findViewById(R.id.field_port);
        domainField = (EditText) findViewById(R.id.field_domain);
        dialectField = (EditText) findViewById(R.id.field_dialect);
        webdavBox = (CheckBox) findViewById(R.id.field_type_webdav);
        smbBox = (CheckBox) findViewById(R.id.field_type_smb);
        groupWebdav = findViewById(R.id.group_webdav);
        groupSmb = findViewById(R.id.group_smb);
        groupTls = findViewById(R.id.group_tls);
        anonymousBox = (CheckBox) findViewById(R.id.field_anonymous);
        selfSignedBox = (CheckBox) findViewById(R.id.field_self_signed);
        legacyTlsBox = (CheckBox) findViewById(R.id.field_legacy_tls);
        readOnlyBox = (CheckBox) findViewById(R.id.field_read_only);
        showPasswordBox = (CheckBox) findViewById(R.id.field_show_password);
        hintView = (TextView) findViewById(R.id.connect_hint);
        testButton = (Button) findViewById(R.id.btn_test);

        passwordField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        selfSignedBox.setChecked(store.trustAllCertificates());

        // Hidden by default: revealing a stored password should be a deliberate act, not the
        // state the screen opens in.
        showPasswordBox.setChecked(false);
        showPasswordBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                applyPasswordVisibility(isChecked);
            }
        });
        applyPasswordVisibility(false);

        // Two square boxes, one choice. Clicking either sets both, so the form is never left
        // with neither protocol chosen and there is no platform radio button in sight.
        webdavBox.setChecked(true);
        webdavBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setType(false);
            }
        });
        smbBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setType(true);
            }
        });

        long id = getIntent().getLongExtra(EXTRA_SERVER_ID, -1L);
        if (id > 0) {
            existing = store.find(id);
        }
        if (existing != null) {
            if (getActionBar() != null) {
                getActionBar().setTitle(R.string.title_edit_server);
            }
            nameField.setText(existing.name);
            urlField.setText(existing.url);
            hostField.setText(existing.host);
            shareField.setText(existing.share);
            portField.setText(existing.port > 0 ? String.valueOf(existing.port) : "");
            domainField.setText(existing.domain);
            dialectField.setText(existing.dialect);
            smbBox.setChecked(existing.isSmb());
            webdavBox.setChecked(!existing.isSmb());
            userField.setText(existing.username);
            passwordField.setText(existing.password);
            anonymousBox.setChecked(existing.anonymous);
            selfSignedBox.setChecked(existing.allowSelfSigned || store.trustAllCertificates());
            legacyTlsBox.setChecked(existing.legacyTls);
            readOnlyBox.setChecked(existing.readOnly);
        } else {
            if (getActionBar() != null) {
                getActionBar().setTitle(R.string.title_add_server);
            }
            String last = store.lastServerUrl();
            // Only an address belongs in this row: it is the WebDAV one, and an smb:// reference
            // left over from the last session would be nonsense in it.
            if (last != null && (last.startsWith("http://") || last.startsWith("https://"))) {
                urlField.setText(last);
            }
        }

        anonymousBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean anonymous = anonymousBox.isChecked();
                userField.setEnabled(!anonymous);
                passwordField.setEnabled(!anonymous);
            }
        });
        userField.setEnabled(!anonymousBox.isChecked());
        passwordField.setEnabled(!anonymousBox.isChecked());

        testButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testConnection(true);
            }
        });
        findViewById(R.id.btn_save).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
        findViewById(R.id.btn_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        // Last, so it reflects whichever protocol the connection being edited turned out to be.
        setType(smbBox.isChecked());
    }

    /**
     * The framework puts the checkboxes back after onCreate, but not the visibility of the field
     * groups, so a form recreated with SMB ticked would still show the WebDAV fields. The type
     * is applied again from the restored box.
     */
    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        setType(smbBox.isChecked());
    }

    /**
     * Shows the fields the chosen protocol actually uses.
     *
     * <p>The TLS options belong to WebDAV and the server/share fields to SMB, so leaving the
     * other set on screen would invite someone to fill in a field that is then thrown away.</p>
     */
    private void setType(boolean smb) {
        smbBox.setChecked(smb);
        webdavBox.setChecked(!smb);
        groupWebdav.setVisibility(smb ? View.GONE : View.VISIBLE);
        groupSmb.setVisibility(smb ? View.VISIBLE : View.GONE);
        groupTls.setVisibility(smb ? View.GONE : View.VISIBLE);
        hintView.setText(smb ? R.string.connect_hint_smb : R.string.connect_hint);
    }

    /**
     * Shows or hides the password as typed text.
     *
     * <p>An {@code EditText} does not re-render its contents when the input type changes, so
     * the transformation method is set explicitly as well, and the cursor position is carried
     * over so editing continues where it left off.</p>
     */
    private void applyPasswordVisibility(boolean visible) {
        int selection = passwordField.getSelectionEnd();
        if (visible) {
            passwordField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            passwordField.setTransformationMethod(null);
        } else {
            passwordField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            passwordField.setTransformationMethod(
                    android.text.method.PasswordTransformationMethod.getInstance());
        }
        // Keep the font stable so the text width does not jump while toggling.
        passwordField.setTypeface(android.graphics.Typeface.MONOSPACE);
        if (selection >= 0 && selection <= passwordField.getText().length()) {
            passwordField.setSelection(selection);
        }
    }

    private String normalizedUrl() {
        String url = urlField.getText().toString().trim();
        if (url.isEmpty()) {
            return "";
        }
        return DavClient.requireHttpUrl(url);
    }

    private ServerConfig collect() {
        ServerConfig config = existing != null ? existing.copy() : new ServerConfig();
        boolean smb = smbBox.isChecked();
        config.type = smb ? ServerConfig.TYPE_SMB : ServerConfig.TYPE_WEBDAV;
        config.name = nameField.getText().toString().trim();
        if (smb) {
            // Cleaned of a pasted smb:// or \\ prefix; what is left is checked in validate().
            config.host = SmbFileSystem.cleanHost(hostField.getText().toString());
            config.share = SmbFileSystem.cleanShare(shareField.getText().toString());
            config.port = parsedPort();
            config.domain = domainField.getText().toString().trim();
            config.dialect = dialectField.getText().toString().trim();
            // The other protocol's fields are cleared rather than left behind: copy() carries
            // whatever the connection had before, and a stale URL on an SMB entry is a lie.
            config.url = "";
            config.allowSelfSigned = false;
            config.legacyTls = false;
        } else {
            config.url = normalizedUrl();
            config.allowSelfSigned = selfSignedBox.isChecked();
            config.legacyTls = legacyTlsBox.isChecked();
            config.host = "";
            config.share = "";
            config.port = 0;
            config.domain = "";
            config.dialect = "";
        }
        config.anonymous = anonymousBox.isChecked();
        config.username = userField.getText().toString().trim();
        config.password = passwordField.getText().toString();
        config.readOnly = readOnlyBox.isChecked();
        return config;
    }

    /** The port as typed: 0 means the default, -1 means what was typed is not a port at all. */
    private int parsedPort() {
        String text = portField.getText().toString().trim();
        if (text.isEmpty()) {
            return 0;
        }
        try {
            int port = Integer.parseInt(text);
            return port >= 1 && port <= 65535 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** True when the SMB version field holds something the client can actually ask for. */
    private boolean dialectIsUsable() {
        String wanted = dialectField.getText().toString().trim();
        return wanted.isEmpty() || SmbFileSystem.isKnownDialect(wanted);
    }

    /**
     * Everything both the test button and Save need to be true, so a field is never reported as
     * wrong by one and accepted by the other.
     */
    private boolean validate(ServerConfig config) {
        if (config.isSmb()) {
            if (config.host.isEmpty()) {
                hostField.setError(getString(R.string.error_host_required));
                return false;
            }
            if (!SmbFileSystem.isValidHost(config.host)) {
                hostField.setError(getString(R.string.error_host_invalid));
                return false;
            }
            if (!SmbFileSystem.isValidShare(config.share)) {
                shareField.setError(getString(R.string.error_share_invalid));
                return false;
            }
            if (config.port < 0) {
                portField.setError(getString(R.string.error_port_invalid));
                return false;
            }
            if (!dialectIsUsable()) {
                dialectField.setError(getString(R.string.error_dialect_invalid));
                return false;
            }
        } else if (config.url.isEmpty()) {
            urlField.setError(getString(R.string.error_url_required));
            return false;
        }
        if (!config.anonymous && config.username.isEmpty()) {
            userField.setError(getString(R.string.error_user_required));
            return false;
        }
        return true;
    }

    /** Verifies the form and, when {@code interactive}, probes the server. */
    private boolean testConnection(final boolean interactive) {
        final ServerConfig config = collect();
        usedLegacyTls = false;
        // Start from a clean slate so the report describes this attempt and nothing older.
        SslCompat.clearLastInfo();
        SslCompat.clearAttempts();
        SslCompat.clearSocketPaths();
        probeReport = null;
        sniReport = null;
        if (!validate(config)) {
            return false;
        }
        final android.app.ProgressDialog dialog = new android.app.ProgressDialog(this);
        dialog.setMessage(getString(R.string.message_connecting));
        dialog.setCancelable(false);
        if (interactive) {
            dialog.show();
        }
        new BackgroundTask<Void, String>(this) {
            @Override
            protected String run(Void param) throws Exception {
                // Work out how to get the host name into the ClientHello before the first
                // attempt, because a device whose TLS library does not send SNI on its own will
                // fail against a name-based proxy no matter what else is configured.
                sniReport = resolveSniMechanism(config);
                FileSystem fs = FileSystems.forRemote(config, store);
                try {
                    com.dsh.inkfiles.fs.WebDavFileSystem.ConnectReport report = null;
                    if (fs instanceof com.dsh.inkfiles.fs.WebDavFileSystem) {
                        report = ((com.dsh.inkfiles.fs.WebDavFileSystem) fs).connectAndReport();
                        usedLegacyTls = report.legacyTls && !config.legacyTls;
                    } else {
                        // For any other back end the listing itself is the handshake test, and
                        // the count is what the success dialog reports.
                        List<Entry> listed = fs.list("/", true);
                        int folders = 0;
                        for (Entry entry : listed) {
                            if (entry.directory) {
                                folders++;
                            }
                        }
                        listedFolders = folders;
                        listedFiles = listed.size() - folders;
                    }
                    return describeConnectSuccess(fs, report);
                } catch (Exception e) {
                    // Ask the server what it actually sends. JSSE replaces that answer with its
                    // own classification, so this runs over a plain socket - and here, on the
                    // worker thread, because it waits on the network.
                    probeReport = probeServer(config.url, e);
                    throw e;
                } finally {
                    fs.close();
                }
            }

            @Override
            protected void done(String result, Exception failure) {
                try {
                    dialog.dismiss();
                } catch (Exception ignored) {
                    // activity may be gone
                }
                if (failure != null) {
                    tested = null;
                    String message = TransferTask.message(failure);
                    if (interactive) {
                        boolean tlsProblem = SslCompat.looksLikeTlsFailure(failure);
                        int status = statusOf(failure);
                        // The report block is the important part: it shows what THIS device
                        // negotiated (or failed to), instead of leaving the phone a black box.
                        StringBuilder body = new StringBuilder();
                        body.append(message).append("\n\n");
                        if (smbBox.isChecked()) {
                            body.append(getString(R.string.connect_hint_smb));
                        } else if (tlsProblem) {
                            body.append(getString(R.string.tls_failed_hint));
                        } else if (status == 429 || status == 503) {
                            body.append(getString(R.string.throttled_hint, status));
                        } else {
                            body.append(getString(R.string.connect_hint));
                        }
                        String diagnostics = diagnosticsBlock();
                        if (diagnostics.length() > 0) {
                            body.append("\n\n").append(getString(R.string.connect_diagnostics))
                                    .append('\n').append(diagnostics);
                        }
                        String probe = probeReport;
                        if (probe != null && probe.length() > 0) {
                            body.append("\n\n").append(probe);
                        }
                        // One line in logcat carries the whole report, which beats reading a
                        // long dialog off a photograph of the screen.
                        android.util.Log.w(TAG, "connection test failed\n" + body);
                        AppDialogs.builder(ConnectActivity.this)
                                .setTitle(tlsProblem ? R.string.tls_failed_title : R.string.connect_failed)
                                .setMessage(body.toString())
                                .setPositiveButton(R.string.action_confirm, null)
                                .show();
                    }
                    return;
                }
                tested = config;
                android.util.Log.i(TAG, "connection test succeeded\n" + result);
                if (usedLegacyTls) {
                    // Remember the discovery on the form as well, so saving keeps it.
                    legacyTlsBox.setChecked(true);
                }
                if (interactive) {
                    AppDialogs.builder(ConnectActivity.this)
                            .setTitle(R.string.connect_ok)
                            .setMessage(result)
                            .setPositiveButton(R.string.action_confirm, null)
                            .show();
                }
            }
        }.execute();
        return true;
    }

    /** Builds the success text: what the server is, plus what this device negotiated. */
    private String describeConnectSuccess(FileSystem fs, com.dsh.inkfiles.fs.WebDavFileSystem.ConnectReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.connect_ok));
        if (fs instanceof SmbFileSystem) {
            sb.append('\n').append(getString(R.string.connect_smb,
                    ((SmbFileSystem) fs).getDisplayRoot(), ((SmbFileSystem) fs).getDialect()));
            if (listedFolders >= 0) {
                sb.append('\n').append(getString(R.string.connect_items,
                        listedFolders + listedFiles, listedFolders, listedFiles));
            }
        } else if (report != null) {
            sb.append('\n').append(getString(R.string.connect_items, report.itemCount,
                    report.folderCount, report.fileCount));
            if (report.serverHeader != null && !report.serverHeader.isEmpty()) {
                sb.append('\n').append(getString(R.string.connect_server, report.serverHeader));
            }
            if (report.davHeader != null && !report.davHeader.isEmpty()) {
                sb.append('\n').append(getString(R.string.connect_dav, report.davHeader));
            }
        } else {
            try {
                sb.append('\n').append(getString(R.string.connect_items, fs.list("/", true).size(), 0, 0));
            } catch (Exception ignored) {
                // nothing more to add
            }
        }
        String diagnostics = diagnosticsBlock();
        if (diagnostics.length() > 0) {
            sb.append("\n\n").append(getString(R.string.connect_diagnostics)).append('\n').append(diagnostics);
        }
        return sb.toString();
    }

    /**
     * The device side of the picture: which TLS version and cipher this phone negotiated, and
     * what certificate it was shown. This is what makes a failure diagnosable on the device.
     */
    private String diagnosticsBlock() {
        if (smbBox.isChecked()) {
            return smbDiagnostics();
        }
        StringBuilder sb = new StringBuilder();
        TlsInfo info = SslCompat.getLastInfo();
        String host = ServerConfig.hostOf(normalizedUrl());
        sb.append(getString(R.string.diag_url, normalizedUrl()));
        if (host != null) {
            sb.append('\n').append(getString(R.string.diag_host, host));
        }
        boolean https = normalizedUrl().startsWith("https://");
        sb.append('\n').append(getString(R.string.diag_mode, https ? "https" : "http",
                legacyTlsBox.isChecked() ? getString(R.string.diag_mode_legacy)
                        : getString(R.string.diag_mode_modern)));
        if (info != null) {
            sb.append('\n').append(getString(R.string.diag_tls, info.protocol, info.cipher));
            if (!info.peerSubject.isEmpty() || !info.peerIssuer.isEmpty()) {
                sb.append('\n').append(getString(R.string.diag_cert, info.describeCert()));
            }
            sb.append('\n').append(getString(R.string.diag_verified,
                    info.verified ? getString(R.string.diag_yes) : getString(R.string.diag_no)));
        } else if (https) {
            sb.append('\n').append(getString(R.string.diag_no_session));
        }
        if (https) {
            // What this device can offer at all, and what each attempt actually offered. This
            // is the difference between knowing the server refused us and guessing why.
            sb.append('\n').append(getString(R.string.diag_device, SslCompat.capabilities()));
            String sni = sniReport;
            if (sni != null && sni.length() > 0) {
                sb.append('\n').append("Host name in the hello: ").append(sni);
            }
            String attempts = SslCompat.describeAttempts();
            if (attempts.length() > 0) {
                sb.append('\n').append(getString(R.string.diag_attempts))
                        .append('\n').append(attempts);
            }
        }
        return sb.toString();
    }

    /**
     * The SMB side of the picture. There is no handshake to describe here - no certificate, and
     * no negotiated version this client can read back - so it says what was asked for and what
     * the phone will and will not do about names, which is where most failures come from.
     */
    private String smbDiagnostics() {
        ServerConfig config = collect();
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.diag_smb_address,
                config.reference().isEmpty() ? getString(R.string.hint_host) : config.reference()));
        sb.append('\n').append(getString(R.string.diag_smb_version,
                config.dialect.isEmpty() ? SmbFileSystem.DEFAULT_DIALECT : config.dialect));
        sb.append('\n').append(getString(R.string.diag_smb_dns));
        return sb.toString();
    }

    /**
     * The HTTP status a failure carries, or -1 when it never reached the server. Nextcloud
     * answers 429 after repeated failed sign-ins from one address, and that looks nothing like
     * a wrong password or a wrong address, so it deserves its own explanation.
     */
    private static int statusOf(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof com.dsh.inkfiles.dav.DavException) {
                return ((com.dsh.inkfiles.dav.DavException) current).getStatusCode();
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return -1;
    }

    /**
     * HTTPS now goes through the app's own TLS stack, which puts the host name in the
     * ClientHello itself, so there is nothing left to discover here - the line just says so.
     * The platform-stack discovery is still available to tools\TlsPlanCheck.
     */
    private String resolveSniMechanism(ServerConfig config) {
        if (config.url == null
                || !config.url.toLowerCase(java.util.Locale.US).startsWith("https://")) {
            return "";
        }
        return "sent by the app's own TLS stack (BouncyCastle)";
    }

    /**
     * Probes the server over a plain socket after a failed handshake. Only for HTTPS URLs
     * whose failure looked like TLS, and never allowed to mask the original error.
     */
    private String probeServer(String url, Exception failure) {
        try {
            if (url == null || !url.toLowerCase(java.util.Locale.US).startsWith("https://")
                    || !SslCompat.looksLikeTlsFailure(failure)) {
                return "";
            }
            java.net.URL parsed = new java.net.URL(url);
            int port = parsed.getPort() > 0 ? parsed.getPort() : 443;
            // What the server sends to a well-formed hello of our own. With the app's TLS stack
            // doing the real handshake, this says whether the server or the network is the
            // obstacle, without the platform library's error mapping in the way.
            return TlsProbe.probe(parsed.getHost(), port, 6000).describe();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void save() {
        final ServerConfig config = collect();
        if (!validate(config)) {
            return;
        }
        if (config.name.isEmpty()) {
            String server = config.serverName();
            config.name = server == null || server.isEmpty() ? config.displayName() : server;
        }
        // Only insist on a successful test when nothing has been verified yet. Everything that
        // decides whether the logon works counts: an SMB server that wants a domain refuses the
        // same name and password without it.
        boolean alreadyKnown = existing != null
                && existing.reference().equals(config.reference())
                && existing.username.equals(config.username)
                && existing.password.equals(config.password)
                && existing.anonymous == config.anonymous
                && android.text.TextUtils.equals(existing.domain, config.domain)
                && android.text.TextUtils.equals(existing.dialect, config.dialect);
        if (tested == null && !alreadyKnown) {
            AppDialogs.builder(this)
                    .setTitle(R.string.title_untested)
                    .setMessage(R.string.message_untested)
                    .setPositiveButton(R.string.action_save_anyway, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            persist(config);
                        }
                    })
                    .setNegativeButton(R.string.action_test, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            testConnection(true);
                        }
                    })
                    .setNeutralButton(R.string.action_cancel, null)
                    .show();
            return;
        }
        persist(config);
    }

    private void persist(ServerConfig config) {
        if (existing != null) {
            store.update(config);
        } else {
            store.add(config);
        }
        store.setLastServerUrl(config.reference());
        if (config.allowSelfSigned) {
            store.setTrustAllCertificates(true);
        }
        Toast.makeText(this, R.string.server_saved, Toast.LENGTH_SHORT).show();
        // MainActivity picks the new server up through lastServerUrl when it resumes.
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        finish();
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
