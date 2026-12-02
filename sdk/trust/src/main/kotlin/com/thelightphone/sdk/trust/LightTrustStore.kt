package com.thelightphone.sdk.trust

import java.io.IOException

class SignedTrustBundle(bytes: ByteArray, signature: ByteArray) {
    private val payload = bytes.copyOf()
    private val detached = signature.copyOf()
    val bytes: ByteArray
        get() = payload.copyOf()

    val signature: ByteArray
        get() = detached.copyOf()

    internal fun hasSameContent(other: SignedTrustBundle): Boolean =
        payload.contentEquals(other.payload) && detached.contentEquals(other.detached)
}

/**
 * Implementations atomically replace the whole record. A failure before replacement leaves the old
 * record intact. The file backend signals an already visible replacement whose durability could not
 * be confirmed with [TrustWriteDurabilityUnknown].
 */
interface TrustPersistence {
    fun read(): SignedTrustBundle?

    fun write(bundle: SignedTrustBundle)
}

internal class TrustWriteDurabilityUnknown(cause: Exception) :
    IOException("Trust bundle was replaced but its durability could not be confirmed", cause)

/** A problem [LightTrustStore.open] recovered from without failing. */
sealed interface TrustRecordIssue {
    val reason: TrustFailure

    /** The saved record was unreadable or failed verification, so it was treated as missing. */
    data class Ignored(override val reason: TrustFailure) : TrustRecordIssue

    /** The opened bundle could not be saved; it is served from memory until the next start. */
    data class NotSaved(override val reason: TrustFailure) : TrustRecordIssue
}

data class TrustState(val bundle: LightTrustBundle?, val trustedStampCerts: Set<String>) {
    val version: Long?
        get() = bundle?.version
}

/**
 * Create only one LightTrustStore per persistence backend. Each instance tracks the last accepted
 * version in memory. Two instances sharing storage could overwrite a newer bundle using an outdated
 * version check.
 *
 * The persisted bundle's signed version field is also the version floor, keeping the bundle and its
 * floor together in one atomic write.
 */
class LightTrustStore
private constructor(
    private val verifier: LightTrustBundleVerifier,
    private val persistence: TrustPersistence,
    imagePins: Set<String>,
    initial: LightTrustBundle?,
) : TrustStore {
    private val pins = frozenSet(imagePins)
    private var accepted = stateFor(initial)

    @Synchronized override fun state(): TrustState = accepted

    @Synchronized
    override fun accept(input: SignedTrustBundle): TrustResult<TrustState> {
        val result = verifier.verify(input.bytes, input.signature)
        if (result is TrustResult.Failure) return result

        val bundle = (result as TrustResult.Success).value
        val floor = accepted.version
        if (floor != null && bundle.version <= floor) {
            return TrustResult.Failure(TrustFailure.VersionNotNewer(bundle.version, floor))
        }
        try {
            persistence.write(input)
        } catch (_: TrustWriteDurabilityUnknown) {
            accepted = stateFor(bundle)
            return TrustResult.Failure(TrustFailure.PersistenceDurabilityUnknown(bundle.version))
        } catch (_: Exception) {
            return TrustResult.Failure(TrustFailure.PersistenceFailed)
        }
        accepted = stateFor(bundle)
        return TrustResult.Success(accepted)
    }

    private fun stateFor(bundle: LightTrustBundle?): TrustState =
        TrustState(
            bundle,
            frozenSet(
                (pins + (bundle?.trustedStampCerts ?: emptySet())) -
                    (bundle?.revokedStampCerts ?: emptySet())
            ),
        )

    companion object {
        private data class VerifiedBundle(val signed: SignedTrustBundle, val bundle: LightTrustBundle)

        /**
         * Opens the newer of [imageBundle] and the saved record. A saved record that can't be read
         * or verified is treated as missing, so the store starts from [imageBundle] (or empty) and
         * the next accepted bundle replaces the record. Only an invalid [imageBundle] or
         * [imagePins] fails. A discarded record and a failed save are passed to [report].
         */
        fun open(
            verifier: LightTrustBundleVerifier,
            persistence: TrustPersistence,
            imagePins: Set<String>,
            imageBundle: SignedTrustBundle? = null,
            report: (TrustRecordIssue) -> Unit = {},
        ): TrustResult<LightTrustStore> {
            if (imagePins.any { !Regex("[0-9a-f]{64}").matches(it) }) {
                return TrustResult.Failure(TrustFailure.InvalidField("imagePins"))
            }
            val image =
                imageBundle?.let { signed ->
                    when (val result = verifier.verify(signed.bytes, signed.signature)) {
                        is TrustResult.Failure -> return result
                        is TrustResult.Success -> VerifiedBundle(signed, result.value)
                    }
                }
            val disk =
                try {
                    persistence.read()?.let { signed ->
                        when (val result = verifier.verify(signed.bytes, signed.signature)) {
                            is TrustResult.Failure ->
                                null.also { report(TrustRecordIssue.Ignored(result.reason)) }
                            is TrustResult.Success -> VerifiedBundle(signed, result.value)
                        }
                    }
                } catch (error: Exception) {
                    val detail = error.message ?: error::class.java.simpleName
                    null.also { report(TrustRecordIssue.Ignored(TrustFailure.UnreadableRecord(detail))) }
                }
            // the image wins a tie
            val winner =
                if (disk != null && (image == null || disk.bundle.version > image.bundle.version)) disk
                else image
            // persist the chosen bundle so its version floor survives restart; if that fails, the
            // next start picks the same winner again, so serving it from memory is safe
            if (winner != null && (disk == null || !winner.signed.hasSameContent(disk.signed))) {
                try {
                    persistence.write(winner.signed)
                } catch (_: TrustWriteDurabilityUnknown) {
                    report(
                        TrustRecordIssue.NotSaved(
                            TrustFailure.PersistenceDurabilityUnknown(winner.bundle.version)
                        )
                    )
                } catch (_: Exception) {
                    report(TrustRecordIssue.NotSaved(TrustFailure.PersistenceFailed))
                }
            }
            return TrustResult.Success(LightTrustStore(verifier, persistence, imagePins, winner?.bundle))
        }
    }
}
