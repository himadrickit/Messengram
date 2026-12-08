package com.feurstagram.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

/** Local App Lock controls, opened by long-pressing the DM settings button. */
final class AppLockSettings {
    private AppLockSettings() {}

    static void show(View source) {
        Activity activity = Activities.forView(source);
        if (!Activities.hasWindow(activity)) return;
        if (!AppLock.isStarted()) {
            Toast.makeText(activity, "App Lock patch is not active", Toast.LENGTH_LONG).show();
            return;
        }
        if (!AppLock.isPinSet(activity)) {
            new AlertDialog.Builder(activity)
                .setTitle("App Lock")
                .setMessage("App Lock is off. Choose a 4–8 digit PIN to enable it. " +
                    "If you forget it, you may need to clear the app's data or reinstall.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Set PIN", (dialog, which) -> startSetup(activity))
                .show();
        } else {
            new AlertDialog.Builder(activity)
                .setTitle("App Lock")
                .setMessage("App Lock is on. To change your PIN, turn it off and set a new one.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Turn off", (dialog, which) -> confirmDisable(activity))
                .show();
        }
    }

    private static void startSetup(Activity activity) {
        // Do not expose setup when its manifest patch is absent, or when already enabled.
        if (AppLock.isPinSet(activity)) return;
        Intent intent = new Intent(activity, LockActivity.class);
        if (intent.resolveActivity(activity.getPackageManager()) == null) {
            Toast.makeText(activity, "App Lock activity is not installed", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            activity.startActivity(intent);
        } catch (RuntimeException error) {
            Toast.makeText(activity, "Unable to open App Lock setup", Toast.LENGTH_LONG).show();
        }
    }

    private static void confirmDisable(Activity activity) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setHint("Current PIN");
        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle("Turn off App Lock")
            .setMessage("Enter your current PIN to turn off App Lock.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Turn off", null)
            .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v -> {
                if (!AppLock.verify(activity, input.getText().toString())) {
                    input.setText("");
                    input.setError("Incorrect PIN or keystore unavailable");
                    return;
                }
                AppLock.clearPin(activity);
                if (AppLock.isPinSet(activity)) {
                    input.setError("Could not turn off App Lock");
                    return;
                }
                dialog.dismiss();
                Toast.makeText(activity, "App Lock is off", Toast.LENGTH_SHORT).show();
            }));
        dialog.show();
    }
}
