package com.feurstagram.extension;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The PIN lock screen ({@link AppLock} is the storage and the trigger; this is only the
 * screen). Dark background, monospace, a row of diamonds standing in for digits \u2014 in
 * the spirit of a terminal login prompt rather than a phone's usual round PIN dots.
 *
 * <p>Two modes, chosen once at {@link #onCreate}, each a small state machine of its own:
 * <ul>
 *   <li><b>No PIN set yet</b>: asks for a new PIN, then asks again to confirm it matches,
 *       saves it, and finishes \u2014 nothing further to unlock this first time.</li>
 *   <li><b>A PIN is set</b>: asks for it; a correct entry unlocks and finishes; a wrong one
 *       clears the row and asks again, with no attempt limit or delay in this first
 *       version. Back is disabled here \u2014 there is nowhere this screen is meant to let
 *       you go around it.</li>
 * </ul>
 */
public final class LockActivity extends Activity {

    private static final int MIN_LENGTH = 4;
    private static final int MAX_LENGTH = 8;

    private enum Mode { SET_NEW, SET_CONFIRM, VERIFY }

    private Mode mode;
    private String firstEntry; // held in memory only, during SET_CONFIRM; never written anywhere
    private RhombusRow row;
    private TextView label;
    private TextView hint;
    private EditText input;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        mode = AppLock.isPinSet(this) ? Mode.VERIFY : Mode.SET_NEW;
        setContentView(buildView());
        refreshLabels();
        input.requestFocus();
        input.postDelayed(() -> {
            InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (keyboard != null && !isFinishing()) keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }, 200);
    }

    @Override
    public void onBackPressed() {
        if (mode == Mode.VERIFY) return; // consumed: no way past the lock but the right PIN
        super.onBackPressed(); // mid first-time setup: back cancels, app lock stays unset
    }

    // --- UI, built in code: this module carries no XML layout resources of its own ---------

    private View buildView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams columnParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(column, columnParams);

        label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setTypeface(Typeface.MONOSPACE);
        label.setTextSize(16);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        column.addView(label, wrap());

        row = new RhombusRow(this);
        LinearLayout.LayoutParams rowParams = wrap();
        rowParams.topMargin = dp(28);
        rowParams.bottomMargin = dp(18);
        column.addView(row, rowParams);

        hint = new TextView(this);
        hint.setTextColor(0xFF808080);
        hint.setTypeface(Typeface.MONOSPACE);
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        column.addView(hint, wrap());

        // The real input surface: invisible on purpose (0x0, no background, no cursor of its
        // own) so the diamonds above are the only thing read as "the PIN field", while the
        // system keyboard it pulls up behaves exactly as it would for a visible one.
        input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setBackground(null);
        input.setTextColor(Color.TRANSPARENT);
        input.setCursorVisible(false);
        root.addView(input, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (s.length() > MAX_LENGTH) {
                    input.setText(s.subSequence(0, MAX_LENGTH));
                    input.setSelection(MAX_LENGTH);
                    return;
                }
                row.setFilled(s.length());
            }

            @Override public void afterTextChanged(Editable s) {}
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            submit();
            return true;
        });

        Button submitButton = new Button(this);
        submitButton.setText("Continue");
        submitButton.setOnClickListener(v -> submit());
        LinearLayout.LayoutParams submitParams = wrap();
        submitParams.topMargin = dp(20);
        column.addView(submitButton, submitParams);

        root.setOnClickListener(v -> {
            input.requestFocus();
            InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (keyboard != null) keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
        return root;
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    // --- The state machine ------------------------------------------------------------------

    private void refreshLabels() {
        label.setText("Messengram");
        switch (mode) {
            case SET_NEW:
                hint.setText("set a pin (" + MIN_LENGTH + "-" + MAX_LENGTH + " digits)");
                break;
            case SET_CONFIRM:
                hint.setText("enter it again to confirm");
                break;
            case VERIFY:
            default:
                hint.setText("pin");
                break;
        }
    }

    /** Called when the keyboard's own "done"/enter action fires; a short PIN just keeps going. */
    private void submit() {
        String value = input.getText().toString();
        if (value.length() < MIN_LENGTH) return; // not an error state, just not done typing

        switch (mode) {
            case SET_NEW:
                firstEntry = value;
                clearInput();
                mode = Mode.SET_CONFIRM;
                refreshLabels();
                break;

            case SET_CONFIRM:
                if (value.equals(firstEntry)) {
                    firstEntry = null;
                    if (AppLock.setPin(this, value)) {
                        finish();
                    } else {
                        // the keystore refused the key: nothing was saved, try again from the start
                        mode = Mode.SET_NEW;
                        refreshLabels();
                    }
                } else {
                    mode = Mode.SET_NEW;
                    firstEntry = null;
                    refreshLabels();
                }
                clearInput();
                break;

            case VERIFY:
                if (AppLock.verify(this, value)) {
                    AppLock.unlock();
                    finish();
                } else {
                    clearInput();
                }
                break;
        }
    }

    private void clearInput() {
        input.setText("");
        row.setFilled(0);
    }

    // --- The diamonds ------------------------------------------------------------------------

    /** Draws up to {@link #MAX_LENGTH} rhombi in a row; the first {@code filled} are solid. */
    private static final class RhombusRow extends View {
        private static final int SIZE_DP = 14;
        private static final int GAP_DP = 10;

        private int filled;
        private final Paint filledPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path diamond = new android.graphics.Path();

        RhombusRow(android.content.Context context) {
            super(context);
            filledPaint.setColor(Color.WHITE);
            filledPaint.setStyle(Paint.Style.FILL);
            outlinePaint.setColor(0xFF4D4D4D);
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(dp(context, 1.5f));
        }

        void setFilled(int count) {
            filled = Math.max(0, count);
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int size = dp(getContext(), SIZE_DP);
            int gap = dp(getContext(), GAP_DP);
            int slots = Math.max(filled, MIN_LENGTH);
            int width = slots * size + (slots - 1) * gap;
            setMeasuredDimension(width, size);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            int size = dp(getContext(), SIZE_DP);
            int gap = dp(getContext(), GAP_DP);
            int slots = Math.max(filled, MIN_LENGTH);
            int half = size / 2;
            for (int i = 0; i < slots; i++) {
                int cx = i * (size + gap) + half;
                int cy = getHeight() / 2;
                diamond.reset();
                diamond.moveTo(cx, cy - half);
                diamond.lineTo(cx + half, cy);
                diamond.lineTo(cx, cy + half);
                diamond.lineTo(cx - half, cy);
                diamond.close();
                canvas.drawPath(diamond, i < filled ? filledPaint : outlinePaint);
            }
        }

        private static int dp(android.content.Context context, float value) {
            return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
        }
    }
}
