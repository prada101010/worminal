package com.worminal.app.ui;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.termux.terminal.TerminalSession;
import com.worminal.app.R;
import com.worminal.app.distro.DistroManager;
import com.worminal.app.distro.DockerHubClient;
import com.worminal.app.distro.DockerRef;
import com.worminal.app.distro.InstallManager;
import com.worminal.app.file.WorminalDocumentsProvider;
import com.worminal.app.terminal.SessionManager;
import com.worminal.app.util.FileUtilsX;
import com.worminal.app.util.ThemeManager;
import com.worminal.app.util.WorminalDirs;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DistroActivity extends AppCompatActivity implements InstallManager.Listener {

    private interface NameCallback {
        void onName(String name);
    }

    private Toolbar toolbar;
    private LinearLayout installedContainer;
    private TextView installedEmpty;
    private LinearLayout curatedContainer;
    private TextInputEditText inputSearch;
    private MaterialButton btnSearch;
    private LinearProgressIndicator searchProgress;
    private TextView searchStatus;
    private LinearLayout searchResultsContainer;
    private TextInputEditText inputDockerRef;
    private MaterialButton btnInstallRef;
    private MaterialButton btnImportFile;
    private TextInputEditText inputUrl;
    private MaterialButton btnInstallUrl;
    private View progressOverlay;
    private TextView progressTitle;
    private TextView progressStage;
    private LinearProgressIndicator progressBar;
    private TextView progressDetail;
    private MaterialButton btnCancelInstall;

    private DistroManager distroManager;
    private DistroIconLoader iconLoader;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "worminal-distro-ui");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private int searchGeneration = 0;
    private int progressGeneration = 0;
    private ActivityResultLauncher<String[]> filePicker;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_distro);
        distroManager = new DistroManager(this);
        iconLoader = new DistroIconLoader(this);

        toolbar = findViewById(R.id.toolbar_distro);
        installedContainer = findViewById(R.id.installed_container);
        installedEmpty = findViewById(R.id.installed_empty);
        curatedContainer = findViewById(R.id.curated_container);
        inputSearch = findViewById(R.id.input_search);
        btnSearch = findViewById(R.id.btn_search);
        searchProgress = findViewById(R.id.search_progress);
        searchStatus = findViewById(R.id.search_status);
        searchResultsContainer = findViewById(R.id.search_results_container);
        inputDockerRef = findViewById(R.id.input_docker_ref);
        btnInstallRef = findViewById(R.id.btn_install_ref);
        btnImportFile = findViewById(R.id.btn_import_file);
        inputUrl = findViewById(R.id.input_url);
        btnInstallUrl = findViewById(R.id.btn_install_url);
        progressOverlay = findViewById(R.id.distro_progress_overlay);
        progressTitle = findViewById(R.id.progress_title);
        progressStage = findViewById(R.id.progress_stage);
        progressBar = findViewById(R.id.progress_bar);
        progressDetail = findViewById(R.id.progress_detail);
        btnCancelInstall = findViewById(R.id.btn_cancel_install);

        toolbar.setNavigationOnClickListener(v -> finish());

        filePicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onFilePicked);

        btnSearch.setOnClickListener(v -> doSearch());
        inputSearch.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                doSearch();
                return true;
            }
            return false;
        });
        btnInstallRef.setOnClickListener(v -> installFromRefInput());
        btnImportFile.setOnClickListener(v -> {
            try {
                filePicker.launch(new String[]{"*/*"});
            } catch (Throwable t) {
                Toast.makeText(this, t.getMessage() == null ? getString(R.string.file_picker_unavailable) : t.getMessage(),
                    Toast.LENGTH_LONG).show();
            }
        });
        btnInstallUrl.setOnClickListener(v -> installFromUrlInput());
        btnCancelInstall.setOnClickListener(v -> {
            btnCancelInstall.setEnabled(false);
            InstallManager.get(this).cancel();
        });

        refreshInstalled();
    }

    @Override
    protected void onStart() {
        super.onStart();
        InstallManager.get(this).setListener(this);
        updateProgressOverlay(InstallManager.get(this).getState());
    }

    @Override
    protected void onStop() {
        super.onStop();
        InstallManager.get(this).clearListener(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
        iconLoader.close();
    }

    private void refreshInstalled() {
        if (isFinishing() || isDestroyed()) return;
        installedContainer.removeAllViews();
        List<DistroManager.Distro> installed = distroManager.getInstalled();
        installedEmpty.setVisibility(installed.isEmpty() ? View.VISIBLE : View.GONE);
        String activeId = distroManager.getActiveId();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (DistroManager.Distro d : installed) {
            View card = inflater.inflate(R.layout.item_distro, installedContainer, false);
            bindCard(card, dockerIconRef(d.ref), null, d.name,
                d.id.equals(activeId) ? getString(R.string.active) : d.family(),
                d.ref,
                getString(R.string.installed_meta, d.family(), FileUtilsX.humanBytes(d.sizeBytes), formatDate(d.installedAt)),
                getString(R.string.open), getString(R.string.distro_options));
            Runnable open = () -> openDistroAndFinish(d.id);
            card.setOnClickListener(v -> open.run());
            card.findViewById(R.id.distro_action).setOnClickListener(v -> open.run());
            card.findViewById(R.id.distro_secondary).setOnClickListener(v -> showDistroOptions(d));
            installedContainer.addView(card);
        }
        renderCurated();
    }

    private void renderCurated() {
        curatedContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (DistroManager.Curated c : DistroManager.CURATED) {
            DistroManager.Distro installed = distroManager.get(c.id);
            View card = inflater.inflate(R.layout.item_distro, curatedContainer, false);
            String badge = c.family();
            bindCard(card, c.ref, null, c.name, badge, c.ref, c.description,
                installed != null ? getString(R.string.open) : getString(R.string.install),
                installed != null ? getString(R.string.distro_options) : null);
            if (installed != null) {
                card.setOnClickListener(v -> openDistroAndFinish(c.id));
                card.findViewById(R.id.distro_action).setOnClickListener(v -> openDistroAndFinish(c.id));
                card.findViewById(R.id.distro_secondary).setOnClickListener(v -> showDistroOptions(installed));
            } else {
                card.setOnClickListener(v -> startInstallCurated(c));
                card.findViewById(R.id.distro_action).setOnClickListener(v -> startInstallCurated(c));
            }
            curatedContainer.addView(card);
        }
    }

    private void bindCard(View card, String imageRef, String iconUrl, String name, String badge, String ref, String desc,
                          String actionLabel, String secondaryLabel) {
        ImageView iconView = card.findViewById(R.id.distro_icon);
        TextView nameView = card.findViewById(R.id.distro_name);
        TextView badgeView = card.findViewById(R.id.distro_badge);
        TextView refView = card.findViewById(R.id.distro_ref);
        TextView descView = card.findViewById(R.id.distro_desc);
        MaterialButton action = card.findViewById(R.id.distro_action);
        MaterialButton secondary = card.findViewById(R.id.distro_secondary);

        iconLoader.load(iconView, imageRef, iconUrl);
        iconView.setBackgroundTintList(ColorStateList.valueOf(ThemeManager.colorPrimaryContainer(this)));
        nameView.setText(name);
        nameView.setTextColor(ThemeManager.colorOnSurface(this));
        badgeView.setText(badge);
        badgeView.setBackgroundTintList(ColorStateList.valueOf(ThemeManager.colorSecondaryContainer(this)));
        badgeView.setTextColor(ThemeManager.colorOnSecondaryContainer(this));
        refView.setText(ref == null ? "" : ref);
        refView.setTextColor(ThemeManager.colorPrimary(this));
        descView.setText(desc == null ? "" : desc);
        descView.setTextColor(ThemeManager.colorOnSurfaceVariant(this));
        action.setText(actionLabel);
        if (secondaryLabel != null && !secondaryLabel.isEmpty()) {
            secondary.setVisibility(View.VISIBLE);
            secondary.setText(secondaryLabel);
        } else {
            secondary.setVisibility(View.GONE);
        }
    }

    private static String dockerIconRef(String ref) {
        /* Docker installs store a tagged ref; archive labels have no Hub identity. */
        if (ref == null || !ref.contains(":")) return null;
        try {
            return DockerRef.parse(ref).registryReference();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String formatDate(long millis) {
        if (millis <= 0) return "";
        try {
            return new SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(new Date(millis));
        } catch (Throwable t) {
            return "";
        }
    }

    private boolean isDistroRunning(String distroId) {
        return SessionManager.getInstance().isDistroRunning(distroId);
    }

    private void installDefaultOrCurated(DistroManager.Curated c) {
        if (c == null) return;
        try {
            DockerRef ref = DockerRef.parse(c.ref);
            startInstallDocker(c.id, c.name, ref);
        } catch (IllegalArgumentException e) {
            Toast.makeText(this, getString(R.string.ref_invalid, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void startInstallCurated(DistroManager.Curated c) {
        installDefaultOrCurated(c);
    }

    private void confirmReinstallCurated(DistroManager.Curated c) {
        if (isDistroRunning(c.id)) {
            Toast.makeText(this, getString(R.string.reinstall_distro_running, c.name), Toast.LENGTH_LONG).show();
            return;
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.reinstall_distro_title, c.name))
            .setMessage(R.string.reinstall_distro_message)
            .setPositiveButton(R.string.reinstall, (d, w) -> installDefaultOrCurated(c))
            .setNegativeButton(R.string.cancel, null)
            .show();
        tintDestructive(dialog);
    }

    private void confirmDelete(DistroManager.Distro d) {
        if (InstallManager.get(this).isRunning()) {
            Toast.makeText(this, R.string.distro_update_busy, Toast.LENGTH_LONG).show();
            return;
        }
        if (isDistroRunning(d.id)) {
            Toast.makeText(this, getString(R.string.delete_distro_running, d.name), Toast.LENGTH_LONG).show();
            return;
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_distro_title, d.name))
            .setMessage(R.string.delete_distro_message)
            .setPositiveButton(R.string.delete, (dlg, which) -> deleteDistro(d))
            .setNegativeButton(R.string.cancel, null)
            .show();
        tintDestructive(dialog);
    }

    private void deleteDistro(DistroManager.Distro d) {
        if (InstallManager.get(this).isRunning()) return;
        if (isDistroRunning(d.id)) {
            Toast.makeText(this, getString(R.string.delete_distro_running, d.name), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, getString(R.string.delete_in_progress, d.name), Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            File dir = WorminalDirs.rootfs(getApplicationContext(), d.id);
            boolean deleted = FileUtilsX.deleteRecursively(dir);
            boolean left = dir.exists();
            if (!left) FileUtilsX.deleteRecursively(com.worminal.app.distro.ImageUpdate.previous(dir));
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (left) {
                    Toast.makeText(this, R.string.delete_rootfs_failed,
                        Toast.LENGTH_LONG).show();
                    return;
                }
                distroManager.remove(d.id);
                WorminalDocumentsProvider.notifyRootsChanged(this);
                refreshInstalled();
                Toast.makeText(this, getString(R.string.distro_deleted, d.name), Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void openDistroAndFinish(String distroId) {
        if (InstallManager.get(this).isBusy(distroId)) {
            Toast.makeText(this, R.string.distro_update_busy, Toast.LENGTH_LONG).show();
            return;
        }
        distroManager.setActive(distroId);
        Intent main = new Intent(this, MainActivity.class);
        main.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        main.putExtra(MainActivity.EXTRA_OPEN_DISTRO_ID, distroId);
        startActivity(main);
        finish();
    }

    private void doSearch() {
        String query = inputSearch.getText() == null ? "" : inputSearch.getText().toString().trim();
        hideKeyboard();
        final int generation = ++searchGeneration;
        searchResultsContainer.removeAllViews();
        searchProgress.setVisibility(View.VISIBLE);
        searchStatus.setVisibility(View.VISIBLE);
        searchStatus.setText(R.string.searching);
        io.execute(() -> {
            List<DockerHubClient.SearchResult> results = null;
            String error = null;
            try {
                results = new DockerHubClient().search(query);
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final List<DockerHubClient.SearchResult> finalResults = results;
            final String finalError = error;
            main.post(() -> {
                if (generation != searchGeneration || isFinishing() || isDestroyed()) return;
                searchProgress.setVisibility(View.GONE);
                if (finalError != null) {
                    searchStatus.setVisibility(View.VISIBLE);
                    searchStatus.setText(getString(R.string.search_error, finalError));
                    return;
                }
                if (finalResults == null || finalResults.isEmpty()) {
                    searchStatus.setVisibility(View.VISIBLE);
                    searchStatus.setText(R.string.search_empty);
                    return;
                }
                searchStatus.setVisibility(View.GONE);
                renderSearchResults(finalResults);
            });
        });
    }

    private void renderSearchResults(List<DockerHubClient.SearchResult> results) {
        searchResultsContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        int count = Math.min(results.size(), 25);
        for (int i = 0; i < count; i++) {
            DockerHubClient.SearchResult r = results.get(i);
            final String displayRepo = r.repoName;
            final String apiRepo = r.apiRepo;
            View card = inflater.inflate(R.layout.item_distro, searchResultsContainer, false);
            String meta = getString(R.string.search_result_meta,
                r.official ? getString(R.string.official) : getString(R.string.community),
                formatCount(r.pulls), formatCount(r.stars));
            String desc = r.description == null || r.description.isEmpty() ? displayRepo : r.description;
            bindCard(card, apiRepo, r.iconUrl, displayRepo,
                r.official ? getString(R.string.official) : getString(R.string.community),
                meta, desc, getString(R.string.install), null);
            Runnable pick = () -> showTagPicker(displayRepo, apiRepo, displayRepo);
            card.setOnClickListener(v -> pick.run());
            card.findViewById(R.id.distro_action).setOnClickListener(v -> pick.run());
            searchResultsContainer.addView(card);
        }
    }

    private static String formatCount(long value) {
        if (value >= 1_000_000_000L) return String.format(Locale.US, "%.1fB", value / 1_000_000_000.0);
        if (value >= 1_000_000L) return String.format(Locale.US, "%.1fM", value / 1_000_000.0);
        if (value >= 1_000L) return String.format(Locale.US, "%.1fK", value / 1_000.0);
        return String.valueOf(value);
    }

    private void showTagPicker(final String repoName, final String apiRepo, final String displayRepo) {
        final AlertDialog loading = new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.tags_title, displayRepo))
            .setMessage(getString(R.string.tags_loading, repoName))
            .setCancelable(true)
            .show();
        io.execute(() -> {
            List<String> tags = null;
            String error = null;
            try {
                tags = new DockerHubClient().tags(apiRepo);
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final List<String> finalTags = tags;
            final String finalError = error;
            main.post(() -> {
                boolean stillShowing = loading.isShowing();
                try {
                    loading.dismiss();
                } catch (Throwable ignored) {
                }
                if (!stillShowing || isFinishing() || isDestroyed()) return;
                if (finalError != null || finalTags == null || finalTags.isEmpty()) {
                    new MaterialAlertDialogBuilder(DistroActivity.this)
                        .setTitle(getString(R.string.tags_title, displayRepo))
                        .setMessage(getString(R.string.tags_error, finalError == null ? getString(R.string.tags_empty) : finalError))
                        .setPositiveButton(R.string.install_latest, (d, w) -> installFromRepoTag(displayRepo, "latest"))
                        .setNegativeButton(R.string.cancel, null)
                        .show();
                    return;
                }
                List<String> items = new ArrayList<>();
                items.add(getString(R.string.install_latest));
                for (String tag : finalTags) {
                    if (!"latest".equals(tag)) items.add(tag);
                }
                final String[] labels = items.toArray(new String[0]);
                new MaterialAlertDialogBuilder(DistroActivity.this)
                    .setTitle(getString(R.string.tags_title, displayRepo))
                    .setItems(labels, (d, which) -> {
                        String tag = which == 0 ? "latest" : labels[which];
                        installFromRepoTag(displayRepo, tag);
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            });
        });
    }

    private void installFromRepoTag(String displayRepo, String tag) {
        String refText = displayRepo + ":" + tag;
        try {
            DockerRef ref = DockerRef.parse(refText);
            startInstallDocker(InstallManager.dockerId(ref), InstallManager.dockerDisplayName(ref), ref);
        } catch (IllegalArgumentException e) {
            Toast.makeText(this, getString(R.string.ref_invalid, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void installFromRefInput() {
        String input = inputDockerRef.getText() == null ? "" : inputDockerRef.getText().toString().trim();
        if (input.isEmpty()) {
            inputDockerRef.setError(getString(R.string.ref_empty));
            return;
        }
        hideKeyboard();
        try {
            DockerRef ref = DockerRef.parse(input);
            if (ref.hubPageWithoutTag) {
                showTagPicker(ref.displayRepo, ref.apiRepo, ref.displayRepo);
            } else {
                startInstallDocker(InstallManager.dockerId(ref), InstallManager.dockerDisplayName(ref), ref);
            }
        } catch (IllegalArgumentException e) {
            inputDockerRef.setError(getString(R.string.ref_invalid, e.getMessage()));
            Toast.makeText(this, getString(R.string.ref_invalid, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void installFromUrlInput() {
        String url = inputUrl.getText() == null ? "" : inputUrl.getText().toString().trim();
        if (url.isEmpty()) {
            inputUrl.setError(getString(R.string.url_empty));
            return;
        }
        Uri uri;
        try {
            uri = Uri.parse(url);
        } catch (Throwable t) {
            uri = null;
        }
        String scheme = uri == null ? null : uri.getScheme();
        String host = uri == null ? null : uri.getHost();
        if (scheme == null || host == null
            || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            inputUrl.setError(getString(R.string.url_invalid));
            Toast.makeText(this, R.string.url_invalid, Toast.LENGTH_LONG).show();
            return;
        }
        hideKeyboard();
        final String finalUrl = url;
        String defaultName = InstallManager.nameFromUrl(finalUrl);
        if (defaultName == null || defaultName.trim().isEmpty()) defaultName = getString(R.string.import_name_default);
        promptImportName(defaultName, name -> {
            String id = InstallManager.makeId(name, "url:" + finalUrl);
            startInstallUrl(id, name, finalUrl);
        });
    }

    private void onFilePicked(Uri uri) {
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
        }
        String displayName = null;
        try (Cursor cursor = getContentResolver().query(uri,
            new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) displayName = cursor.getString(idx);
            }
        } catch (Throwable ignored) {
        }
        if (displayName == null || displayName.trim().isEmpty()) {
            String last = uri.getLastPathSegment();
            displayName = last == null ? getString(R.string.import_name_default) : last;
        }
        final String label = displayName;
        String base = InstallManager.stripArchiveSuffix(label);
        if (base == null || base.trim().isEmpty()) base = getString(R.string.import_name_default);
        promptImportName(base, name -> {
            String id = InstallManager.makeId(name, "import:" + uri);
            InstallManager im = InstallManager.get(this);
            if (im.startArchive(id, name, label, uri)) {
                updateProgressOverlay(im.getState());
            }
        });
    }

    private void promptImportName(String defaultName, final NameCallback callback) {
        View content = getLayoutInflater().inflate(R.layout.dialog_name_input, null);
        TextInputEditText edit = content.findViewById(R.id.name_input);
        edit.setText(defaultName);
        edit.setSelectAllOnFocus(true);
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_name_title)
            .setMessage(R.string.import_name_message)
            .setView(content)
            .setPositiveButton(R.string.ok, (d, w) -> {
                CharSequence value = edit.getText();
                String name = value == null ? "" : value.toString().trim();
                if (name.isEmpty()) name = defaultName;
                callback.onName(name);
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private void tintDestructive(AlertDialog dialog) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setTextColor(ThemeManager.colorError(this));
    }

    private void startInstallDocker(String id, String displayName, DockerRef ref) {
        InstallManager im = InstallManager.get(this);
        if (im.isRunning()) {
            updateProgressOverlay(im.getState());
            return;
        }
        DistroManager.Distro existing = distroManager.get(id);
        if (existing != null) {
            confirmUpdate(existing);
            return;
        }
        if (im.startDocker(id, displayName, ref)) {
            updateProgressOverlay(im.getState());
        }
    }

    private void showDistroOptions(DistroManager.Distro distro) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (dockerIconRef(distro.ref) != null) {
            labels.add(getString(R.string.update_image));
            actions.add(() -> confirmUpdate(distro));
        }
        if (com.worminal.app.distro.ImageUpdate.previous(WorminalDirs.rootfs(this, distro.id)).isDirectory()) {
            labels.add(getString(R.string.restore_image));
            actions.add(() -> confirmRestore(distro));
        }
        labels.add(getString(R.string.delete));
        actions.add(() -> confirmDelete(distro));
        new MaterialAlertDialogBuilder(this).setTitle(distro.name)
            .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
            .setNegativeButton(R.string.cancel, null).show();
    }

    private boolean canUpdate(DistroManager.Distro distro) {
        if (isDistroRunning(distro.id)) {
            Toast.makeText(this, getString(R.string.update_distro_running, distro.name), Toast.LENGTH_LONG).show();
            return false;
        }
        if (InstallManager.get(this).isRunning()) {
            updateProgressOverlay(InstallManager.get(this).getState());
            return false;
        }
        return true;
    }

    private void confirmUpdate(DistroManager.Distro distro) {
        if (!canUpdate(distro)) return;
        File root = WorminalDirs.rootfs(this, distro.id);
        int message = com.worminal.app.distro.ImageUpdate.hasBaseline(root)
            ? R.string.update_image_message : R.string.update_image_legacy_message;
        new MaterialAlertDialogBuilder(this).setTitle(getString(R.string.update_image_title, distro.name))
            .setMessage(message)
            .setPositiveButton(R.string.update_image, (dialog, which) -> {
                if (!canUpdate(distro)) return;
                InstallManager.get(this).startDocker(distro.id, distro.name, DockerRef.parse(distro.ref), true);
                updateProgressOverlay(InstallManager.get(this).getState());
            }).setNegativeButton(R.string.cancel, null).show();
    }

    private void confirmRestore(DistroManager.Distro distro) {
        if (!canUpdate(distro)) return;
        new MaterialAlertDialogBuilder(this).setTitle(R.string.restore_image)
            .setMessage(R.string.restore_image_message)
            .setPositiveButton(R.string.restore_image, (dialog, which) -> {
                if (!canUpdate(distro)) return;
                InstallManager.get(this).restore(distro);
                updateProgressOverlay(InstallManager.get(this).getState());
            }).setNegativeButton(R.string.cancel, null).show();
    }

    private void startInstallUrl(String id, String displayName, String url) {
        InstallManager im = InstallManager.get(this);
        if (im.isRunning()) {
            updateProgressOverlay(im.getState());
            return;
        }
        if (im.startUrl(id, displayName, url)) {
            updateProgressOverlay(im.getState());
        }
    }

    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            View focus = getCurrentFocus();
            if (imm != null && focus != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInstallStateChanged(InstallManager.State state) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            updateProgressOverlay(state);
        });
    }

    @Override
    public void onInstallFinished(DistroManager.Distro distro, boolean cancelled, String errorMessage) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            updateProgressOverlay(InstallManager.get(this).getState());
            refreshInstalled();
            if (distro != null) {
                WorminalDocumentsProvider.notifyRootsChanged(this);
                showSuccessDialog(distro);
            } else if (errorMessage != null) {
                new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.install_failed_title)
                    .setMessage(getString(R.string.install_failed, errorMessage))
                    .setPositiveButton(R.string.ok, null)
                    .show();
            } else if (cancelled) {
                Toast.makeText(this, R.string.install_cancelled, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showSuccessDialog(final DistroManager.Distro distro) {
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.progress_success_title, distro.name))
            .setMessage(R.string.progress_success_message)
            .setPositiveButton(R.string.open_terminal, (d, w) -> openDistroAndFinish(distro.id))
            .setNegativeButton(R.string.stay_here, (d, w) -> refreshInstalled())
            .setOnCancelListener(d -> refreshInstalled())
            .show();
    }

    private void updateProgressOverlay(InstallManager.State state) {
        if (state != null && state.running) {
            showProgressOverlay();
            progressTitle.setText(state.title != null ? state.title : getString(R.string.progress_title));
            String stage = state.status == null ? "" : state.status;
            if (state.distroName != null && !state.distroName.isEmpty()
                && !stage.toLowerCase(Locale.ROOT).contains(state.distroName.toLowerCase(Locale.ROOT))) {
                stage = stage + "\n" + state.distroName;
            }
            progressStage.setText(stage);
            progressDetail.setText(state.detail == null ? "" : state.detail);
            if (state.indeterminate) {
                progressBar.setIndeterminate(true);
            } else {
                progressBar.setIndeterminate(false);
                progressBar.setProgressCompat(state.permille, true);
            }
            btnCancelInstall.setEnabled(!state.cancelling);
            btnCancelInstall.setText(state.cancelling ? R.string.progress_cancelling : R.string.cancel);
        } else {
            hideProgressOverlay();
            btnCancelInstall.setEnabled(true);
            btnCancelInstall.setText(R.string.cancel);
        }
    }

    private void showProgressOverlay() {
        ++progressGeneration;
        if (progressOverlay.getVisibility() == View.VISIBLE && progressOverlay.getAlpha() == 1f) return;
        progressOverlay.animate().cancel();
        if (progressOverlay.getVisibility() != View.VISIBLE) {
            progressOverlay.setAlpha(0f);
            progressOverlay.setVisibility(View.VISIBLE);
        }
        progressOverlay.animate().alpha(1f).setDuration(160L).start();
    }

    private void hideProgressOverlay() {
        int generation = ++progressGeneration;
        progressOverlay.animate().cancel();
        if (progressOverlay.getVisibility() != View.VISIBLE) return;
        progressOverlay.animate().alpha(0f).setDuration(140L).withEndAction(() -> {
            if (generation == progressGeneration) progressOverlay.setVisibility(View.GONE);
        }).start();
    }

}
