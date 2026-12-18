plugins {
    id("base-config")
    alias(libs.plugins.kotlinx.benchmark)
    alias(libs.plugins.kotlinx.allopen)
}

kotlin {
    jvm()
    js {
        nodejs()
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":utils"))
                implementation(project(":rdf"))
                implementation(libs.kotlinx.benchmark)

                // also adding types from the runtime we want to benchmark
                implementation(project(":sparql:runtime"))
            }
        }
    }
}

benchmark {
    targets {
        register("jvm")
        register("js")
    }
    configurations {
        // `./gradlew :testing:bench:microbench:jvmConcurrentListBenchmark`
        register("concurrentList") {
            include("ConcurrentListBenchmark")
            warmups = 3
            iterations = 5
            iterationTime = 1
            iterationTimeUnit = "s"
            mode = "avgt"
            outputTimeUnit = "ms"
        }
    }
}

allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}
