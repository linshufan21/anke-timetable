# 保留课表数据模型（自有 JSON 编解码，字段名靠 Kotlin 反射生成，混淆后仍需稳定）
-keep class dev.chronotable.core.model.** { *; }

# 便于崩溃栈定位
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# WebView 的 JS 接口是通过 evaluateJavascript 调用的，不涉及 addJavascriptInterface，
# 因此不需要额外的 keep 规则；这里显式标注以免日后误加接口时被混淆掉。
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}