buildscript {
    dependencies {
        // AGP 9.5 bundles KGP 2.2.10 for built-in Kotlin; align it with the Kotlin 2.5 libraries we use.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
