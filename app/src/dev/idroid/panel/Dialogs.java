// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.widget.Button;

/**
 * The single entry point for the app's alert dialogs. On F18droid the dialog theme follows
 * the user's selected appearance: the dark {@code Idroid.Dialog} by default, or
 * {@code F18.Light.Dialog} under the light green theme. The full-screen {@code Panel} theme
 * uses the same dark dialog theme as its default.
 *
 * <p>Button colour is only available after {@code show()}; destructive confirmations call
 * {@link #danger(AlertDialog)} (or {@link #tint} for another button) on the shown dialog.
 */
final class Dialogs {
    private Dialogs() {
    }

    static AlertDialog.Builder builder(Context context) {
        int theme = context instanceof Activity
                ? Ui.dialogTheme((Activity) context) : R.style.Idroid_Dialog;
        return new AlertDialog.Builder(context, theme);
    }

    /** Colour the positive button for an action that deletes data or stops a running system. */
    static AlertDialog danger(AlertDialog dialog) {
        if (dialog == null) return null;
        boolean light = dialog.getContext() instanceof Activity
                && Ui.lightTheme((Activity) dialog.getContext());
        return tint(dialog, DialogInterface.BUTTON_POSITIVE,
                light ? R.color.light_error : R.color.error);
    }

    /** Recolour one of the dialog's buttons, e.g. a neutral "clear" action. */
    static AlertDialog tint(AlertDialog dialog, int whichButton, int colorRes) {
        if (dialog == null) return null;
        Button button = dialog.getButton(whichButton);
        if (button != null) button.setTextColor(dialog.getContext().getColor(colorRes));
        return dialog;
    }
}
