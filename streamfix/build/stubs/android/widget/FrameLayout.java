// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.widget;

public class FrameLayout extends android.view.ViewGroup {
    public static class LayoutParams extends android.view.ViewGroup.MarginLayoutParams {
        public LayoutParams(int width, int height, int gravity) { super(width, height); }
    }
}
