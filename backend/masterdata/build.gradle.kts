// backend:masterdata. Lane: backend. Owner and scope: docs/24-build-spec.md s1, s2.1, s6.2.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":backend:platform"))
    implementation(project(":backend:config"))
    // Lane targets-parity: the semi-filled target workbook (real Excel formulas) and the Target Allocation Report are written on the server.
    implementation(libs.fastexcel)

    testImplementation(project(":db"))
    testImplementation(testFixtures(project(":backend:platform")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test"))
    testImplementation(libs.mockk)
    testImplementation(libs.ktor.server.test.host)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    environment("ARON_TEST_PG_URL", System.getenv("ARON_TEST_PG_URL") ?: "")
    // AUD-TP-3: more scope-harness seeds for the nightly run (ScopeLeakTest).
    System.getenv("ARON_SCOPE_SEEDS")?.let { environment("ARON_SCOPE_SEEDS", it) }
    systemProperty("aron.repoRoot", rootProject.layout.projectDirectory.asFile.absolutePath)
    // D-PROMO-SLAB-01: AdminOfferTiersTest reads the shared promotion tier vectors (aron.repoRoot is not a file input: declare it).
    inputs.file(rootProject.layout.projectDirectory.file("contract/fixtures/promo-tier-vectors.json"))
        .withPropertyName("promoTierVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
