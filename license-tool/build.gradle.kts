plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("com.barberflow.licensetool.MainKt")
}

dependencies {
    implementation(project(":licensing-core"))
    testImplementation("junit:junit:4.13.2")
}
