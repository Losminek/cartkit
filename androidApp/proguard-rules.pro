# nativeClassInit looks up this callback by name and JVM descriptor.
-keep class com.googlecode.tesseract.android.TessBaseAPI {
    protected void onProgressValues(int, int, int, int, int, int, int, int, int);
}
