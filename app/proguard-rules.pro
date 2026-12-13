# KJB release shrinking rules.
#
# The activity and the notification listener are referenced from the manifest, which AGP
# keeps automatically. kotlinx.serialization, DataStore, coroutines and Compose ship their
# own consumer rules. The AI (ONNX Runtime's QNN and its reflection) is in the AI add-on, with its
# own rules (ai-addon/proguard-rules.pro).
#
# Add -keep rules here when a change loads classes by name.

# The sound analysis (sound/) runs ONNX Runtime on the CPU. Its JNI library finds its Java classes by
# name (OnnxTensor, OrtSession, OrtException...), but the AAR's consumer rules only keep its
# telemetry classes: the same rule as the AI add-on's.
-keep class ai.onnxruntime.** { *; }

# The home-screen widgets' buttons (widget/Widgets.kt): Glance makes each ActionCallback by its name with
# getDeclaredConstructor().newInstance(), which R8 cannot see. Glance's own rule keeps the classes' names only, so
# without this R8 removed the constructors and every widget tap failed (3.0.2 to 3.0.4). assembleRelease checks the
# APK for them (checkReleaseWidgetCallbacks in app/build.gradle.kts).
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }

# The reader's PDF text (reading/PdfText.kt): PdfBox-Android decodes JPEG 2000 images only through the optional
# com.gemalto.jp2 decoder, which KJB does not ship; reading text never decodes an image.
-dontwarn com.gemalto.jp2.**
