# 应用无反射、无序列化框架，默认规则即可完整剥离无用代码。
# 保留行号便于崩溃日志定位，不保留源码文件名。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 打包时不保留任何调试信息中的绝对路径
-dontwarn org.json.**
