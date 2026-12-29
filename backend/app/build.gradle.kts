// backend:app: assembles every backend module into ONE deployable (container image). Role chosen at start:
// ARON_ROLE=api (Ktor HTTP, /v1) or ARON_ROLE=worker (aggregation and scheduled jobs). Lane: backend.
// docs/24-build-spec.md s2.1, s6.2.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

application {
    mainClass.set("com.aktcl.aron.backend.app.MainKt")
    applicationName = "aron-backend"
}

dependencies {
    // D-SV2-14: bcpkix 1.80 pulls bcutil and bcprov by the range [1.80,1.81); pin both to the exact 1.80 (no version change).
    constraints {
        testImplementation(libs.bouncycastle.bcutil) { version { strictly(libs.versions.bouncycastle.get()) }; because("bcpkix declares a dynamic range; pinned exactly so resolution never reads maven-metadata.xml (a cached newer patch such as 1.80.2 no longer resolves in the test classpath; production classpaths do not hold bouncycastle)") }
        testImplementation(libs.bouncycastle.bcprov) { version { strictly(libs.versions.bouncycastle.get()) }; because("bcpkix declares a dynamic range; pinned exactly so resolution never reads maven-metadata.xml (a cached newer patch such as 1.80.2 no longer resolves in the test classpath; production classpaths do not hold bouncycastle)") }
    }
    implementation(project(":backend:platform"))
    implementation(project(":backend:auth"))
    implementation(project(":backend:sync"))
    implementation(project(":backend:masterdata"))
    implementation(project(":backend:config"))
    implementation(project(":backend:analytics"))
    implementation(project(":backend:notify"))
    implementation(project(":backend:media"))
    runtimeOnly(project(":db"))
    implementation(libs.logback.classic)
    // Azure Blob user-delegation SAS through the api's managed identity (docs/requests/backend-admin-blob-sas.md; infra).
    implementation(platform(libs.azure.sdk.bom))
    // The JDK HTTP client instead of azure-core-http-netty: the backend already runs Netty 4.2 (Ktor), the Azure Netty
    // transport is built for 4.1, and mixing them is untested on TLS/DNS/proxy paths.
    implementation(libs.azure.storage.blob) { exclude(group = "com.azure", module = "azure-core-http-netty") }
    implementation(libs.azure.identity) { exclude(group = "com.azure", module = "azure-core-http-netty") }
    implementation(libs.azure.core.http.jdk.httpclient)

    testImplementation(testFixtures(project(":backend:platform")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    // N-014 (qa): ContractConformanceTest validates live answers against contract/openapi.yaml (JSON Schema 2020-12).
    testImplementation(libs.json.schema.validator)
    testImplementation(libs.snakeyaml.engine)
    // N-014: the conformance run enrols a phone with a self-built key-attestation chain (dev token, no Google root).
    testImplementation(libs.bouncycastle.bcpkix)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    environment("ARON_TEST_PG_URL", System.getenv("ARON_TEST_PG_URL") ?: "")
    // Enrolment and device management are parked by default (docs/parked-enrolment-device-management.md). The suite runs with the switch ON, so every
    // test of enrolment, binding, device OTP and MDM keeps proving the parked code; DeviceManagementParkedTest and the other *Parked* tests pass "0" themselves.
    environment("ARON_DEVICE_MGMT_ENABLED", "1")
    // AUD-TP-1: the sync convergence harness reads its seed and run count (SyncConvergenceFuzzTest).
    System.getenv("ARON_FUZZ_SEED")?.let { environment("ARON_FUZZ_SEED", it); inputs.property("ARON_FUZZ_SEED", it) }
    System.getenv("ARON_FUZZ_RUNS")?.let { environment("ARON_FUZZ_RUNS", it); inputs.property("ARON_FUZZ_RUNS", it) }
    // N-024 (qa): SyncFaultScheduleFuzzTest size, seed and phone count (the acceptance run uses 10000 schedules).
    // Test.environment is not an up-to-date input: declare the values, or a changed size reuses the last result.
    listOf("ARON_SYNC_FUZZ_SCHEDULES", "ARON_SYNC_FUZZ_SEED", "ARON_SYNC_FUZZ_PHONES").forEach { k -> System.getenv(k)?.let { environment(k, it); inputs.property(k, it) } }
    // N-024 (qa): SupervisorSyncFaultFuzzTest (the AMO record types) size, seed and phone count, declared the same way.
    listOf("ARON_SUPERVISOR_FUZZ_SCHEDULES", "ARON_SUPERVISOR_FUZZ_SEED", "ARON_SUPERVISOR_FUZZ_PHONES").forEach { k -> System.getenv(k)?.let { environment(k, it); inputs.property(k, it) } }
    // qa: DayCloseRaceTest (the zone-day close race fuzz) round count, seed and opt-in known-defect tolerance, declared the same way.
    listOf("ARON_DAYCLOSE_FUZZ_ROUNDS", "ARON_DAYCLOSE_FUZZ_SEED", "ARON_DAYCLOSE_TOLERATE").forEach { k -> System.getenv(k)?.let { environment(k, it); inputs.property(k, it) } }
    systemProperty("aron.repoRoot", rootProject.layout.projectDirectory.asFile.absolutePath)
    // N-014: ContractConformanceTest, RouteInventoryTest and ScopeLeakAcrossEndpointsTest read the contract through
    // aron.repoRoot, which is not a file input: declare it and the conformance baselines, or a contract-only change
    // reuses the cached verdict.
    inputs.file(rootProject.layout.projectDirectory.file("contract/openapi.yaml")).withPropertyName("openapi").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("src/test/resources") { include("contract-*-baseline.txt") }).withPropertyName("contractBaselines").withPathSensitivity(PathSensitivity.RELATIVE)
    // MemoNumberPackSizeTest reads the slice smoke's memo range through aron.repoRoot: declared for the same reason.
    inputs.file(rootProject.layout.projectDirectory.file("infra/scripts/slice-smoke.py")).withPropertyName("sliceSmoke").withPathSensitivity(PathSensitivity.RELATIVE)
}

// Cutover tooling (docs/runbooks/cutover.md): the bulk first-password batch. Needs --args with --env and --db-host; ARON_ENV, ARON_DB_URL,
// ARON_DB_USER and ARON_DB_PASSWORD come from the operator's shell. It refuses to run against anything it was not told by name.
tasks.register<JavaExec>("firstPasswords") {
    group = "aron cutover"
    description = "Bulk first-password batch (counts on stdout; the plaintext goes only to the --out file or the --out-dir directory)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.FirstPasswordBatchCliKt")
}

// Apsis dump loader (docs/runbooks/apsis-load.md). Run by the owner's operator in the FINAL account only; never by a lane, CI or the test account.
// Needs --args with --env, --db-host and --dump-dir; ARON_ENV, ARON_DB_URL, ARON_DB_USER and ARON_DB_PASSWORD come from the operator's shell.
tasks.register<JavaExec>("apsisLoad") {
    group = "aron cutover"
    description = "Loads the vendor mysqldump history into apsis_stage, apsis_map and apsis_hist (counts on stdout; no dump value is printed)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.ApsisLoadCliKt")
}

// Test history of past dates for the pre-production checks (docs/runbooks/test-history-load.md, D-TEST-HISTORY-01). Everything comes from the process environment.
tasks.register<JavaExec>("testHistoryLoad") {
    group = "aron cutover"
    description = "Loads prepared test history (counts on stdout); refuses Fridays, today and future dates, and a target that is not named twice."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.TestHistoryLoadKt")
}

// Real accounts (docs/reference/real-accounts.md, lane real-accounts). Run by the owner's operator in the FINAL account only; never by a lane or CI.
// Each needs --args with --env and --db-host; ARON_ENV, ARON_DB_URL, ARON_DB_USER and ARON_DB_PASSWORD come from the operator's shell.
tasks.register<JavaExec>("masterLoad") {
    group = "aron cutover"
    description = "Loads the master data CSV: dry run by default, --apply needs the confirm token of the dry run (counts on stdout)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.MasterLoadCliKt")
}

tasks.register<JavaExec>("rosterLoad") {
    group = "aron cutover"
    description = "Loads the supervisor and portal roster with server-side scope: dry run by default, --apply needs the file hash (counts on stdout)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.RosterLoadCliKt")
}

tasks.register<JavaExec>("bootstrapAdmin") {
    group = "aron cutover"
    description = "Creates the first SUPERADMIN of an environment, once (the temporary password goes only to the --out file)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.BootstrapAdminCliKt")
}

// The in-VNet entry of the same four commands: reads only ARON_OPS_* from the environment (the Container Apps job sets them). Locally it is useful for
// `--args="--self-check"` only.
tasks.register<JavaExec>("opsRun") {
    group = "aron cutover"
    description = "In-VNet runner of the real-account commands (bootstrap, final-config, master-load, roster-load, geo-radius-load, product-load, packshot-load, password-import, first-passwords; ARON_OPS_* environment; prints ops: count lines only)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.aktcl.aron.backend.app.OpsRunnerKt")
}
