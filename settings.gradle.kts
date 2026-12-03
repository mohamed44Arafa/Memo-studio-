pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // (Build 60: sherpa-onnx مش على Maven Central — بيتنشر على JitPack،
        // ومحصور هنا في جروب k2-fsa بس عشان مفيش حاجة تانية تتسحب منه.)
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.k2-fsa") }
        }
    }
}
rootProject.name = "memo-voice-studio"
include(":app")
