plugins {
    id("epistola-kotlin-conventions")
    kotlin("plugin.spring")
    id("io.spring.dependency-management")
}

the<io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension>().apply {
    imports {
        mavenBom(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES)
    }
}

dependencies {
    api(project(":modules:epistola-core"))

    api("org.springframework.boot:spring-boot-starter-test")

    // TestHttpClient: the HTTP client app tests use against the running server, on RestTestClient,
    // built from the same request factory beans the client side of the app uses.
    api("org.springframework.boot:spring-boot-resttestclient")
    implementation("org.springframework.boot:spring-boot-http-client")
    api("org.testcontainers:testcontainers-postgresql")
    api("org.jetbrains.kotlin:kotlin-test-junit5")

    implementation("org.springframework.boot:spring-boot-starter-jdbc")

    // TestSecurityContextConfiguration binds a principal per request, so it needs the servlet
    // filter API and Spring Security's context holder. `api` because the tests that @Import it are
    // in other projects and reference the same types.
    api("org.springframework.boot:spring-boot-starter-webmvc")
    api("org.springframework.boot:spring-boot-starter-security")

    // JDBI (needed by FakeDocumentGenerationExecutor and test contract version helpers)
    api(libs.jdbi.core)
    api(libs.jdbi.kotlin)

    // PdfText reads a rendered PDF back as text, so a test asserts on what a reader would see.
    api(libs.itext.kernel)

    // Jackson (needed by FakeDocumentGenerationExecutor)
    implementation("tools.jackson.module:jackson-module-kotlin")

    // FakeSupportServer verifies the support connection's ES256 client assertions.
    implementation(libs.nimbus.jose.jwt)

    // Micrometer (needed by FakeExecutorTestConfiguration)
    implementation("io.micrometer:micrometer-core")

    // Compile-visible (not just runtime): modules/testing ships a JUnit Platform
    // TestExecutionListener (the cross-cutting test-metrics harness) in its main source set.
    api("org.junit.platform:junit-platform-launcher")
    runtimeOnly("org.postgresql:postgresql")
}
