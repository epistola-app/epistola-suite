rootProject.name = "epistola-suite"

// A pre-release or snapshot of epistola-contract is on GitHub Packages only, which wants a token even for
// a public package. Releases are on Maven Central, so a build on one needs none (docs/github.md).
val githubPackagesToken = providers.gradleProperty("githubPackagesToken")
    .orElse(providers.environmentVariable("GITHUB_TOKEN"))
    .orNull
    ?.takeIf { it.isNotBlank() }

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        // Without a token it is left out: GitHub answers 401, which fails the build instead of moving on.
        if (githubPackagesToken != null) {
            maven("https://maven.pkg.github.com/epistola-app/epistola-contract") {
                name = "EpistolaContractGitHubPackages"
                credentials {
                    username = "token" // GitHub reads the token only
                    password = githubPackagesToken
                }
                content {
                    includeGroup("app.epistola.contract")
                }
            }
        }
        maven("https://central.sonatype.com/repository/maven-snapshots/") {
            mavenContent {
                snapshotsOnly()
                // Old ones: the contract's snapshots go to GitHub Packages now.
                excludeGroup("app.epistola.contract")
            }
        }
        // Spring milestone repo for spring-ai 2.0-Mx (used by :modules:epistola-mcp)
        maven("https://repo.spring.io/milestone") {
            mavenContent {
                releasesOnly()
            }
        }
    }
}

include(":apps:epistola")
include(":apps:epistola-demo")
include(":apps:pdfrender")
include(":modules:epistola-core")
include(":modules:epistola-crypto")
include(":modules:epistola-web")
include(":modules:epistola-version-check")
include(":modules:epistola-quality")
include(":modules:epistola-audit")
include(":modules:loadtest")
include(":modules:editor")
include(":modules:rest-api")
include(":modules:generation")
include(":modules:guards")
include(":modules:testing")
include(":modules:epistola-mcp")
include(":modules:epistola-support")
include(":modules:epistola-support-requests")
include(":modules:epistola-support-telemetry")
include(":modules:epistola-support-mirror")
