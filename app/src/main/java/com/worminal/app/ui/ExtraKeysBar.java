package com.worminal.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import com.google.android.material.button.MaterialButton;
import com.termux.terminal.KeyHandler;
import com.termux.view.TerminalView;
import com.worminal.app.R;
import com.worminal.app.util.ThemeManager;

import java.util.EnumMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class ExtraKeysBar {

    public interface Host {
        void onKeyboardToggle();
    }

    private enum Mod { CTRL, ALT, FN, SHIFT }

    private static final class ModState {
        boolean active;
        boolean locked;

        void toggle() {
            if (locked) {
                locked = false;
                active = false;
            } else {
                active = !active;
            }
        }

        void toggleLock() {
            if (locked) {
                locked = false;
                active = false;
            } else {
                locked = true;
                active = true;
            }
        }

        boolean consumeOneShot() {
            if (active && !locked) {
                active = false;
                return true;
            }
            return false;
        }

        void clear() {
            active = false;
            locked = false;
        }
    }

    private final Context context;
    private final LinearLayout container;
    private final TerminalView terminalView;
    private final Host host;
    private final Map<Mod, ModState> states = new EnumMap<>(Mod.class);
    private final Map<Mod, MaterialButton> modButtons = new EnumMap<>(Mod.class);
    private final List<MaterialButton> buttons = new ArrayList<>();
    private LinearLayout row;
    private final int padH;
    private final int padV;

    public ExtraKeysBar(Context context, LinearLayout container, TerminalView terminalView, Host host) {
        this.context = context;
        this.container = container;
        this.terminalView = terminalView;
        this.host = host;
        for (Mod m : Mod.values()) states.put(m, new ModState());
        padH = dp(1);
        padV = dp(4);
        build();
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
            context.getResources().getDisplayMetrics()));
    }

    private void build() {
        container.removeAllViews();
        modButtons.clear();
        buttons.clear();
        newRow();
        addKey(context.getString(R.string.key_esc), KeyEvent.KEYCODE_ESCAPE);
        addText(R.string.key_slash, "/");
        addText(R.string.key_dash, "-");
        addText(R.string.key_pipe, "|");
        addKey(context.getString(R.string.key_home), KeyEvent.KEYCODE_MOVE_HOME);
        addKey(context.getString(R.string.key_up), KeyEvent.KEYCODE_DPAD_UP);
        addKey(context.getString(R.string.key_end), KeyEvent.KEYCODE_MOVE_END);
        addKey(context.getString(R.string.key_pgup), KeyEvent.KEYCODE_PAGE_UP);
        newRow();
        addKey(context.getString(R.string.key_tab), KeyEvent.KEYCODE_TAB);
        addModifier(R.string.key_ctrl, Mod.CTRL);
        addModifier(R.string.key_alt, Mod.ALT);
        addKey(context.getString(R.string.key_left), KeyEvent.KEYCODE_DPAD_LEFT);
        addKey(context.getString(R.string.key_down), KeyEvent.KEYCODE_DPAD_DOWN);
        addKey(context.getString(R.string.key_right), KeyEvent.KEYCODE_DPAD_RIGHT);
        addKey(context.getString(R.string.key_pgdn), KeyEvent.KEYCODE_PAGE_DOWN);
        MaterialButton keyboard = makeButton("");
        keyboard.setIconResource(R.drawable.ic_keyboard);
        keyboard.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        keyboard.setIconPadding(0);
        keyboard.setContentDescription(context.getString(R.string.keyboard));
        keyboard.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            host.onKeyboardToggle();
        });
        row.addView(keyboard);
        newRow();
        addModifier(R.string.key_fn, Mod.FN);
        addModifier(R.string.key_shift, Mod.SHIFT);
        addKey(context.getString(R.string.key_ins), KeyEvent.KEYCODE_INSERT);
        addKey(context.getString(R.string.key_del), KeyEvent.KEYCODE_FORWARD_DEL);
        refreshTheme();
    }

    private void newRow() {
        row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        container.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addText(int label, String value) {
        MaterialButton button = makeButton(context.getString(label));
        button.setOnClickListener(v -> {
            if (terminalView.mTermSession != null) {
                terminalView.mTermSession.write((isAltActive() ? "\u001b" : "") + value);
            }
            consumeOneShot();
        });
        row.addView(button);
    }

    private void addModifier(int labelRes, Mod mod) {
        MaterialButton button = makeButton(context.getString(labelRes));
        button.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            states.get(mod).toggle();
            updateModifierButton(mod);
        });
        button.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            states.get(mod).toggleLock();
            updateModifierButton(mod);
            return true;
        });
        modButtons.put(mod, button);
        row.addView(button);
    }

    private void addKey(String label, int keyCode) {
        MaterialButton button = makeButton(label);
        button.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            sendKey(keyCode);
        });
        row.addView(button);
    }

    private MaterialButton makeButton(String label) {
        MaterialButton button = new MaterialButton(context, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setSingleLine(true);
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(button, 8, 12, 1,
            TypedValue.COMPLEX_UNIT_SP);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setPadding(padH, padV, padH, padV);
        button.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, dp(40), 1f);
        lp.setMarginEnd(dp(2));
        button.setLayoutParams(lp);
        buttons.add(button);
        return button;
    }

    private void updateModifierButton(Mod mod) {
        MaterialButton button = modButtons.get(mod);
        if (button == null) return;
        ModState state = states.get(mod);
        int bg;
        int fg;
        if (state.active) {
            bg = ThemeManager.colorPrimary(context);
            fg = ThemeManager.colorOnPrimary(context);
            button.setStrokeWidth(0);
        } else {
            bg = ThemeManager.colorSurfaceContainerHigh(context);
            fg = ThemeManager.colorOnSurface(context);
            button.setStrokeWidth(dp(1));
            button.setStrokeColor(ColorStateList.valueOf(ThemeManager.colorOutlineVariant(context)));
        }
        button.setBackgroundTintList(ColorStateList.valueOf(bg));
        button.setTextColor(fg);
        button.setSelected(state.active);
    }

    public void refreshTheme() {
        for (Mod mod : Mod.values()) updateModifierButton(mod);
        int normalBg = ThemeManager.colorSurfaceContainerHigh(context);
        int normalFg = ThemeManager.colorOnSurface(context);
        int stroke = ThemeManager.colorOutlineVariant(context);
        for (MaterialButton button : buttons) {
            boolean isModifier = false;
            for (MaterialButton modButton : modButtons.values()) {
                if (modButton == button) {
                    isModifier = true;
                    break;
                }
            }
            if (isModifier) continue;
            button.setBackgroundTintList(ColorStateList.valueOf(normalBg));
            button.setTextColor(normalFg);
            button.setIconTint(ColorStateList.valueOf(normalFg));
            button.setStrokeWidth(dp(1));
            button.setStrokeColor(ColorStateList.valueOf(stroke));
        }
    }

    public boolean isCtrlActive() {
        return states.get(Mod.CTRL).active;
    }

    public boolean isAltActive() {
        return states.get(Mod.ALT).active;
    }

    public boolean isFnActive() {
        return states.get(Mod.FN).active;
    }

    public boolean isShiftActive() {
        return states.get(Mod.SHIFT).active;
    }

    public boolean isAltLocked() {
        return states.get(Mod.ALT).locked;
    }

    /* Locked modifiers survive key presses. */
    public void consumeOneShot() {
        for (Mod mod : Mod.values()) {
            if (states.get(mod).consumeOneShot()) {
                updateModifierButton(mod);
            }
        }
    }

    public void consumeFnOneShot() {
        if (states.get(Mod.FN).consumeOneShot()) updateModifierButton(Mod.FN);
    }

    public void consumeShiftOneShot() {
        if (states.get(Mod.SHIFT).consumeOneShot()) updateModifierButton(Mod.SHIFT);
    }

    public void clearAll() {
        for (Mod mod : Mod.values()) {
            states.get(mod).clear();
            updateModifierButton(mod);
        }
    }

    private void sendKey(int keyCode) {
        int keyMod = 0;
        if (isCtrlActive()) keyMod |= KeyHandler.KEYMOD_CTRL;
        if (isAltActive()) keyMod |= KeyHandler.KEYMOD_ALT;
        if (isShiftActive()) keyMod |= KeyHandler.KEYMOD_SHIFT;
        try {
            if (terminalView.mEmulator != null) {
                terminalView.handleKeyCode(keyCode, keyMod);
            }
        } catch (Throwable ignored) {
        }
        consumeOneShot();
    }
}
