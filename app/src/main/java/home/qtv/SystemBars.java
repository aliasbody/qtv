package home.qtv;

import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/**
 * Keeps a screen's content clear of the status bar, the navigation bar and any display cutout.
 *
 * <p>From Android 15, an app that targets API 35 or later is drawn edge to edge: under those bars, which become
 * transparent. {@link #pad(View)} adds the bars' size to the root view's own padding, so the screen's background
 * still fills the whole display while its content stays clear. On Android 14 and older the window already sits
 * between the bars, the insets the view receives are zero, and nothing changes. The player is full screen and does
 * not use this.
 */
final class SystemBars {
    private SystemBars() { }

    /** Pads `root` by the system bars and cutout, on top of the padding it already has; follows later changes. */
    @SuppressWarnings("deprecation")   // getSystemWindowInset*: the only API before Android 11
    static void pad(View root) {
        final int left = root.getPaddingLeft(), top = root.getPaddingTop(),
                right = root.getPaddingRight(), bottom = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                l = i.left; t = i.top; r = i.right; b = i.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft(); t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight(); b = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(left + l, top + t, right + r, bottom + b);
            return insets;
        });
        root.requestApplyInsets();
    }
}
