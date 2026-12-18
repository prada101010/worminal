package com.worminal.app.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.worminal.app.R;
import com.worminal.app.WorminalApp;
import com.worminal.app.service.WorminalService;
import com.worminal.app.terminal.SessionManager;
import com.worminal.app.util.HomeAccess;
import com.worminal.app.util.Prefs;
import com.worminal.app.util.ThemeManager;

/** App settings: Material You theme/palette, terminal behavior, network turbo and SAF storage. */
public class SettingsActivity extends AppCompatActivity {

    private Prefs prefs;

    private TextView prefThemeValue;
    private TextView prefPaletteValue;
    private MaterialSwitch switchAmoled;
    private SeekBar seekFont;
    private TextView fontSizeValue;
    private TextView fontPreview;
    private MaterialSwitch switchBlink;
    private MaterialSwitch switchKeepScreen;
    private MaterialSwitch switchExtraKeys;
    private MaterialSwitch switchTurbo;
    private TextView batteryStatus;
    private MaterialButton btnBattery;
    private MaterialButton btnOpenHome;
    private MaterialButton btnPickFolder;
    private TextView aboutText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        prefs = Prefs.get(this);

        Toolbar toolbar = findViewById(R.id.toolbar_settings);
        toolbar.setNavigationOnClickListener(v -> finish());

        View rowTheme = findViewById(R.id.row_theme);
        prefThemeValue = findViewById(R.id.pref_theme_value);
        View rowPalette = findViewById(R.id.row_palette);
        prefPaletteValue = findViewById(R.id.pref_palette_value);
        switchAmoled = findViewById(R.id.switch_amoled);
        seekFont = findViewById(R.id.seek_font);
        fontSizeValue = findViewById(R.id.font_size_value);
        fontPreview = findViewById(R.id.font_preview);
        switchBlink = findViewById(R.id.switch_blink);
        switchKeepScreen = findViewById(R.id.switch_keep_screen);
        switchExtraKeys = findViewById(R.id.switch_extra_keys);
        switchTurbo = findViewById(R.id.switch_turbo);
        batteryStatus = findViewById(R.id.battery_status);
        btnBattery = findViewById(R.id.btn_battery);
        btnOpenHome = findViewById(R.id.btn_open_home);
        btnPickFolder = findViewById(R.id.btn_pick_folder);
        aboutText = findViewById(R.id.about_text);

        rowTheme.setOnClickListener(v -> pickTheme());
        rowPalette.setOnClickListener(v -> pickPalette());

        switchAmoled.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (prefs.isAmoled() == isChecked) return;
            prefs.setAmoled(isChecked);
            SessionManager.getInstance().refreshTerminalColors(this);
        });
        switchBlink.setOnCheckedChangeListener((buttonView, isChecked) -> prefs.setBlinkCursor(isChecked));
        switchKeepScreen.setOnCheckedChangeListener((buttonView, isChecked) -> prefs.setKeepScreenOn(isChecked));
        switchExtraKeys.setOnCheckedChangeListener((buttonView, isChecked) -> prefs.setExtraKeysVisible(isChecked));
        switchTurbo.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (prefs.isNetworkTurbo() == isChecked) return;
            prefs.setNetworkTurbo(isChecked);
            WorminalService.refresh(this);
            if (isChecked && !isIgnoringBatteryOptimizations()) {
                showBatteryDialog();
            }
        });

        int font = prefs.getFontSize();
        seekFont.setMax(22);
        seekFont.setProgress(font - 8);
        updateFontPreview(font);
        seekFont.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int size = 8 + progress;
                updateFontPreview(size);
                if (fromUser) prefs.setFontSize(size);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        btnBattery.setOnClickListener(v -> showBatteryDialog());
        btnOpenHome.setOnClickListener(v -> HomeAccess.openHome(this));
        btnPickFolder.setOnClickListener(v -> HomeAccess.openFolderPicker(this, 2001));
        aboutText.setText(getString(R.string.about_text, WorminalApp.versionName(this)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        bindValues();
    }

    private void bindValues() {
        prefThemeValue.setText(themeLabel(prefs.getThemeMode()));
        prefPaletteValue.setText(Prefs.PALETTE_CLASSIC.equals(prefs.getPalette())
            ? R.string.palette_classic : R.string.palette_material);
        setChecked(switchAmoled, prefs.isAmoled());
        setChecked(switchBlink, prefs.isBlinkCursor());
        setChecked(switchKeepScreen, prefs.isKeepScreenOn());
        setChecked(switchExtraKeys, prefs.isExtraKeysVisible());
        setChecked(switchTurbo, prefs.isNetworkTurbo());
        int font = prefs.getFontSize();
        if (seekFont.getProgress() != font - 8) seekFont.setProgress(font - 8);
        updateFontPreview(font);
        fontPreview.setTextColor(ThemeManager.colorOnSurface(this));
        prefThemeValue.setTextColor(ThemeManager.colorPrimary(this));
        prefPaletteValue.setTextColor(ThemeManager.colorPrimary(this));
        aboutText.setTextColor(ThemeManager.colorOnSurfaceVariant(this));
        batteryStatus.setTextColor(ThemeManager.colorOnSurfaceVariant(this));
        refreshBatteryStatus();
    }

    private static void setChecked(MaterialSwitch sw, boolean value) {
        if (sw.isChecked() != value) sw.setChecked(value);
    }

    private void updateFontPreview(int sizeSp) {
        fontSizeValue.setText(sizeSp + " sp");
        fontPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
    }

    private int themeLabel(String mode) {
        if (Prefs.THEME_LIGHT.equals(mode)) return R.string.theme_light;
        if (Prefs.THEME_DARK.equals(mode)) return R.string.theme_dark;
        return R.string.theme_system;
    }

    private String themeModeFromIndex(int which) {
        if (which == 1) return Prefs.THEME_LIGHT;
        if (which == 2) return Prefs.THEME_DARK;
        return Prefs.THEME_SYSTEM;
    }

    private int themeIndex(String mode) {
        if (Prefs.THEME_LIGHT.equals(mode)) return 1;
        if (Prefs.THEME_DARK.equals(mode)) return 2;
        return 0;
    }

    private void pickTheme() {
        String[] labels = new String[]{
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        };
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pref_theme)
            .setSingleChoiceItems(labels, themeIndex(prefs.getThemeMode()), (dialog, which) -> {
                String mode = themeModeFromIndex(which);
                prefs.setThemeMode(mode);
                dialog.dismiss();
                WorminalApp.applyThemeMode(mode);
                recreate();
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private void pickPalette() {
        final String[] values = new String[]{Prefs.PALETTE_MATERIAL, Prefs.PALETTE_CLASSIC};
        String[] labels = new String[]{
            getString(R.string.palette_material),
            getString(R.string.palette_classic)
        };
        int checked = Prefs.PALETTE_CLASSIC.equals(prefs.getPalette()) ? 1 : 0;
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pref_palette)
            .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                prefs.setPalette(values[which]);
                dialog.dismiss();
                prefPaletteValue.setText(which == 1 ? R.string.palette_classic : R.string.palette_material);
                SessionManager.getInstance().refreshTerminalColors(this);
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private boolean isIgnoringBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void refreshBatteryStatus() {
        batteryStatus.setText(isIgnoringBatteryOptimizations()
            ? R.string.pref_battery_granted : R.string.pref_battery_denied);
    }

    private void showBatteryDialog() {
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.battery_dialog_title)
            .setMessage(R.string.battery_dialog_message)
            .setPositiveButton(R.string.battery_dialog_allow, (d, w) -> requestIgnoreBatteryOptimization())
            .setNegativeButton(R.string.battery_dialog_list, (d, w) -> openBatteryOptimizationSettings())
            .setNeutralButton(R.string.cancel, null)
            .show();
    }

    private void requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            openBatteryOptimizationSettings();
        }
    }

    private void openBatteryOptimizationSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
            startActivity(details);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.error_generic, Toast.LENGTH_SHORT).show();
        }
    }
}
