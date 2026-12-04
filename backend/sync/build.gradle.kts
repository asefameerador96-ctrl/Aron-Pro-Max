// backend:sync. Lane: backend. Owner and scope: docs/24-build-spec.md s1, s2.1, s6.2.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":backend:platform"))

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
    systemProperty("aron.repoRoot", rootProject.layout.projectDirectory.asFile.absolutePath)
    // qa money gate: MoneyFormatCorpusTest reads the shared corpus; a corpus change must re-run the tests.
    inputs.file(rootProject.layout.projectDirectory.file("contract/fixtures/money-format-corpus.json"))
        .withPropertyName("moneyCorpus")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // D-PROMO-SLAB-01: PromoTierVectorsServerTest reads the shared promotion tier vectors; a change to them must re-run the tests.
    inputs.file(rootProject.layout.projectDirectory.file("contract/fixtures/promo-tier-vectors.json"))
        .withPropertyName("promoTierVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // lane promo-engine-2: PromoLadderVectorsServerTest reads the shared ladder vectors; a change to them must re-run the tests.
    inputs.file(rootProject.layout.projectDirectory.file("contract/fixtures/promo-ladder-vectors.json"))
        .withPropertyName("promoLadderVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
