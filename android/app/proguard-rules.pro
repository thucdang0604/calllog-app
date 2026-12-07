# Flutter / AndroidX / app entry points
-keep class androidx.annotation.Keep { *; }
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <fields>;
}
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <methods>;
}

# Keep plugin bridge class & its callbacks intact
-keep class com.example.call_log_manager.CallLogManagerPlugin { *; }
-keep class com.example.call_log_manager.AppSettingsStore { *; }
-keep enum com.example.call_log_manager.BarcodeScanOutcome { *; }

# ML Kit pulls firebase-components:16.1.0 whose consumer rule omits `<init>()`.
# Under AGP 8+/9+ R8 full mode, that strips default constructors of ML Kit registrars
# (BarcodeRegistrar, TextRegistrar, VisionCommonRegistrar, CommonComponentRegistrar),
# silently breaking barcode/QR scanning and bill OCR in release APKs.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
    java.util.List getComponents();
}
-keep interface com.google.firebase.components.ComponentRegistrar {
    java.util.List getComponents();
}

# Defensive: preserve no-arg constructors on DynamiteApi entry points (ML Kit bundled creators)
-keep @com.google.android.gms.common.util.DynamiteApi public class * {
    public <init>();
    public <fields>;
    public <methods>;
}
