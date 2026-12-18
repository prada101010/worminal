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
import java.util.Map;

/**
 * Termux-style extra keys row with one-shot (tap) and locked (long-press) CTRL / ALT / FN / SHIFT
 * modifiers.
 */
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
    private final int padH;
    private final int padV;

    public ExtraKeysBar(Context context, LinearLayout container, TerminalView terminalView, Host host) {
        this.context = context;
        this.container = container;
        this.terminalView = terminalView;
        this.host = host;
        for (Mod m : Mod.values()) states.put(m, new ModState());
        padH = dp(9);
        padV = dp(6);
        build();
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
            context.getResources().getDisplayMetrics()));
    }

    private void build() {
        container.removeAllViews();
        modButtons.clear();
        // Build order: ESC, CTRL, ALT, FN, SHIFT, then regular keys.
        addKey(context.getString(R.string.key_esc), KeyEvent.KEYCODE_ESCAPE);
        addModifier(R.string.key_ctrl, Mod.CTRL);
        addModifier(R.string.key_alt, Mod.ALT);
        addModifier(R.string.key_fn, Mod.FN);
        addModifier(R.string.key_shift, Mod.SHIFT);
        addKey(context.getString(R.string.key_tab), KeyEvent.KEYCODE_TAB);
        addKey(context.getString(R.string.key_home), KeyEvent.KEYCODE_MOVE_HOME);
        addKey(context.getString(R.string.key_up), KeyEvent.KEYCODE_DPAD_UP);
        addKey(context.getString(R.string.key_end), KeyEvent.KEYCODE_MOVE_END);
        addKey(context.getString(R.string.key_pgup), KeyEvent.KEYCODE_PAGE_UP);
        addKey(context.getString(R.string.key_left), KeyEvent.KEYCODE_DPAD_LEFT);
        addKey(context.getString(R.string.key_down), KeyEvent.KEYCODE_DPAD_DOWN);
        addKey(context.getString(R.string.key_right), KeyEvent.KEYCODE_DPAD_RIGHT);
        addKey(context.getString(R.string.key_pgdn), KeyEvent.KEYCODE_PAGE_DOWN);
        addKey(context.getString(R.string.key_ins), KeyEvent.KEYCODE_INSERT);
        addKey(context.getString(R.string.key_del), KeyEvent.KEYCODE_FORWARD_DEL);
        MaterialButton keyboard = makeButton(context.getString(R.string.keyboard));
        keyboard.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            host.onKeyboardToggle();
        });
        container.addView(keyboard);
        refreshTheme();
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
        container.addView(button);
    }

    private void addKey(String label, int keyCode) {
        MaterialButton button = makeButton(label);
        button.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            sendKey(keyCode);
        });
        container.addView(button);
    }

    private MaterialButton makeButton(String label) {
        MaterialButton button = new MaterialButton(context, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setSingleLine(true);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setInsetLeft(0);
        button.setInsetRight(0);
        button.setPadding(padH, padV, padH, padV);
        button.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(4));
        button.setLayoutParams(lp);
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
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (!(child instanceof MaterialButton)) continue;
            MaterialButton button = (MaterialButton) child;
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

    /** Clears any one-shot (non-locked) modifiers after a key was processed. */
    public void consumeOneShot() {
        boolean changed = false;
        for (Mod mod : Mod.values()) {
            if (states.get(mod).consumeOneShot()) {
                updateModifierButton(mod);
                changed = true;
            }
        }
        if (changed) {
            // no-op, kept for clarity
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
