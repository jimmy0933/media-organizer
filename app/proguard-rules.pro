# 只移除沒用到的程式碼，不改名稱：診斷記錄和閃退記錄才看得懂
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# TensorFlow Lite 的原生元件會以名稱呼叫 Java 端
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
