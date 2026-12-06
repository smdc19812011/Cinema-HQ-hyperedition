package android.content;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public interface DialogInterface {
    interface OnClickListener { void onClick(DialogInterface dialog, int which); }
    void dismiss();
}
