// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.widget;

public class TextView extends android.view.View {
    public TextView(android.content.Context c) { super(c); }
    public void setSingleLine(boolean s) { throw new UnsupportedOperationException("stub"); }
    public void setText(CharSequence t) { throw new UnsupportedOperationException("stub"); }
    public void setTextColor(int c) { throw new UnsupportedOperationException("stub"); }
    public void setTextSize(float sp) { throw new UnsupportedOperationException("stub"); }
    public void setTypeface(android.graphics.Typeface t) { throw new UnsupportedOperationException("stub"); }
}
