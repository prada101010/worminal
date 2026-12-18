package com.worminal.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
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

    public ExtraKeysBar(Context context, LinearLayout container, TerminalView terminalView, Host host) {
        this.context = context;
        this.container = container;
        this.terminalView = terminalView;
        this.host = host;
        for (Mod m : Mod.values()) states.put(m, new ModState());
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
        addKey(context.getString(R.string.key_home), KeyEvent.KEYCODE_MOVE_HOME);
        addKey(context.getString(R.string.key_up), KeyEvent.KEYCODE_DPAD_UP);
        addKey(context.getString(R.string.key_end), KeyEvent.KEYCODE_MOVE_END);
        addKey(context.getString(R.string.key_pgup), KeyEvent.KEYCODE_PAGE_UP);
        addKey(context.getString(R.string.key_del), KeyEvent.KEYCODE_FORWARD_DEL);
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
        keyboard.setIconSize(dp(20));
        keyboard.setContentDescription(context.getString(R.string.action_toggle_keyboard));
        keyboard.setOnClickListener(v -> {
            host.onKeyboardToggle();
        });
        row.addView(keyboard);
        sizeKeys();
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
        int description = 0;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: description = R.string.key_up_description; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: description = R.string.key_down_description; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: description = R.string.key_left_description; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: description = R.string.key_right_description; break;
            case KeyEvent.KEYCODE_PAGE_UP: description = R.string.key_page_up_description; break;
            case KeyEvent.KEYCODE_PAGE_DOWN: description = R.string.key_page_down_description; break;
        }
        if (description != 0) button.setContentDescription(context.getString(description));
        if (keyCode >= KeyEvent.KEYCODE_DPAD_UP && keyCode <= KeyEvent.KEYCODE_DPAD_RIGHT) {
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        }
        button.setOnClickListener(v -> {
            sendKey(keyCode);
        });
        row.addView(button);
    }

    private MaterialButton makeButton(String label) {
        MaterialButton button = new MaterialButton(context, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setLetterSpacing(0.02f);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setStateListAnimator(null);
        button.setElevation(0);
        button.setCornerRadius(dp(8));
        button.setStrokeWidth(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setInsetTop(dp(3));
        button.setInsetBottom(dp(3));
        button.setPadding(dp(2), 0, dp(2), 0);
        button.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, dp(48), 1f);
        button.setLayoutParams(lp);
        buttons.add(button);
        return button;
    }

    private void sizeKeys() {
        int width = dp(44);
        int height = dp(48);
        for (MaterialButton button : buttons) {
            width = Math.max(width, (int) Math.ceil(button.getPaint().measureText(button.getText().toString())) + dp(12));
            Paint.FontMetrics metrics = button.getPaint().getFontMetrics();
            height = Math.max(height, (int) Math.ceil(metrics.bottom - metrics.top) + dp(16));
        }
        /* Large system fonts scroll horizontally instead of shrinking the labels. */
        container.setMinimumWidth(width * 8 + container.getPaddingLeft() + container.getPaddingRight());
        for (MaterialButton button : buttons) {
            button.getLayoutParams().height = height;
        }
    }

    private ColorStateList interactionColors(int normal, int feedback) {
        return new ColorStateList(new int[][] {
            {android.R.attr.state_pressed}, {android.R.attr.state_focused},
            {android.R.attr.state_hovered}, {}
        }, new int[] {feedback, feedback, feedback, normal});
    }

    private void styleKey(MaterialButton button, boolean active) {
        int foreground = active ? ThemeManager.colorOnPrimary(context) : ThemeManager.colorOnSurface(context);
        int feedbackForeground = active ? foreground : ThemeManager.colorOnPrimaryContainer(context);
        int background = active ? ThemeManager.colorPrimary(context) : Color.TRANSPARENT;
        int feedbackBackground = active ? background : ThemeManager.colorPrimaryContainer(context);
        button.setBackgroundTintList(interactionColors(background, feedbackBackground));
        button.setTextColor(interactionColors(foreground, feedbackForeground));
        button.setIconTint(interactionColors(foreground, feedbackForeground));
        button.setRippleColor(ColorStateList.valueOf(Color.TRANSPARENT));
    }

    private void updateModifierButton(Mod mod) {
        MaterialButton button = modButtons.get(mod);
        if (button == null) return;
        ModState state = states.get(mod);
        styleKey(button, state.active);
        button.setSelected(state.active);
        button.setPaintFlags(state.locked ? button.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG
            : button.getPaintFlags() & ~Paint.UNDERLINE_TEXT_FLAG);
        androidx.core.view.ViewCompat.setStateDescription(button, context.getString(state.locked
            ? R.string.key_state_locked : state.active ? R.string.key_state_once : R.string.key_state_off));
    }

    public void refreshTheme() {
        for (Mod mod : Mod.values()) updateModifierButton(mod);
        for (MaterialButton button : buttons) {
            boolean isModifier = false;
            for (MaterialButton modButton : modButtons.values()) {
                if (modButton == button) {
                    isModifier = true;
                    break;
                }
            }
            if (isModifier) continue;
            styleKey(button, false);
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
