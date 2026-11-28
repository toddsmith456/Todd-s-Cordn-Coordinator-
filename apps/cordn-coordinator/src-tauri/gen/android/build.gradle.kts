buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools.build:gradle:8.11.0")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.25")
    }
}

allprojects {
    repositories {
        google()
        // Google's Maven Central mirror avoids CI's shared-IP Maven Central
        // throttling for Robolectric's large test-only runtime artifacts.
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2")
            content { includeGroup("org.robolectric") }
        }
        mavenCentral()
    }
}

tasks.register("clean").configure {
    delete("build")
}

