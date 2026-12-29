# ProGuard / R8 rules for Navil Android release builds.

# osmdroid uses reflection for tile sources and providers.
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

# Keep model/data classes used in JSON/SharedPreferences serialization.
-keep class com.navil.android.model.** { *; }
-keep class com.navil.android.data.RecordedTrackPoint { *; }
-keep class com.navil.android.data.TripRecord { *; }
-keep class com.navil.android.data.SavedPlacesModel { *; }

# Keep custom views referenced from XML layouts.
-keepclassmembers class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
