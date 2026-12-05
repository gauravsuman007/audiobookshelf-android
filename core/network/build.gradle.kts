plugins { alias(libs.plugins.kotlin.jvm); alias(libs.plugins.kotlin.serialization) }
kotlin { jvmToolchain(21) }
dependencies {
    api(project(":core:model"))
    api(libs.okhttp); api(libs.coroutines.core)
    implementation(libs.ktor.core); implementation(libs.ktor.okhttp)
    testImplementation(libs.junit); testImplementation(libs.coroutines.test); testImplementation(libs.mockwebserver)
}
