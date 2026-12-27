package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.BlobSasIssuer
import com.azure.core.credential.TokenCredential
import com.azure.identity.DefaultAzureCredentialBuilder
import com.azure.storage.blob.BlobServiceClient
import com.azure.storage.blob.BlobServiceClientBuilder
import com.azure.storage.blob.models.UserDelegationKey
import com.azure.storage.blob.sas.BlobSasPermission
import com.azure.storage.blob.sas.BlobServiceSasSignatureValues
import com.azure.storage.common.sas.SasProtocol
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Azure implementation of [BlobSasIssuer] (docs/requests/backend-admin-blob-sas.md; infra lane): user-delegation SAS
 * signed with a key obtained by the api's managed identity (role Storage Blob Delegator plus Storage Blob Data
 * Contributor on the account, infra/modules/identities.bicep). No account key exists anywhere: the storage account
 * refuses shared-key access, and nothing secret is logged (a SAS is a bearer URL, so callers must not log it either).
 *
 * - [writeSas]: create and write on that ONE blob, HTTPS only, from five minutes ago (phone clock skew) until
 *   `expiresAt`. A SAS cannot cap the size; `maxBytes` is enforced by the caller before issuing and by the
 *   blob-created check on the server.
 * - [readUrl]: read on that one blob for [readTtl] (phones fetch tutorials and assets during the day, offline after).
 * The delegation key is cached and renewed when less than [keyRenewBefore] of its life remains.
 */
class AzureBlobSasIssuer internal constructor(
    private val service: BlobServiceClient,
    private val container: String,
    private val keyProvider: (OffsetDateTime, OffsetDateTime) -> UserDelegationKey,
    private val now: () -> Instant = Instant::now,
    private val readTtl: Duration = Duration.ofHours(24),
    private val keyLife: Duration = Duration.ofDays(2),
    private val keyRenewBefore: Duration = Duration.ofHours(25),
) : BlobSasIssuer {
    @Volatile private var key: UserDelegationKey? = null

    private fun delegationKey(until: OffsetDateTime): UserDelegationKey = synchronized(this) {
        val cached = key
        val t = now().atOffset(ZoneOffset.UTC)
        if (cached != null && cached.signedExpiry.isAfter(t.plus(keyRenewBefore)) && !cached.signedExpiry.isBefore(until)) return cached
        val fresh = keyProvider(t.minusMinutes(5), maxOf(t.plus(keyLife), until))
        key = fresh
        fresh
    }

    private fun sign(blobPath: String, expiry: OffsetDateTime, permission: BlobSasPermission, validFrom: OffsetDateTime? = null): String {
        require(blobPath.isNotBlank() && !blobPath.startsWith("/") && ".." !in blobPath.split('/')) { "invalid blob path" }
        val start = validFrom ?: now().atOffset(ZoneOffset.UTC).minusMinutes(5)
        val values = BlobServiceSasSignatureValues(expiry, permission).setStartTime(start).setProtocol(SasProtocol.HTTPS_ONLY)
        val blob = service.getBlobContainerClient(container).getBlobClient(blobPath)
        return blob.blobUrl + "?" + blob.generateUserDelegationSas(values, delegationKey(expiry))
    }

    override fun writeSas(blobPath: String, maxBytes: Long, expiresAt: Instant): String {
        require(maxBytes > 0) { "maxBytes must be positive" }
        require(expiresAt.isAfter(now())) { "expiresAt must be in the future" }
        return sign(blobPath, expiresAt.atOffset(ZoneOffset.UTC), BlobSasPermission().setCreatePermission(true).setWritePermission(true))
    }

    /**
     * Server-side write of one small blob (POST /v1/media/upload, F-API-007) with the api's managed identity
     * (Storage Blob Data Contributor). Overwrites: the caller holds the per-uuid lock and has no acknowledged upload.
     */
    fun putBytes(blobPath: String, bytes: ByteArray) {
        require(blobPath.isNotBlank() && !blobPath.startsWith("/") && ".." !in blobPath.split('/')) { "invalid blob path" }
        val blob = service.getBlobContainerClient(container).getBlobClient(blobPath)
        val options = com.azure.storage.blob.options.BlobParallelUploadOptions(com.azure.core.util.BinaryData.fromBytes(bytes))
            .setHeaders(com.azure.storage.blob.models.BlobHttpHeaders().setContentType("image/jpeg"))
        blob.uploadWithResponse(options, Duration.ofSeconds(30), com.azure.core.util.Context.NONE)
    }

    /**
     * Uploads a finished export file from disk (lane reports-parity-2): streamed by the SDK, so a national monthly workbook is never held in the heap. The content type
     * is the caller's and the timeout is 15 minutes ([putBytes] is for a photo: `image/jpeg` in 30 seconds). Proven only in the final account; CI uses the in-memory store.
     */
    fun putFile(blobPath: String, file: java.nio.file.Path, contentType: String, downloadName: String? = null) {
        require(blobPath.isNotBlank() && !blobPath.startsWith("/") && ".." !in blobPath.split('/')) { "invalid blob path" }
        val blob = service.getBlobContainerClient(container).getBlobClient(blobPath)
        val options = com.azure.storage.blob.options.BlobParallelUploadOptions(com.azure.core.util.BinaryData.fromFile(file))
            // Small blocks, two at a time: a national file is about 100 MB and the worker has 512 MB for everything.
            .setParallelTransferOptions(com.azure.storage.blob.models.ParallelTransferOptions().setBlockSizeLong(4L * 1024 * 1024).setMaxSingleUploadSizeLong(4L * 1024 * 1024).setMaxConcurrency(2))
            .setHeaders(com.azure.storage.blob.models.BlobHttpHeaders().setContentType(contentType)
                .setContentDisposition(downloadName?.let { n -> "attachment; filename=\"${n.filter { c -> c in ' '..'~' && c != '"' && c != '\\' }}\"" }))
        blob.uploadWithResponse(options, Duration.ofMinutes(15), com.azure.core.util.Context.NONE)
    }

    /**
     * The bytes of one small blob read with the api's managed identity (GET /v1/sku-images/{asset_id}, PARITY-SPEC
     * s2.6); null when the blob is missing or larger than [maxBytes] (checked on the properties before any download).
     */
    fun readBytes(blobPath: String, maxBytes: Long): ByteArray? {
        require(blobPath.isNotBlank() && !blobPath.startsWith("/") && ".." !in blobPath.split('/')) { "invalid blob path" }
        val blob = service.getBlobContainerClient(container).getBlobClient(blobPath)
        val size = try { blob.properties.blobSize } catch (e: com.azure.storage.blob.models.BlobStorageException) {
            if (e.statusCode == 404) return null else throw e
        }
        if (size > maxBytes) return null
        return blob.downloadContent().toBytes().takeIf { it.size <= maxBytes }
    }

    /** Read on that one blob until `expiresAt` (supervisor photo reads, GET /v1/media/{media_uuid}/read-url: 5 min). */
    fun readSas(blobPath: String, expiresAt: Instant): String {
        require(expiresAt.isAfter(now())) { "expiresAt must be in the future" }
        return sign(blobPath, expiresAt.atOffset(ZoneOffset.UTC), BlobSasPermission().setReadPermission(true))
    }

    /** A fixed window (the bundle's tutorial links): same blob, same window, same text while the delegation key stands. */
    override fun readUrlBetween(blobPath: String, validFrom: Instant, validUntil: Instant): String =
        sign(blobPath, validUntil.atOffset(ZoneOffset.UTC), BlobSasPermission().setReadPermission(true), validFrom.atOffset(ZoneOffset.UTC))

    override fun readUrl(blobPath: String): String =
        sign(blobPath, now().plus(readTtl).atOffset(ZoneOffset.UTC), BlobSasPermission().setReadPermission(true))

    companion object {
        /**
         * The issuer for this environment, or null when blob storage is not configured (local runs, CI image smoke).
         * Reads ARON_BLOB_ACCOUNT and ARON_BLOB_CONTAINER_MEDIA (infra/apps.bicep); AZURE_CLIENT_ID picks the
         * user-assigned managed identity. Building it makes no network call; the first SAS fetches the key.
         */
        fun fromEnvironment(containerVar: String = "ARON_BLOB_CONTAINER_MEDIA", defaultContainer: String = "media", env: (String) -> String? = System::getenv): AzureBlobSasIssuer? {
            val account = env("ARON_BLOB_ACCOUNT")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val container = env(containerVar)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultContainer
            val credential: TokenCredential = DefaultAzureCredentialBuilder()
                .apply { env("AZURE_CLIENT_ID")?.takeIf { it.isNotBlank() }?.let { managedIdentityClientId(it) } }
                .build()
            val service = BlobServiceClientBuilder().endpoint("https://$account.blob.core.windows.net").credential(credential).buildClient()
            return AzureBlobSasIssuer(service, container, { start, expiry -> service.getUserDelegationKey(start, expiry) })
        }
    }
}
