package com.worminal.app.ui;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.termux.terminal.KeyHandler;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;
import com.worminal.app.R;
import com.worminal.app.WorminalApp;
import com.worminal.app.distro.DistroManager;
import com.worminal.app.distro.DockerRef;
import com.worminal.app.distro.InstallManager;
import com.worminal.app.runtime.ProotRuntime;
import com.worminal.app.terminal.SessionManager;
import com.worminal.app.util.HomeAccess;
import com.worminal.app.util.Prefs;
import com.worminal.app.util.ThemeManager;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity implements SessionManager.Listener, ExtraKeysBar.Host {

    public static final String EXTRA_OPEN_DISTRO_ID = "com.worminal.app.extra.OPEN_DISTRO_ID";
    private static final String LOG_TAG = "Worminal";
    private static final int MAX_SESSIONS = 8;
    private static final int BLINK_RATE = 500;
    private static final long DOUBLE_BACK_MS = 2000L;

    private static final int MODE_ONBOARDING = 0;
    private static final int MODE_NO_SESSION = 1;
    private static final int MODE_ERROR = 2;

    private DrawerLayout drawerLayout;
    private Toolbar toolbar;
    private HorizontalScrollView tabScroll;
    private LinearLayout tabContainer;
    private TerminalView terminalView;
    private ScrollView stateOverlay;
    private TextView stateTitle;
    private TextView stateMessage;
    private ProgressBar stateProgress;
    private LinearLayout onboardingActions;
    private MaterialButton btnInstallDefault;
    private MaterialButton btnChooseDistro;
    private TextView stateHint;
    private HorizontalScrollView extraScroll;
    private LinearLayout extraKeysContainer;
    private RecyclerView drawerSessions;
    private MaterialButton drawerNewSession;
    private MaterialButton drawerDistros;
    private TextView drawerOpenHome;
    private TextView drawerShare;
    private TextView drawerSettings;
    private TextView drawerFooter;

    private SessionManager sessionManager;
    private DistroManager distroManager;
    private Prefs prefs;
    private ExtraKeysBar extraKeysBar;
    private SessionAdapter sessionAdapter;

    private boolean resumed;
    private boolean startingSession;
    private boolean initialAutoStartPending = true;
    private String pendingOpenDistroId;
    private String paletteSignature;
    private int onboardingMode = MODE_ONBOARDING;
    private long lastBackPress;
    private boolean volumeCtrlDown;
    private boolean volumeFnDown;
    private int overlayGeneration = 0;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final InstallManager.Listener installListener = new InstallManager.Listener() {
        @Override
        public void onInstallStateChanged(InstallManager.State state) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (sessionManager.getCurrent() == null && state.running) {
                    showInstallOverlay(state);
                }
            });
        }

        @Override
        public void onInstallFinished(DistroManager.Distro distro, boolean cancelled, String errorMessage) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (errorMessage != null) {
                    if (sessionManager.getCurrent() == null) showErrorState(errorMessage);
                } else if (distro != null) {
                    initialAutoStartPending = false;
                    if (sessionManager.getCurrent() == null) {
                        startSession(distro);
                    } else {
                        refreshState();
                    }
                } else {
                    if (cancelled) Toast.makeText(MainActivity.this, R.string.install_cancelled, Toast.LENGTH_SHORT).show();
                    refreshState();
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeManager.installTerminalPalette(this);
        setContentView(R.layout.activity_main);

        prefs = Prefs.get(this);
        distroManager = new DistroManager(this);
        sessionManager = SessionManager.getInstance();

        pendingOpenDistroId = consumeDistroExtra(getIntent());

        drawerLayout = findViewById(R.id.drawer_layout);
        toolbar = findViewById(R.id.toolbar);
        tabScroll = findViewById(R.id.tab_scroll);
        tabContainer = findViewById(R.id.tab_container);
        terminalView = findViewById(R.id.terminal_view);
        stateOverlay = findViewById(R.id.state_overlay);
        stateTitle = findViewById(R.id.state_title);
        stateMessage = findViewById(R.id.state_message);
        stateProgress = findViewById(R.id.state_progress);
        onboardingActions = findViewById(R.id.onboarding_actions);
        btnInstallDefault = findViewById(R.id.btn_install_default);
        btnChooseDistro = findViewById(R.id.btn_choose_distro);
        stateHint = findViewById(R.id.state_hint);
        extraScroll = findViewById(R.id.extra_scroll);
        extraKeysContainer = findViewById(R.id.extra_keys_container);
        drawerSessions = findViewById(R.id.drawer_sessions);
        drawerNewSession = findViewById(R.id.drawer_new_session);
        drawerDistros = findViewById(R.id.drawer_distros);
        drawerOpenHome = findViewById(R.id.drawer_open_home);
        drawerShare = findViewById(R.id.drawer_share);
        drawerSettings = findViewById(R.id.drawer_settings);
        drawerFooter = findViewById(R.id.drawer_footer);

        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayShowTitleEnabled(true);
            getSupportActionBar().setTitle(R.string.app_name);
        }
        toolbar.setNavigationContentDescription(R.string.menu);
        toolbar.setNavigationOnClickListener(v -> drawerLayout.openDrawer(GravityCompat.START));

        terminalView.setTerminalViewClient(viewClient);
        terminalView.setTextSize(prefs.getFontSize());
        terminalView.setTypeface(Typeface.MONOSPACE);
        terminalView.setTerminalCursorBlinkerRate(prefs.isBlinkCursor() ? BLINK_RATE : 0);

        extraKeysBar = new ExtraKeysBar(this, extraKeysContainer, terminalView, this);

        sessionAdapter = new SessionAdapter();
        drawerSessions.setLayoutManager(new LinearLayoutManager(this));
        drawerSessions.setAdapter(sessionAdapter);

        drawerNewSession.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            createNewSession();
        });
        drawerDistros.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            openDistroActivity();
        });
        drawerOpenHome.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            HomeAccess.openHome(this);
        });
        drawerShare.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            shareTranscript();
        });
        drawerSettings.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            startActivity(new Intent(this, SettingsActivity.class));
        });
        drawerFooter.setText(getString(R.string.drawer_footer, WorminalApp.versionName(this)));

        btnChooseDistro.setOnClickListener(v -> openDistroActivity());
        btnInstallDefault.setOnClickListener(v -> handlePrimaryStateButton());

        stateOverlay.setOnClickListener(v -> {
            InstallManager.State st = InstallManager.get(this).getState();
            if (st.running) openDistroActivity();
        });

        sessionManager.addListener(this);
        updateChrome();
    }

    private String consumeDistroExtra(Intent intent) {
        if (intent == null) return null;
        String id = intent.getStringExtra(EXTRA_OPEN_DISTRO_ID);
        if (id != null) intent.removeExtra(EXTRA_OPEN_DISTRO_ID);
        return id;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String id = consumeDistroExtra(intent);
        if (id != null) {
            pendingOpenDistroId = id;
            if (resumed) consumePendingOpen();
        }
    }

    private void consumePendingOpen() {
        if (pendingOpenDistroId == null) return;
        String id = pendingOpenDistroId;
        pendingOpenDistroId = null;
        openDistro(id);
    }

    private void openDistro(String distroId) {
        DistroManager.Distro distro = distroManager.get(distroId);
        if (distro == null) {
            refreshState();
            return;
        }
        distroManager.setActive(distroId);
        SessionManager.WormSession existing = sessionManager.findRunningForDistro(distroId);
        if (existing != null) {
            sessionManager.setCurrent(existing.session);
            drawerLayout.closeDrawers();
            terminalView.requestFocus();
            refreshState();
            return;
        }
        if (startingSession) return;
        startSession(distro);
    }

    private void handlePrimaryStateButton() {
        switch (onboardingMode) {
            case MODE_ONBOARDING:
                installDefaultDebian();
                break;
            case MODE_NO_SESSION: {
                DistroManager.Distro active = distroManager.getActive();
                if (active != null) startSession(active);
                else openDistroActivity();
                break;
            }
            case MODE_ERROR:
            default: {
                DistroManager.Distro active = distroManager.getActive();
                if (active != null) startSession(active);
                else openDistroActivity();
                break;
            }
        }
    }

    private void installDefaultDebian() {
        try {
            DockerRef ref = DockerRef.parse("debian:stable-slim");
            boolean started = InstallManager.get(this).startDocker("debian", "Debian", ref);
            if (started) {
                refreshState();
            }
        } catch (Throwable t) {
            showErrorState(t.getMessage());
        }
    }

    private void openDistroActivity() {
        startActivity(new Intent(this, DistroActivity.class));
    }

    @Override
    protected void onStart() {
        super.onStart();
        InstallManager.get(this).setListener(installListener);
    }

    @Override
    protected void onStop() {
        super.onStop();
        InstallManager.get(this).clearListener(installListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        String sig = ThemeManager.paletteSignature(this);
        if (paletteSignature == null || !paletteSignature.equals(sig)) {
            ThemeManager.installTerminalPalette(this);
            paletteSignature = sig;
            for (SessionManager.WormSession ws : sessionManager.getSessions()) {
                ThemeManager.resetSessionColors(ws.session);
            }
            terminalView.invalidate();
        }
        terminalView.setTextSize(prefs.getFontSize());
        extraKeysBar.refreshTheme();
        applyCursorBlinkState();
        consumePendingOpen();
        refreshState();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        terminalView.setTerminalCursorBlinkerState(false, false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        sessionManager.removeListener(this);
        InstallManager.get(this).clearListener(installListener);
    }

    private void applyCursorBlinkState() {
        boolean blink = prefs.isBlinkCursor();
        terminalView.setTerminalCursorBlinkerRate(blink ? BLINK_RATE : 0);
        if (resumed) {
            terminalView.setTerminalCursorBlinkerState(blink, true);
        }
    }

    private void refreshState() {
        if (isFinishing() || isDestroyed()) return;
        InstallManager.State install = InstallManager.get(this).getState();
        SessionManager.WormSession current = sessionManager.getCurrent();

        if (install.running && current == null) {
            showInstallOverlay(install);
            return;
        }
        if (current != null && !current.exited) {
            hideOverlay();
            attachCurrentSession();
            updateChrome();
            return;
        }
        if (startingSession) {
            DistroManager.Distro active = distroManager.getActive();
            String name = active != null ? active.name : "";
            showLoadingOverlay(getString(R.string.state_overlay_title_starting),
                getString(R.string.state_starting_shell, name));
            return;
        }
        DistroManager.Distro active = distroManager.getActive();
        if (initialAutoStartPending && active != null) {
            initialAutoStartPending = false;
            startSession(active);
            return;
        }
        initialAutoStartPending = false;
        attachCurrentSession();
        if (active != null) {
            showNoSessionState(active);
        } else {
            showOnboardingState();
        }
    }

    private void hideOverlay() {
        stateProgress.setVisibility(View.GONE);
        int generation = ++overlayGeneration;
        stateOverlay.animate().cancel();
        if (stateOverlay.getVisibility() != View.VISIBLE) return;
        stateOverlay.setClickable(false);
        stateOverlay.animate().alpha(0f).setDuration(160L).withEndAction(() -> {
            if (generation != overlayGeneration) return;
            stateOverlay.setVisibility(View.GONE);
            updateChrome();
        }).start();
    }

    private void showOverlay() {
        ++overlayGeneration;
        if (stateOverlay.getVisibility() == View.VISIBLE && stateOverlay.getAlpha() == 1f) return;
        stateOverlay.animate().cancel();
        if (stateOverlay.getVisibility() != View.VISIBLE) {
            stateOverlay.setAlpha(0f);
            stateOverlay.setVisibility(View.VISIBLE);
        }
        stateOverlay.animate().alpha(1f).setDuration(180L).start();
    }

    private void showLoadingOverlay(String title, String message) {
        showOverlay();
        stateTitle.setText(title);
        stateMessage.setText(message);
        stateProgress.setVisibility(View.VISIBLE);
        stateProgress.setIndeterminate(true);
        onboardingActions.setVisibility(View.GONE);
        stateHint.setVisibility(View.GONE);
        stateOverlay.setClickable(false);
        updateChrome();
    }

    private void showInstallOverlay(InstallManager.State state) {
        showOverlay();
        stateTitle.setText(state.title != null ? state.title : getString(R.string.progress_title));
        StringBuilder msg = new StringBuilder();
        if (state.status != null) msg.append(state.status);
        if (state.detail != null && !state.detail.isEmpty()) {
            if (msg.length() > 0) msg.append('\n');
            msg.append(state.detail);
        }
        if (!state.indeterminate) {
            if (msg.length() > 0) msg.append('\n');
            msg.append(getString(R.string.install_progress_percent, Math.round(state.permille / 10f)));
        }
        stateMessage.setText(msg.toString());
        stateProgress.setVisibility(View.VISIBLE);
        stateProgress.setIndeterminate(state.indeterminate);
        if (!state.indeterminate) stateProgress.setProgress(Math.round(state.permille / 10f));
        onboardingActions.setVisibility(View.GONE);
        stateHint.setVisibility(View.VISIBLE);
        stateHint.setText(R.string.install_overlay_hint);
        stateOverlay.setClickable(true);
        updateChrome();
    }

    private void showOnboardingState() {
        showOverlay();
        stateTitle.setText(R.string.welcome_title);
        stateMessage.setText(R.string.welcome_message);
        stateProgress.setVisibility(View.GONE);
        onboardingActions.setVisibility(View.VISIBLE);
        onboardingMode = MODE_ONBOARDING;
        btnInstallDefault.setText(R.string.install_default_distro);
        btnChooseDistro.setText(R.string.choose_other_distro);
        stateHint.setVisibility(View.VISIBLE);
        stateHint.setText(R.string.welcome_hint);
        stateOverlay.setClickable(false);
        updateChrome();
    }

    private void showNoSessionState(DistroManager.Distro active) {
        showOverlay();
        stateTitle.setText(R.string.no_sessions_title);
        stateMessage.setText(getString(R.string.no_sessions_message) + "\n\n" + active.name + " • " + active.family());
        stateProgress.setVisibility(View.GONE);
        onboardingActions.setVisibility(View.VISIBLE);
        onboardingMode = MODE_NO_SESSION;
        btnInstallDefault.setText(R.string.start_session);
        btnChooseDistro.setText(R.string.manage_distros);
        stateHint.setVisibility(View.GONE);
        stateOverlay.setClickable(false);
        updateChrome();
    }

    private void showErrorState(String error) {
        startingSession = false;
        showOverlay();
        stateTitle.setText(R.string.start_failed_title);
        String message = error == null || error.trim().isEmpty() ? getString(R.string.error_generic, "unknown") : error;
        stateMessage.setText(message);
        stateProgress.setVisibility(View.GONE);
        onboardingActions.setVisibility(View.VISIBLE);
        onboardingMode = MODE_ERROR;
        btnInstallDefault.setText(R.string.retry);
        btnChooseDistro.setText(R.string.manage_distros);
        stateHint.setVisibility(View.GONE);
        stateOverlay.setClickable(false);
        updateChrome();
    }

    private void startSession(final DistroManager.Distro distro) {
        if (startingSession || distro == null) return;
        startingSession = true;
        showLoadingOverlay(getString(R.string.state_overlay_title_starting),
            getString(R.string.state_starting_shell, distro.name));
        new Thread(() -> {
            ProotRuntime.SessionSpec spec = null;
            String error = null;
            try {
                spec = ProotRuntime.buildSession(getApplicationContext(), distro);
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final ProotRuntime.SessionSpec finalSpec = spec;
            final String finalError = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    startingSession = false;
                    return;
                }
                startingSession = false;
                if (finalError != null || finalSpec == null) {
                    showErrorState(finalError == null ? getString(R.string.session_runtime_unavailable) : finalError);
                    return;
                }
                try {
                    sessionManager.createSession(distro, finalSpec);
                    hideOverlay();
                    attachCurrentSession();
                    updateChrome();
                } catch (Throwable t) {
                    showErrorState(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
                }
            });
        }, "worminal-start-session").start();
    }

    private void attachCurrentSession() {
        SessionManager.WormSession current = sessionManager.getCurrent();
        TerminalSession target = (current != null && !current.exited) ? current.session : null;
        if (terminalView.mTermSession != target) {
            terminalView.attachSession(target);
            if (target != null) {
                terminalView.setTextSize(prefs.getFontSize());
                terminalView.requestFocus();
            }
        }
        if (target != null) {
            terminalView.onScreenUpdated();
            applyCursorBlinkState();
        }
    }

    private void updateChrome() {
        updateTabs();
        updateDrawer();

        SessionManager.WormSession current = sessionManager.getCurrent();
        boolean hasSession = current != null && !current.exited;
        boolean overlayShown = stateOverlay.getVisibility() == View.VISIBLE;
        boolean showExtra = hasSession && !overlayShown && prefs.isExtraKeysVisible();
        extraScroll.setVisibility(showExtra ? View.VISIBLE : View.GONE);
        int count = sessionManager.getSessionCount();
        tabScroll.setVisibility(count >= 2 ? View.VISIBLE : View.GONE);
        drawerNewSession.setEnabled(count < MAX_SESSIONS);

        if (hasSession && prefs.isKeepScreenOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
            getResources().getDisplayMetrics()));
    }

    private void updateTabs() {
        if (tabContainer == null) return;
        tabContainer.removeAllViews();
        List<SessionManager.WormSession> list = sessionManager.getSessions();
        SessionManager.WormSession current = sessionManager.getCurrent();
        for (SessionManager.WormSession ws : list) {
            MaterialButton tab = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
            tab.setText(ws.name);
            tab.setAllCaps(false);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tab.setSingleLine(true);
            tab.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tab.setLetterSpacing(0.01f);
            tab.setMaxWidth(dp(180));
            tab.setMinWidth(0);
            tab.setMinimumWidth(0);
            tab.setMinHeight(dp(48));
            tab.setMinimumHeight(dp(48));
            tab.setInsetTop(0);
            tab.setInsetBottom(0);
            tab.setPadding(dp(12), dp(4), dp(12), dp(4));
            tab.setStrokeWidth(0);
            tab.setCornerRadius(dp(16));
            tab.setStateListAnimator(null);
            boolean selected = ws == current;
            tab.setSelected(selected);
            int normalBackground = selected
                ? ThemeManager.colorPrimaryContainer(this)
                : ThemeManager.colorSurfaceContainerHigh(this);
            int pressedBackground = selected
                ? ThemeManager.colorPrimary(this)
                : ThemeManager.colorPrimaryContainer(this);
            int normalForeground = selected
                ? ThemeManager.colorOnPrimaryContainer(this)
                : ThemeManager.colorOnSurface(this);
            int pressedForeground = selected
                ? ThemeManager.colorOnPrimary(this)
                : ThemeManager.colorOnPrimaryContainer(this);
            int[][] states = {
                {android.R.attr.state_pressed}, {android.R.attr.state_focused},
                {android.R.attr.state_hovered}, {}
            };
            tab.setBackgroundTintList(new ColorStateList(states,
                new int[] {pressedBackground, pressedBackground, pressedBackground, normalBackground}));
            tab.setTextColor(new ColorStateList(states,
                new int[] {pressedForeground, pressedForeground, pressedForeground, normalForeground}));
            tab.setRippleColor(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            tab.setLayoutParams(lp);
            tab.setOnClickListener(v -> {
                sessionManager.setCurrent(ws.session);
                terminalView.requestFocus();
            });
            tab.setOnLongClickListener(v -> {
                showSessionMenu(ws);
                return true;
            });
            tabContainer.addView(tab);
        }
    }

    private void updateDrawer() {
        if (sessionAdapter != null) sessionAdapter.setItems(sessionManager.getSessions(), sessionManager.getCurrent());
    }

    private void showSessionMenu(SessionManager.WormSession ws) {
        String[] items = new String[]{getString(R.string.rename), getString(R.string.close)};
        new MaterialAlertDialogBuilder(this)
            .setTitle(ws.name)
            .setItems(items, (dialog, which) -> {
                if (which == 0) renameSessionDialog(ws.session);
                else confirmCloseSession(ws);
            })
            .show();
    }

    private void renameSessionDialog(TerminalSession session) {
        SessionManager.WormSession ws = sessionManager.find(session);
        if (ws == null) return;
        View content = getLayoutInflater().inflate(R.layout.dialog_name_input, null);
        android.widget.EditText edit = content.findViewById(R.id.name_input);
        edit.setText(ws.name);
        edit.setSelectAllOnFocus(true);
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.session_rename_title)
            .setView(content)
            .setPositiveButton(R.string.ok, (d, w) -> {
                CharSequence value = edit.getText();
                String name = value == null ? "" : value.toString().trim();
                if (!name.isEmpty()) {
                    sessionManager.renameSession(session, name);
                    updateChrome();
                }
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private void confirmCloseSession(SessionManager.WormSession ws) {
        if (ws == null) return;
        if (ws.exited || !ws.session.isRunning()) {
            sessionManager.closeSession(ws.session);
            return;
        }
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.session_close_title)
            .setMessage(getString(R.string.session_close_message, ws.name))
            .setPositiveButton(R.string.close, (d, w) -> sessionManager.closeSession(ws.session))
            .setNegativeButton(R.string.cancel, null)
            .show();
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
            .setTextColor(com.worminal.app.util.ThemeManager.colorError(this));
    }

    private void createNewSession() {
        DistroManager.Distro active = distroManager.getActive();
        if (active == null) {
            Toast.makeText(this, R.string.no_installed, Toast.LENGTH_SHORT).show();
            openDistroActivity();
            return;
        }
        if (sessionManager.getSessionCount() >= MAX_SESSIONS) {
            Toast.makeText(this, getString(R.string.max_sessions_reached, MAX_SESSIONS), Toast.LENGTH_SHORT).show();
            return;
        }
        if (startingSession) return;
        startSession(active);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_new_session) {
            createNewSession();
            return true;
        } else if (id == R.id.action_toggle_extra_keys) {
            prefs.setExtraKeysVisible(!prefs.isExtraKeysVisible());
            updateChrome();
            return true;
        } else if (id == R.id.action_distros) {
            openDistroActivity();
            return true;
        } else if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void shareTranscript() {
        SessionManager.WormSession current = sessionManager.getCurrent();
        if (current == null || current.session.getEmulator() == null) {
            Toast.makeText(this, R.string.nothing_to_copy, Toast.LENGTH_SHORT).show();
            return;
        }
        String text;
        try {
            text = current.session.getEmulator().getScreen().getTranscriptTextWithoutJoinedLines();
        } catch (Throwable t) {
            text = null;
        }
        if (text == null || text.trim().isEmpty()) {
            Toast.makeText(this, R.string.nothing_to_copy, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.share_title));
        share.putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(share, getString(R.string.share_chooser)));
        } catch (Throwable ignored) {
        }
    }

    private void adjustFontSize(int delta) {
        int old = prefs.getFontSize();
        int next = Math.max(8, Math.min(30, old + delta));
        if (next == old) return;
        prefs.setFontSize(next);
        terminalView.setTextSize(next);
    }

    private void switchSession(int delta) {
        List<SessionManager.WormSession> list = sessionManager.getSessions();
        if (list.isEmpty()) return;
        SessionManager.WormSession current = sessionManager.getCurrent();
        int index = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == current) {
                index = i;
                break;
            }
        }
        int next = (index + delta) % list.size();
        if (next < 0) next += list.size();
        sessionManager.setCurrent(list.get(next).session);
        terminalView.requestFocus();
    }

    private void switchSessionIndex(int index) {
        List<SessionManager.WormSession> list = sessionManager.getSessions();
        if (index < 0 || index >= list.size()) return;
        sessionManager.setCurrent(list.get(index).session);
        terminalView.requestFocus();
    }

    private void toggleKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        terminalView.requestFocus();
        imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
    }

    private void showKeyboard() {
        terminalView.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT);
    }

    @Override
    public void onKeyboardToggle() {
        toggleKeyboard();
    }

    private void openDrawer() {
        drawerLayout.openDrawer(GravityCompat.START);
    }

    private boolean handleVirtualKeys(int keyCode, KeyEvent event, boolean down) {
        InputDevice device = event.getDevice();
        if (device != null && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            volumeCtrlDown = down;
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            volumeFnDown = down;
            return true;
        }
        return false;
    }

    private boolean handleCtrlAltHardware(int keyCode, KeyEvent event, TerminalSession session) {
        int unicodeChar = event.getUnicodeChar(0);
        int lower = Character.toLowerCase(unicodeChar);
        boolean handled = true;
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || lower == 'n') {
            switchSession(1);
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || lower == 'p') {
            switchSession(-1);
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            openDrawer();
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            drawerLayout.closeDrawers();
        } else if (lower == 'k') {
            toggleKeyboard();
        } else if (lower == 'm') {
            openDrawer();
        } else if (lower == 'r') {
            renameSessionDialog(session);
        } else if (lower == 'c') {
            createNewSession();
        } else if (lower == 'v') {
            sessionManager.pasteFromClipboard(session);
        } else if (unicodeChar == '+' || event.getUnicodeChar(KeyEvent.META_SHIFT_ON) == '+') {
            adjustFontSize(1);
        } else if (unicodeChar == '-') {
            adjustFontSize(-1);
        } else if (unicodeChar >= '1' && unicodeChar <= '9') {
            switchSessionIndex(unicodeChar - '1');
        } else {
            handled = false;
        }
        return handled;
    }

    private boolean handleCtrlAltCodePoint(int lower, TerminalSession session) {
        if (lower == 'n') {
            switchSession(1);
            return true;
        } else if (lower == 'p') {
            switchSession(-1);
            return true;
        } else if (lower == 'k') {
            toggleKeyboard();
            return true;
        } else if (lower == 'm') {
            openDrawer();
            return true;
        } else if (lower == 'r') {
            renameSessionDialog(session);
            return true;
        } else if (lower == 'c') {
            createNewSession();
            return true;
        } else if (lower == 'v') {
            sessionManager.pasteFromClipboard(session);
            return true;
        } else if (lower == '+' || lower == '=') {
            adjustFontSize(1);
            return true;
        } else if (lower == '-') {
            adjustFontSize(-1);
            return true;
        } else if (lower >= '1' && lower <= '9') {
            switchSessionIndex(lower - '1');
            return true;
        }
        return false;
    }

    private boolean handleFnCodePoint(int codePoint, TerminalSession session) {
        int resultingKeyCode = -1;
        int resultingCodePoint = -1;
        boolean altDown = false;
        int lower = Character.toLowerCase(codePoint);
        switch (lower) {
            case 'w':
                resultingKeyCode = KeyEvent.KEYCODE_DPAD_UP;
                break;
            case 'a':
                resultingKeyCode = KeyEvent.KEYCODE_DPAD_LEFT;
                break;
            case 's':
                resultingKeyCode = KeyEvent.KEYCODE_DPAD_DOWN;
                break;
            case 'd':
                resultingKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT;
                break;
            case 'p':
                resultingKeyCode = KeyEvent.KEYCODE_PAGE_UP;
                break;
            case 'n':
                resultingKeyCode = KeyEvent.KEYCODE_PAGE_DOWN;
                break;
            case 't':
                resultingKeyCode = KeyEvent.KEYCODE_TAB;
                break;
            case 'i':
                resultingKeyCode = KeyEvent.KEYCODE_INSERT;
                break;
            case 'h':
                resultingCodePoint = '~';
                break;
            case 'u':
                resultingCodePoint = '_';
                break;
            case 'l':
                resultingCodePoint = '|';
                break;
            case '1':
            case '2':
            case '3':
            case '4':
            case '5':
            case '6':
            case '7':
            case '8':
            case '9':
                resultingKeyCode = (codePoint - '1') + KeyEvent.KEYCODE_F1;
                break;
            case '0':
                resultingKeyCode = KeyEvent.KEYCODE_F10;
                break;
            case 'e':
                resultingCodePoint = 27;
                break;
            case '.':
                resultingCodePoint = 28;
                break;
            case 'b':
            case 'f':
            case 'x':
                resultingCodePoint = lower;
                altDown = true;
                break;
            case 'v':
                try {
                    android.media.AudioManager audio = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null) {
                        audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.ADJUST_SAME, android.media.AudioManager.FLAG_SHOW_UI);
                    }
                } catch (Throwable ignored) {
                }
                break;
            case 'q':
            case 'k':
                toggleKeyboard();
                break;
            default:
                break;
        }
        try {
            TerminalEmulator emulator = session.getEmulator();
            if (resultingKeyCode != -1 && emulator != null) {
                String code = KeyHandler.getCode(resultingKeyCode, 0,
                    emulator.isCursorKeysApplicationMode(), emulator.isKeypadApplicationMode());
                if (code != null) session.write(code);
            } else if (resultingCodePoint != -1) {
                session.writeCodePoint(altDown, resultingCodePoint);
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public void onBackPressed() {
        if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
            drawerLayout.closeDrawer(GravityCompat.START);
            return;
        }
        if (terminalView.isSelectingText()) {
            terminalView.stopTextSelectionMode();
            return;
        }
        SessionManager.WormSession current = sessionManager.getCurrent();
        boolean overlayShown = stateOverlay.getVisibility() == View.VISIBLE;
        if (current != null && !overlayShown) {
            long now = SystemClock.uptimeMillis();
            if (now - lastBackPress <= DOUBLE_BACK_MS) {
                lastBackPress = 0;
                super.onBackPressed();
            } else {
                lastBackPress = now;
                Toast.makeText(this, R.string.back_again_to_exit, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        super.onBackPressed();
    }

    private void runOnUi(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mainHandler.post(r);
    }

    @Override
    public void onSessionsChanged() {
        runOnUi(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (sessionManager.getSessionCount() == 0) {
                refreshState();
            } else {
                updateChrome();
            }
        });
    }

    @Override
    public void onCurrentSessionChanged() {
        runOnUi(() -> {
            if (isFinishing() || isDestroyed()) return;
            SessionManager.WormSession current = sessionManager.getCurrent();
            if (current != null) {
                hideOverlay();
                attachCurrentSession();
            }
            updateChrome();
        });
    }

    @Override
    public void onSessionTextChanged(TerminalSession session) {
        if (session != null && session == terminalView.mTermSession) {
            terminalView.onScreenUpdated();
        }
    }

    @Override
    public void onSessionFinished(TerminalSession session) {
        runOnUi(() -> {
            if (session != null) {
                SessionManager.WormSession ws = sessionManager.find(session);
                if (ws != null) {
                    Toast.makeText(this, R.string.session_finished_removed, Toast.LENGTH_SHORT).show();
                    sessionManager.closeSession(session);
                }
            }
        });
    }

    @Override
    public void onSessionColorsChanged(TerminalSession session) {
        runOnUi(() -> {
            if (terminalView.mEmulator != null) terminalView.invalidate();
        });
    }

    @Override
    public void onCursorStateChanged(boolean enabled) {
        runOnUi(() -> {
            if (resumed) {
                terminalView.setTerminalCursorBlinkerState(enabled && prefs.isBlinkCursor(), false);
            }
        });
    }

    private final TerminalViewClient viewClient = new TerminalViewClient() {
        @Override
        public float onScale(float scale) {
            if (scale >= 1.18f) {
                adjustFontSize(1);
                return 1f;
            }
            if (scale <= 0.84f) {
                adjustFontSize(-1);
                return 1f;
            }
            return scale;
        }

        @Override
        public void onSingleTapUp(MotionEvent e) {
            showKeyboard();
        }

        @Override
        public boolean shouldBackButtonBeMappedToEscape() {
            return false;
        }

        @Override
        public boolean shouldEnforceCharBasedInput() {
            return true;
        }

        @Override
        public boolean shouldUseCtrlSpaceWorkaround() {
            return false;
        }

        @Override
        public boolean isTerminalViewSelected() {
            return resumed && stateOverlay.getVisibility() != View.VISIBLE;
        }

        @Override
        public void copyModeChanged(boolean copyMode) {
            drawerLayout.setDrawerLockMode(copyMode
                ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED
                : DrawerLayout.LOCK_MODE_UNLOCKED);
            if (copyMode) drawerLayout.closeDrawers();
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
            if (handleVirtualKeys(keyCode, e, true)) return true;
            if (keyCode == KeyEvent.KEYCODE_ENTER && session != null && !session.isRunning()) {
                sessionManager.closeSession(session);
                return true;
            }
            if (e.isCtrlPressed() && e.isAltPressed()) {
                return handleCtrlAltHardware(keyCode, e, session);
            }
            return false;
        }

        @Override
        public boolean onKeyUp(int keyCode, KeyEvent e) {
            boolean virtual = handleVirtualKeys(keyCode, e, false);
            if (!virtual && keyCode != KeyEvent.KEYCODE_BACK) {
                extraKeysBar.consumeOneShot();
            }
            return virtual;
        }

        @Override
        public boolean onLongPress(MotionEvent event) {
            return false;
        }

        @Override
        public boolean readControlKey() {
            return extraKeysBar.isCtrlActive() || volumeCtrlDown;
        }

        @Override
        public boolean readAltKey() {
            return extraKeysBar.isAltActive();
        }

        @Override
        public boolean readShiftKey() {
            return extraKeysBar.isShiftActive();
        }

        @Override
        public boolean readFnKey() {
            return extraKeysBar.isFnActive() || volumeFnDown;
        }

        @Override
        public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
            if (session == null) return false;
            boolean fn = readFnKey();
            if (fn) {
                boolean handled = handleFnCodePoint(codePoint, session);
                if (extraKeysBar.isFnActive()) extraKeysBar.consumeFnOneShot();
                return handled;
            }
            if (ctrlDown && readAltKey()) {
                boolean handled = handleCtrlAltCodePoint(Character.toLowerCase(codePoint), session);
                extraKeysBar.consumeOneShot();
                if (handled) return true;
                return false;
            }
            if (ctrlDown && codePoint == 'j' && !session.isRunning()) {
                sessionManager.closeSession(session);
                extraKeysBar.consumeOneShot();
                return true;
            }
            extraKeysBar.consumeOneShot();
            return false;
        }

        @Override
        public void onEmulatorSet() {
            applyCursorBlinkState();
        }

        @Override
        public void logError(String tag, String message) {
            Log.e(tag == null ? LOG_TAG : tag, message == null ? "" : message);
        }

        @Override
        public void logWarn(String tag, String message) {
            Log.w(tag == null ? LOG_TAG : tag, message == null ? "" : message);
        }

        @Override
        public void logInfo(String tag, String message) {
            Log.i(tag == null ? LOG_TAG : tag, message == null ? "" : message);
        }

        @Override
        public void logDebug(String tag, String message) {
            Log.d(tag == null ? LOG_TAG : tag, message == null ? "" : message);
        }

        @Override
        public void logVerbose(String tag, String message) {
            Log.v(tag == null ? LOG_TAG : tag, message == null ? "" : message);
        }

        @Override
        public void logStackTraceWithMessage(String tag, String message, Exception e) {
            Log.e(tag == null ? LOG_TAG : tag, message == null ? "" : message, e);
        }

        @Override
        public void logStackTrace(String tag, Exception e) {
            Log.e(tag == null ? LOG_TAG : tag, "stack trace", e);
        }
    };

    private final class SessionAdapter extends RecyclerView.Adapter<SessionVH> {
        private final List<SessionManager.WormSession> items = new ArrayList<>();
        private SessionManager.WormSession current;

        void setItems(List<SessionManager.WormSession> sessions, SessionManager.WormSession currentSession) {
            items.clear();
            items.addAll(sessions);
            current = currentSession;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public SessionVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = getLayoutInflater().inflate(R.layout.item_drawer_session, parent, false);
            return new SessionVH(view);
        }

        @Override
        public void onBindViewHolder(@NonNull SessionVH holder, int position) {
            SessionManager.WormSession ws = items.get(position);
            holder.title.setText(ws.name);
            DistroManager.Distro d = distroManager.get(ws.distroId);
            String family = d != null ? d.family() : "linux";
            boolean running = !ws.exited && ws.session.isRunning();
            holder.subtitle.setText(getString(running ? R.string.session_subtitle_running : R.string.session_subtitle_exited,
                ws.distroName == null ? ws.distroId : ws.distroName, family));
            boolean selected = ws == current;
            holder.title.setTextColor(selected
                ? ThemeManager.colorOnSecondaryContainer(MainActivity.this)
                : ThemeManager.colorOnSurface(MainActivity.this));
            holder.subtitle.setTextColor(selected
                ? ThemeManager.colorOnSecondaryContainer(MainActivity.this)
                : ThemeManager.colorOnSurfaceVariant(MainActivity.this));
            holder.itemView.setActivated(selected);
            holder.itemView.setSelected(selected);
            holder.itemView.setOnClickListener(v -> {
                sessionManager.setCurrent(ws.session);
                drawerLayout.closeDrawer(GravityCompat.START);
                terminalView.requestFocus();
            });
            holder.close.setOnClickListener(v -> confirmCloseSession(ws));
            holder.close.setImageTintList(ColorStateList.valueOf(ThemeManager.colorOnSurfaceVariant(MainActivity.this)));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class SessionVH extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView subtitle;
        final ImageButton close;

        SessionVH(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.session_title);
            subtitle = itemView.findViewById(R.id.session_subtitle);
            close = itemView.findViewById(R.id.session_close);
        }
    }
}
