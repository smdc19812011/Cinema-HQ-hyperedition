// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.view;

public interface WindowManager {
    class LayoutParams extends ViewGroup.LayoutParams {
        public int preferredDisplayModeId;
        public LayoutParams() { super(-1, -1); }
    }
}
