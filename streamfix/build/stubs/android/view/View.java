// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.view;

public class View {
    public static final int IMPORTANT_FOR_ACCESSIBILITY_NO = 2;
    public View(android.content.Context c) { throw new UnsupportedOperationException("stub"); }
    View() { }
    public void setAlpha(float a) { throw new UnsupportedOperationException("stub"); }
    public void setEnabled(boolean e) { throw new UnsupportedOperationException("stub"); }
    public void setBackgroundColor(int c) { throw new UnsupportedOperationException("stub"); }
    public void setPadding(int l, int t, int r, int b) { throw new UnsupportedOperationException("stub"); }
    public void setFocusable(boolean f) { throw new UnsupportedOperationException("stub"); }
    public void setImportantForAccessibility(int m) { throw new UnsupportedOperationException("stub"); }
    public boolean isAttachedToWindow() { throw new UnsupportedOperationException("stub"); }
    public ViewParent getParent() { throw new UnsupportedOperationException("stub"); }
    public Display getDisplay() { throw new UnsupportedOperationException("stub"); }
}
