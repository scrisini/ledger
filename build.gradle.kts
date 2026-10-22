plugins {
    id("io.micronaut.application") version "4.6.2"
    id("com.gradleup.shadow") version "8.3.6"
}

version = "0.1.0"
group = "com.offchain.ledger"

repositories {
    mavenCentral()
}

val chronicleBomVersion = "2026.26"
val disruptorVersion = "4.0.0"

// Chronicle Queue memory-maps files and uses off-heap memory, and Hazelcast reads JVM internals; both need these on JDK 17+.
val chronicleJvmArgs = listOf(
    "--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED",
    "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
    "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
    "--add-exports=jdk.unsupported/sun.misc=ALL-UNNAMED",
    "--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
    "--add-opens=jdk.compiler/com.sun.tools.javac=ALL-UNNAMED",
    "--add-opens=java.base/java.lang=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
    "--add-opens=java.base/java.io=ALL-UNNAMED",
    "--add-opens=java.base/java.nio=ALL-UNNAMED",
    "--add-opens=java.base/java.util=ALL-UNNAMED",
    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
    // Hazelcast internals (metrics, faster serialization)
    "--add-opens=java.management/sun.management=ALL-UNNAMED",
    "--add-opens=jdk.management/com.sun.management.internal=ALL-UNNAMED",
)

dependencies {
    // Lombok must run before the Micronaut processors so they see the generated members.
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")

    // Spring annotations (@Service, @Component, @Autowired, @Configuration, @Bean, @Value) are
    // processed at compile time by Micronaut for Spring into Micronaut bean definitions.
    annotationProcessor("io.micronaut.spring:micronaut-spring-annotation")
    annotationProcessor("io.micronaut:micronaut-http-validation")
    annotationProcessor("io.micronaut.serde:micronaut-serde-processor")
    annotationProcessor("io.micronaut.validation:micronaut-validation-processor")

    implementation("io.micronaut.spring:micronaut-spring")
    implementation("org.springframework:spring-context")
    implementation("io.micronaut:micronaut-http-server-netty")
    implementation("io.micronaut:micronaut-management")
    implementation("io.micronaut.serde:micronaut-serde-jackson")
    implementation("io.micronaut.validation:micronaut-validation")
    implementation("jakarta.validation:jakarta.validation-api")

    // Metrics (Micrometer, io.micrometer)
    implementation("io.micronaut.micrometer:micronaut-micrometer-core")
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-prometheus")

    // Event journal: Chronicle Queue (memory-mapped, append-only)
    implementation(platform("net.openhft:chronicle-bom:$chronicleBomVersion"))
    implementation("net.openhft:chronicle-queue")

    // Distributed balance state
    implementation("com.hazelcast:hazelcast")

    // Single-writer event processing
    implementation("com.lmax:disruptor:$disruptorVersion")

    runtimeOnly("ch.qos.logback:logback-classic")
    runtimeOnly("org.yaml:snakeyaml")

    testImplementation("io.micronaut:micronaut-http-client")
    testImplementation("org.assertj:assertj-core")
}

application {
    mainClass = "com.offchain.ledger.Application"
    applicationDefaultJvmArgs = chronicleJvmArgs
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    jvmArgs(chronicleJvmArgs)
}

micronaut {
    runtime("netty")
    testRuntime("junit5")
    processing {
        incremental(true)
        annotations("com.offchain.ledger.*")
    }
}

// Lets `java -jar` pick up the module openings Chronicle needs without extra command-line flags.
tasks.withType<Jar> {
    manifest {
        attributes(
            "Add-Exports" to chronicleJvmArgs.filter { it.startsWith("--add-exports") }
                .joinToString(" ") { it.substringAfter('=').substringBefore("=ALL-UNNAMED") },
            "Add-Opens" to chronicleJvmArgs.filter { it.startsWith("--add-opens") }
                .joinToString(" ") { it.substringAfter('=').substringBefore("=ALL-UNNAMED") },
        )
    }
}
