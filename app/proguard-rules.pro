# Власний код застосунку не чіпаємо: протокол, серіалізація й відображення працюють по іменах
-keep class com.ecosystem.continuity.** { *; }
-keepattributes *Annotation*, InnerClasses, Signature
-dontwarn org.slf4j.**
