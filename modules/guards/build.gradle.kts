plugins {
    id("epistola-kotlin-conventions")
    id("io.spring.dependency-management")
}

// The repository-wide guards read source files off disk. They need no Spring context, no database
// and no editor bundle, so this module deliberately depends on nothing: running them used to mean
// building the whole application first, which is why the fast feedback loop was `pnpm build` plus a
// Spring Boot compile away. Dependency management is here only to version the test libraries.
the<io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension>().apply {
    imports {
        mavenBom(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES)
    }
}

// These guards read the repository off disk at run time, so Gradle cannot see the files they scan
// as task inputs. Left to up-to-date checking, the task is skipped whenever this module itself has
// not changed — which is almost always, now that the guards live apart from the code they police —
// and reports a stale pass over a tree it never looked at. They take seconds; always run them.
tasks.withType<Test>().configureEach {
    outputs.upToDateWhen { false }
}

dependencies {
    // The key index reads templates with Thymeleaf's own parser (attoparser), not a regular expression:
    // `#{…}` sits in attributes, fragment arguments and inlined text (ADR 0055 section 9).
    testImplementation("org.thymeleaf:thymeleaf")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// `pnpm i18n:report`: the key index as a report, written to build/reports/i18n/report.md. It runs the
// indexer the guard asserts on, so the report and the guard never disagree. `-PwriteAllowlist=true`
// regenerates the bare-text allow-list from today's templates (it may only ever shrink).
tasks.register<JavaExec>("i18nReport") {
    group = "verification"
    description = "Writes the UI localization key index report to build/reports/i18n/report.md."
    val test = sourceSets["test"]
    classpath = test.runtimeClasspath
    mainClass.set("app.epistola.suite.guards.I18nReportKt")
    workingDir = rootProject.projectDir
    dependsOn(tasks.named("testClasses"))
    if (project.hasProperty("writeAllowlist")) args("--write-allowlist")
    if (project.hasProperty("bare")) args("--bare", project.property("bare").toString())
    outputs.upToDateWhen { false }
}
