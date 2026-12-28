rootProject.name = "epistola-suite"

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        // Our own registry: a pre-release of epistola-contract is not on Maven Central (docs/github.md).
        maven("https://packages.epistola.app/maven") {
            name = "EpistolaPackages"
            content {
                includeGroup("app.epistola.contract")
            }
        }
        maven("https://central.sonatype.com/repository/maven-snapshots/") {
            mavenContent {
                snapshotsOnly()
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
