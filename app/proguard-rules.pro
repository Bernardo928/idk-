# JNI entry points
-keep class app.localllm.engine.LlamaNative { native <methods>; }
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class ** { *** Companion; *** serializer(...); }

# Anthropic SDK: OpenTelemetry references an annotation-only class that is not shipped.
-dontwarn com.google.auto.value.AutoValue
