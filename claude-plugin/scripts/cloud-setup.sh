#!/usr/bin/env bash
# Setup script for a claude.ai cloud environment (Project settings > Environment > Setup script), for
# chats that work on Gradle projects with this plugin: paste it there as it is. See docs/claude-plugin.md,
# "In a claude.ai project".
#
# It only writes one Gradle init script. Maven Central answers cloud containers with HTTP 429 (too many
# requests), also through the Gradle plugin portal, which redirects there, so a fresh container often can't
# resolve a project's dependencies. Google hosts a mirror of Maven Central, and that one answers.
set -euo pipefail
mkdir -p "$HOME/.gradle/init.d"
cat > "$HOME/.gradle/init.d/maven-central-mirror.gradle" <<'GRADLE'
// Maven Central answers cloud containers with HTTP 429 (too many requests), also through the
// Gradle plugin portal, which redirects there. Google hosts a mirror of it: ask that one first.
def mirror = 'https://maven-central.storage-download.googleapis.com/maven2/'
def mirrorRepo = {
    name = 'MavenCentralMirror'
    url = mirror
    // The plugin portal's marker files can differ from Maven Central's, and a build may pin their checksums.
    content {
        excludeModuleByRegex('.*', '.*\\.gradle\\.plugin')
        excludeGroupByRegex('org\\.jetbrains\\.compose.*') // same for the Compose plugin itself
    }
}
def useMirror = { repos ->
    repos.withType(MavenArtifactRepository).all { repo ->
        if (repo.url.host in ['repo.maven.apache.org', 'repo1.maven.org']) repo.url = uri(mirror)
        if (repo.url.host == 'plugins.gradle.org' && repos.findByName('MavenCentralMirror') == null) {
            def first = repos.maven(mirrorRepo)
            repos.remove(first)
            repos.addFirst(first)
        }
    }
}
beforeSettings { settings ->
    settings.pluginManagement.repositories {
        maven(mirrorRepo)
        google()
    }
}
settingsEvaluated { settings ->
    def plugins = settings.pluginManagement.repositories
    if (!plugins.any { it instanceof MavenArtifactRepository && it.url.host == 'plugins.gradle.org' }) plugins.gradlePluginPortal()
    useMirror(plugins)
    useMirror(settings.dependencyResolutionManagement.repositories)
}
allprojects {
    useMirror(buildscript.repositories)
    useMirror(repositories)
}
GRADLE
