// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.view;

public abstract class ViewGroup extends View implements ViewParent {
    public static class LayoutParams {
        public static final int WRAP_CONTENT = -2;
        public LayoutParams(int width, int height) { throw new UnsupportedOperationException("stub"); }
    }

    public static class MarginLayoutParams extends LayoutParams {
        public int leftMargin;
        public int topMargin;
        public MarginLayoutParams(int width, int height) { super(width, height); }
    }

    public void addView(View child, LayoutParams params) { throw new UnsupportedOperationException("stub"); }
    public void removeView(View view) { throw new UnsupportedOperationException("stub"); }
}
