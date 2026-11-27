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

# 攻击报告 P1-3：R8 强化。默认两字母类名太容易人工定位安全逻辑，
# 换成随机长标识符字典，让「哪段是验签 / 证书校验」需要逐类阅读。
# 不使用 -repackageclasses ''：它会把全部类压进默认包，Compose 与资源引用
# 的兼容性需要真机验证，当前无法验证，故保留包结构不动。
-allowaccessmodification
-obfuscationdictionary ../tools/proguard-dictionary.txt
-classobfuscationdictionary ../tools/proguard-dictionary.txt
-packageobfuscationdictionary ../tools/proguard-dictionary.txt