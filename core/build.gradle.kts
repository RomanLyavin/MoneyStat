plugins {
    kotlin("multiplatform")
}

kotlin {
    jvm()

    js {
        nodejs()
        browser()
        binaries.library()
    }

    sourceSets {
        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
