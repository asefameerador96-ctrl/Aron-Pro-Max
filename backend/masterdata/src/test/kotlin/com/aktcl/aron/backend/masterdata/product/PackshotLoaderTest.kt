package com.aktcl.aron.backend.masterdata.product

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.loader.MasterLoadCommand
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The pack picture load on a fresh database with INVENTED SKUs and tiny SYNTHETIC pictures built byte by byte here (a JFIF header, a frame header with the
 * wanted size, a scan header, a few entropy bytes, EOI): the loader only walks the markers, it never decodes, so no real image is needed anywhere.
 */
class PackshotLoaderTest {
    private val t0: Instant = Instant.parse("2027-01-10T04:00:00Z")

    private class MapStore : PackshotStore {
        val blobs = LinkedHashMap<String, ByteArray>()
        var puts = 0
        /** A path whose read-back comes back empty, as if the write was lost. */
        var loseReadOf: String? = null
        override fun put(blobPath: String, bytes: ByteArray) { puts++; blobs[blobPath] = bytes }
        override fun read(blobPath: String, maxBytes: Long): ByteArray? = if (blobPath == loseReadOf) null else blobs[blobPath]?.takeIf { it.size <= maxBytes }
    }

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        val store = MapStore()
        var n = 0
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        fun file(bytes: ByteArray): Path = Files.write(dir.resolve("packshots-${n++}.zip"), bytes)
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun env() = Env(FreshDb.create(), Files.createTempDirectory("aron-packshots-"))

    /** Creates invented SKUs the way the product load does. */
    private fun skus(e: Env, vararg codes: String) {
        val rows = codes.mapIndexed { i, c -> "$c,$c,Cigarette,Zed Mid,Zed Brand,Zed Variant,20,HLP,${i + 1},active,9200,9200,7935,9200" }
        val f = Files.writeString(e.dir.resolve("products.csv"), (listOf(ProductLoader.COLUMNS.joinToString(",")) + rows).joinToString("\n") + "\n")
        val l = ProductLoader(e.fresh.db, AronClock { t0 })
        val dry = l.run(ProductLoader.Args(f))
        l.run(ProductLoader.Args(f, apply = true, confirm = dry.token))
    }

    private fun loader(e: Env, limits: PackshotLoader.Limits = PackshotLoader.Limits(), store: () -> PackshotStore = { e.store }) = PackshotLoader(e.fresh.db, store, limits)

    private fun dry(e: Env, zip: ByteArray, limits: PackshotLoader.Limits = PackshotLoader.Limits()) = loader(e, limits, { error("a dry run never touches the store") }).run(PackshotLoader.Args(e.file(zip)))

    private fun apply(e: Env, zip: ByteArray, limits: PackshotLoader.Limits = PackshotLoader.Limits()): PackshotLoader.Result {
        val f = e.file(zip)
        val d = loader(e, limits, { error("a dry run never touches the store") }).run(PackshotLoader.Args(f))
        return loader(e, limits).run(PackshotLoader.Args(f, apply = true, confirm = d.token))
    }

    // ---- synthetic pictures and zips -------------------------------------------------------------------------------------------------------------

    private fun seg(out: ByteArrayOutputStream, marker: Int, payload: ByteArray) {
        out.write(0xFF); out.write(marker)
        out.write((payload.size + 2) shr 8); out.write((payload.size + 2) and 0xFF)
        out.write(payload)
    }

    /** A structurally valid JPEG of `w` x `h` (never decoded); `seed` changes the bytes, hence the hash. */
    private fun jpeg(seed: Int, w: Int = 8, h: Int = 8, afterJfif: (ByteArrayOutputStream) -> Unit = {}, entropy: Int = 16, eoi: Boolean = true): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(0xFF); o.write(0xD8)
        seg(o, 0xE0, byteArrayOf('J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1, 1, 0, 0, 1, 0, 1, 0, 0))
        afterJfif(o)
        seg(o, 0xC0, byteArrayOf(8, (h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1))
        seg(o, 0xDA, byteArrayOf(3, 1, 0, 2, 0x11, 3, 0x11, 0, 0x3F, 0))
        repeat(entropy) { o.write(((seed + it) % 200) + 1) }
        if (eoi) { o.write(0xFF); o.write(0xD9) }
        return o.toByteArray()
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val o = ByteArrayOutputStream()
        ZipOutputStream(o).use { z -> for ((name, bytes) in entries) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
        return o.toByteArray()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun assetOf(b: ByteArray) = PackshotLoader.assetIdFor(sha(b)).toString()
    private fun pathOf(b: ByteArray) = "assets/sku_image/${assetOf(b)}.jpg"

    // ---- tests -------------------------------------------------------------------------------------------------------------------------------

    @Test
    fun theAssetIdIsDerivedFromTheHashLikeTheLaptopTool() {
        // asset_id_for of tools/data/load_packshots.py for the SHA-256 of "abc".
        assertEquals("ba7816bf-8f01-4fea-8141-40de5dae2223", PackshotLoader.assetIdFor(sha("abc".toByteArray())).toString())
    }

    @Test
    fun dryRunWritesNothingAndApplyNeedsItsToken() = env().use { e ->
        skus(e, "ZT-A20", "ZT-A10")
        val z = zip("ZT-A20.jpg" to jpeg(1), "ZT-A10.jpg" to jpeg(2), "ZT-NOPE.jpg" to jpeg(3), "notes.txt" to "x".toByteArray())
        val f = e.file(z)
        val d = loader(e, store = { error("a dry run never touches the store") }).run(PackshotLoader.Args(f))
        assertTrue(d.dryRun)
        assertEquals(4, d.entries)
        assertEquals(2, d.matched)
        assertEquals(1, d.unknownSku)
        assertEquals(mapOf("not_jpg_name" to 1), d.rejects)
        assertEquals(2, d.created); assertEquals(0, d.replaced); assertEquals(0, d.unchanged)
        assertEquals(2, d.assetsNew); assertEquals(0, d.assetsExisting)
        assertEquals(PackshotLoader.token(MasterLoadCommand.sha256(f)), d.token)
        assertEquals("0", e.scalar("SELECT count(*) FROM app.admin_asset"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.sku WHERE image_asset_id IS NOT NULL"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE via = 'job' AND entity IN ('admin_asset', 'sku') AND reason LIKE 'pack pictures%'"))
        assertFailsWith<AccountsException> { loader(e).run(PackshotLoader.Args(f, apply = true)) }
        assertFailsWith<AccountsException> { loader(e).run(PackshotLoader.Args(f, apply = true, confirm = "0".repeat(64))) }
        // The token of another file does not open this one.
        val other = e.file(zip("ZT-A20.jpg" to jpeg(9)))
        val otherToken = loader(e, store = { error("dry") }).run(PackshotLoader.Args(other)).token
        assertFailsWith<AccountsException> { loader(e).run(PackshotLoader.Args(f, apply = true, confirm = otherToken)) }
        assertEquals(0, e.store.puts)
        assertEquals("0", e.scalar("SELECT count(*) FROM app.admin_asset"))
    }

    @Test
    fun applyStoresBindsAndAuditsAndASecondApplyChangesNothing() = env().use { e ->
        skus(e, "ZT-A20", "ZT-A10")
        val p20 = jpeg(1); val p10 = jpeg(2)
        val z = zip("ZT-A20.jpg" to p20, "ZT-A10.jpg" to p10)
        val r = apply(e, z)
        assertTrue(!r.dryRun)
        assertEquals(listOf(2, 0, 0), listOf(r.created, r.replaced, r.unchanged))
        assertEquals(assetOf(p20), e.scalar("SELECT image_asset_id FROM app.sku WHERE code = 'ZT-A20'"))
        assertEquals(assetOf(p10), e.scalar("SELECT image_asset_id FROM app.sku WHERE code = 'ZT-A10'"))
        assertEquals("2", e.scalar("SELECT count(*) FROM app.admin_asset WHERE purpose = 'sku_image' AND mime = 'image/jpeg'"))
        assertEquals(p20.size.toString(), e.scalar("SELECT bytes FROM app.admin_asset WHERE asset_id = CAST('${assetOf(p20)}' AS uuid)"))
        assertEquals(pathOf(p20), e.scalar("SELECT blob_path FROM app.admin_asset WHERE asset_id = CAST('${assetOf(p20)}' AS uuid)"))
        assertEquals("aron.system", e.scalar("SELECT u.username FROM app.admin_asset a JOIN app.app_user u ON u.id = a.uploaded_by WHERE a.asset_id = CAST('${assetOf(p20)}' AS uuid)"))
        assertTrue(e.store.blobs.getValue(pathOf(p20)).contentEquals(p20))
        assertTrue(e.store.blobs.getValue(pathOf(p10)).contentEquals(p10))
        // The audit trail: via job, no actor, the asset ids only.
        assertEquals("2", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'admin_asset' AND action = 'create' AND via = 'job' AND actor_user_id IS NULL"))
        assertEquals("2", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'sku' AND action = 'update' AND via = 'job' AND after->>'image_asset_id' IS NOT NULL"))
        assertEquals("2", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'sku' AND action = 'update' AND via = 'job' AND before->>'image_asset_id' IS NULL AND before ? 'image_asset_id'"))
        val auditRows = e.scalar("SELECT count(*) FROM app.audit_log")
        val puts = e.store.puts
        // Again: the dry run reports unchanged, the apply writes nothing.
        val d = dry(e, z)
        assertEquals(listOf(0, 0, 2), listOf(d.created, d.replaced, d.unchanged))
        val again = apply(e, z)
        assertEquals(listOf(0, 0, 2), listOf(again.created, again.replaced, again.unchanged))
        assertEquals(auditRows, e.scalar("SELECT count(*) FROM app.audit_log"))
        assertEquals(puts, e.store.puts)
        assertEquals("2", e.scalar("SELECT count(*) FROM app.admin_asset"))
    }

    @Test
    fun aSkuWithAnotherPictureIsReplacedAndTheOldAssetStaysInTheStore() = env().use { e ->
        skus(e, "ZT-A20", "ZT-A10")
        val old = jpeg(1); val keep = jpeg(2); val fresh = jpeg(3)
        apply(e, zip("ZT-A20.jpg" to old, "ZT-A10.jpg" to keep))
        val z = zip("ZT-A20.jpg" to fresh, "ZT-A10.jpg" to keep)
        val d = dry(e, z)
        assertEquals(listOf(0, 1, 1), listOf(d.created, d.replaced, d.unchanged))
        val r = apply(e, z)
        assertEquals(listOf(0, 1, 1), listOf(r.created, r.replaced, r.unchanged))
        assertEquals(assetOf(fresh), e.scalar("SELECT image_asset_id FROM app.sku WHERE code = 'ZT-A20'"))
        assertEquals(assetOf(keep), e.scalar("SELECT image_asset_id FROM app.sku WHERE code = 'ZT-A10'"))
        // An asset row never changes or goes (append-only); its blob stays too.
        assertEquals("3", e.scalar("SELECT count(*) FROM app.admin_asset"))
        assertNotNull(e.store.blobs[pathOf(old)])
        assertEquals(assetOf(old), e.scalar("SELECT before->>'image_asset_id' FROM app.audit_log WHERE entity = 'sku' AND action = 'update' AND after->>'image_asset_id' = '${assetOf(fresh)}'"))
    }

    @Test
    fun twoSkusWithTheSameArtShareOneAssetAndAMissingBlobIsWrittenAgain() = env().use { e ->
        skus(e, "ZT-A20", "ZT-A10")
        val art = jpeg(5)
        val first = apply(e, zip("ZT-A20.jpg" to art))
        assertEquals(1, first.assetsNew)
        e.store.blobs.remove(pathOf(art))
        // The asset row exists, the blob was lost: a second SKU with the same art is bound and the blob is back.
        val second = apply(e, zip("ZT-A20.jpg" to art, "ZT-A10.jpg" to art))
        assertEquals(listOf(1, 0, 1), listOf(second.created, second.replaced, second.unchanged))
        assertEquals(0, second.assetsNew); assertEquals(1, second.assetsExisting)
        assertEquals("1", e.scalar("SELECT count(*) FROM app.admin_asset"))
        assertEquals(assetOf(art), e.scalar("SELECT image_asset_id FROM app.sku WHERE code = 'ZT-A10'"))
        assertTrue(e.store.blobs.getValue(pathOf(art)).contentEquals(art))
    }

    @Test
    fun entriesWithAProblemAreRejectedOneByOneByCodeAndTheOthersLoad() = env().use { e ->
        skus(e, "ZT-A20")
        val tooBig = jpeg(1, entropy = 310_000)
        val withComment = jpeg(2, afterJfif = { o -> seg(o, 0xFE, "hi".toByteArray()) })
        val withExif = jpeg(3, afterJfif = { o -> seg(o, 0xE1, "Exif".toByteArray() + byteArrayOf(0, 0, 1)) })
        val good = jpeg(4)
        val z = zip(
            "ZT-A20.jpg" to good,
            "ZT-B1.jpeg" to jpeg(5),
            "ZT-B2.JPG" to jpeg(6),
            "bad code.jpg" to jpeg(7),
            "-lead.jpg" to jpeg(8),
            "ZT-B3.jpg" to ByteArray(0),
            "ZT-B4.jpg" to tooBig,
            "ZT-B5.jpg" to "this is not a picture".toByteArray(),
            "ZT-B6.jpg" to jpeg(9, eoi = false),
            "ZT-B7.jpg" to jpeg(10, w = 400, h = 10),
            "ZT-B8.jpg" to jpeg(11, w = 10, h = 321),
            "ZT-B9.jpg" to jpeg(12, w = 0, h = 8),
            "ZT-C1.jpg" to withComment,
            "ZT-C2.jpg" to withExif,
            "ZT-C3.jpg" to jpeg(13, w = 320, h = 320),
        )
        val r = apply(e, z)
        assertEquals(
            mapOf("not_jpg_name" to 2, "bad_sku_code" to 2, "empty" to 1, "too_large" to 1, "not_jpeg" to 3, "bad_dimensions" to 2, "has_metadata" to 2),
            r.rejects,
        )
        assertEquals(15, r.entries)
        // ZT-A20 is bound; ZT-C3 (exactly 320 px) is a valid picture of a SKU that does not exist.
        assertEquals(1, r.matched); assertEquals(1, r.unknownSku); assertEquals(1, r.created)
        assertEquals(assetOf(good), e.scalar("SELECT image_asset_id FROM app.sku WHERE code = 'ZT-A20'"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.admin_asset"))
    }

    @Test
    fun theSizeCapIsTheStoresCapExactly() = env().use { e ->
        skus(e, "ZT-A20", "ZT-A10")
        // 300 KB passes, one byte more is rejected.
        fun sized(total: Int): ByteArray { val base = jpeg(1, entropy = 0).size; return jpeg(1, entropy = total - base) }
        val atCap = sized(300 * 1024)
        val over = sized(300 * 1024 + 1)
        assertEquals(300 * 1024, atCap.size); assertEquals(300 * 1024 + 1, over.size)
        val r = apply(e, zip("ZT-A20.jpg" to atCap, "ZT-A10.jpg" to over))
        assertEquals(mapOf("too_large" to 1), r.rejects)
        assertEquals(1, r.created)
    }

    @Test
    fun aHostileOrOversizedZipIsRefusedWholeAndNothingChanges() = env().use { e ->
        skus(e, "ZT-A20")
        val good = "ZT-A20.jpg" to jpeg(1)
        fun refused(label: String, zip: ByteArray, limits: PackshotLoader.Limits = PackshotLoader.Limits()) {
            val ex = assertFailsWith<AccountsException>(label) { dry(e, zip, limits) }
            assertTrue(ex.message!!.startsWith("packshots zip: "), "$label: ${ex.message}")
            // An apply with the token of that very file is refused the same way (the token only proves the dry run, not the content).
            val f = e.file(zip)
            val token = PackshotLoader.token(MasterLoadCommand.sha256(f))
            assertFailsWith<AccountsException>(label) { loader(e, limits).run(PackshotLoader.Args(f, apply = true, confirm = token)) }
            assertEquals("0", e.scalar("SELECT count(*) FROM app.admin_asset"), label)
            assertEquals("0", e.scalar("SELECT count(*) FROM app.sku WHERE image_asset_id IS NOT NULL"), label)
        }
        refused("path traversal", zip(good, "../ZT-A10.jpg" to jpeg(2)))
        refused("nested folder", zip(good, "pics/ZT-A10.jpg" to jpeg(2)))
        refused("absolute path", zip(good, "/ZT-A10.jpg" to jpeg(2)))
        refused("backslash path", zip(good, "pics\\ZT-A10.jpg" to jpeg(2)))
        refused("drive letter", zip(good, "C:ZT-A10.jpg" to jpeg(2)))
        refused("hidden file", zip(good, ".ZT-A10.jpg" to jpeg(2)))
        refused("directory entry", zip(good, "pics/" to ByteArray(0)))
        refused("parent inside the name", zip(good, "a..b/c.jpg" to jpeg(2)))
        refused("empty zip", zip())
        refused("not a zip", "PK this is not a zip file at all".toByteArray())
        refused("empty bytes", ByteArray(0))
        refused("too many entries", zip(good, "ZT-B1.jpg" to jpeg(2), "ZT-B2.jpg" to jpeg(3), "ZT-B3.jpg" to jpeg(4)), PackshotLoader.Limits(maxEntries = 3))
        // A bomb: a deflated run of zeros far above any picture. Alone it is cut at the cap and rejected; against a tight total it refuses the file.
        val bomb = zip(good, "ZT-B1.jpg" to ByteArray(5 * 1024 * 1024))
        refused("uncompressed total above the cap", bomb, PackshotLoader.Limits(maxTotalBytes = 200_000))
        // Two entries with one name (the second name patched to the first's in both headers).
        val twin = String(zip("ZT-A20.jpg" to jpeg(1), "ZT-A21.jpg" to jpeg(2)), Charsets.ISO_8859_1).replace("ZT-A21.jpg", "ZT-A20.jpg").toByteArray(Charsets.ISO_8859_1)
        refused("duplicate entry", twin)
    }

    @Test
    fun aBombAloneIsCutAtTheCapAndRejectedWhileTheRestLoads() = env().use { e ->
        skus(e, "ZT-A20")
        val good = jpeg(1)
        val r = apply(e, zip("ZT-A20.jpg" to good, "ZT-B1.jpg" to ByteArray(20 * 1024 * 1024)))
        assertEquals(mapOf("too_large" to 1), r.rejects)
        assertEquals(1, r.created)
    }

    @Test
    fun aFailureBeforeTheCommitLeavesNoDatabaseChange() = env().use { e ->
        skus(e, "ZT-A20", "ZT-A10")
        val p20 = jpeg(1); val p10 = jpeg(2)
        val z = zip("ZT-A20.jpg" to p20, "ZT-A10.jpg" to p10)
        // 1. A picture that cannot be read back from the store: nothing is bound.
        val f = e.file(z)
        val d = loader(e, store = { error("dry") }).run(PackshotLoader.Args(f))
        e.store.loseReadOf = pathOf(p10)
        assertFailsWith<AccountsException> { loader(e).run(PackshotLoader.Args(f, apply = true, confirm = d.token)) }
        assertEquals("0", e.scalar("SELECT count(*) FROM app.admin_asset"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.sku WHERE image_asset_id IS NOT NULL"))
        // 2. The database refuses the second SKU after the first one was already updated in the transaction: the first is rolled back too.
        e.store.loseReadOf = null
        e.sql(
            "CREATE FUNCTION app.zz_refuse_a10() RETURNS trigger LANGUAGE plpgsql AS \$f\$ BEGIN IF NEW.code = 'ZT-A10' AND NEW.image_asset_id IS NOT NULL THEN RAISE EXCEPTION 'refused'; END IF; RETURN NEW; END \$f\$",
        )
        e.sql("CREATE TRIGGER zz_refuse_a10 BEFORE UPDATE ON app.sku FOR EACH ROW EXECUTE FUNCTION app.zz_refuse_a10()")
        val ex = assertFailsWith<AccountsException> { loader(e).run(PackshotLoader.Args(f, apply = true, confirm = d.token)) }
        assertTrue(ex.message!!.contains("nothing was applied"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.admin_asset"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.sku WHERE image_asset_id IS NOT NULL"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE via = 'job' AND entity IN ('admin_asset') "))
        // Blobs of the failed run are unreferenced and content-addressed: the fixed run reuses them and binds both.
        e.sql("DROP TRIGGER zz_refuse_a10 ON app.sku")
        val ok = loader(e).run(PackshotLoader.Args(f, apply = true, confirm = d.token))
        assertEquals(2, ok.created)
    }
}
