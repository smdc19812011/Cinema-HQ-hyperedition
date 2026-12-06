// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.view;

public abstract class Window {
    public abstract View getDecorView();
    public final WindowManager.LayoutParams getAttributes() { throw new UnsupportedOperationException("stub"); }
    public void setAttributes(WindowManager.LayoutParams a) { throw new UnsupportedOperationException("stub"); }
}
