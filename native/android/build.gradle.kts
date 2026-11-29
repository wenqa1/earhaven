import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

val allowedProjectDependencies = mapOf(
    ":domain" to emptySet(),
    ":data" to setOf(":domain"),
    ":features" to setOf(":domain"),
    ":app" to setOf(":domain", ":data", ":features"),
)

val productionClasspaths = mapOf(
    ":domain" to listOf("compileClasspath", "runtimeClasspath"),
    ":data" to listOf("debugCompileClasspath"),
    ":features" to listOf("debugCompileClasspath"),
    ":app" to listOf("debugCompileClasspath"),
)

val allowedDomainLibraries = setOf(
    "org.jetbrains.kotlin:kotlin-stdlib",
    "org.jetbrains.kotlin:kotlin-stdlib-jdk7",
    "org.jetbrains.kotlin:kotlin-stdlib-jdk8",
    "org.jetbrains.kotlinx:kotlinx-coroutines-bom",
    "org.jetbrains.kotlinx:kotlinx-coroutines-core",
    "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm",
    "org.jetbrains:annotations",
)

tasks.register("checkArchitecture") {
    group = "verification"
    description = "Checks native Android module dependencies and the framework-free domain classpath."

    doLast {
        for ((modulePath, allowedProjects) in allowedProjectDependencies) {
            val configurations = rootProject.project(modulePath).configurations
            val declaredProjects = configurations.flatMap { configuration ->
                configuration.dependencies.withType<ProjectDependency>().map { it.path }
            }.toSet()
            // AGP adds a self-reference for the library's test components.
            val invalidDeclarations = declaredProjects - allowedProjects - modulePath
            check(invalidDeclarations.isEmpty()) {
                "$modulePath declares disallowed project dependencies: $invalidDeclarations"
            }

            for (name in productionClasspaths.getValue(modulePath)) {
                val classpath = configurations.getByName(name)
                val resolution = classpath.incoming.resolutionResult
                val unresolved = resolution.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
                check(unresolved.isEmpty()) {
                    "$modulePath $name has unresolved dependencies: ${unresolved.map { it.requested.displayName }}"
                }
                val components = resolution.allComponents.map { it.id }
                val resolvedProjects = components.filterIsInstance<ProjectComponentIdentifier>()
                    .map { it.projectPath }.toSet()
                val invalidProjects = resolvedProjects - allowedProjects - modulePath
                check(invalidProjects.isEmpty()) {
                    "$modulePath $name has disallowed project dependencies: $invalidProjects"
                }
                if (modulePath == ":domain") {
                    val libraries = components.filterIsInstance<ModuleComponentIdentifier>()
                        .map { "${it.group}:${it.module}" }.toSet()
                    val invalidLibraries = libraries - allowedDomainLibraries
                    check(invalidLibraries.isEmpty()) { "$modulePath $name has disallowed libraries: $invalidLibraries" }
                    check(classpath.allDependencies.withType<FileCollectionDependency>().isEmpty()) {
                        "$modulePath $name has a file dependency outside the verified Kotlin libraries"
                    }
                }
            }
        }
    }
}
