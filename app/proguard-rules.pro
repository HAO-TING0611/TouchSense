# Kotlin splits classes such as StringsKt into parts that extend each other and are only visible in their own package.
# R8 (AGP 9.4.1) moved one part out of the package, and the app crashed at startup with an IllegalAccessError.
# Parts that keep their names stay together.
-keep,allowshrinking,allowoptimization class kotlin.**Kt
-keep,allowshrinking,allowoptimization class kotlin.**Kt__*
-keep,allowshrinking,allowoptimization class kotlinx.**Kt
-keep,allowshrinking,allowoptimization class kotlinx.**Kt__*
