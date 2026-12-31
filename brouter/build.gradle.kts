// Broncode van BRouter 1.7.11 (MIT), ongewijzigd: JitPack levert enkel de bronnen, geen gebouwde bibliotheek.
plugins { `java-library` }
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}
tasks.withType<JavaCompile> { options.encoding = "UTF-8"; options.compilerArgs.add("-nowarn") }
