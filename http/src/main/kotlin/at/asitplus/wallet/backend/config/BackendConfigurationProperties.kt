package at.asitplus.wallet.backend.config

import at.asitplus.openid.DisplayLogoProperties
import at.asitplus.openid.DisplayProperties
import at.asitplus.wallet.lib.etsi.LoTEStage
import at.asitplus.wallet.lib.etsi.LoteProfile
import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.net.URL
import kotlin.time.Duration

@ConfigurationProperties(prefix = "backend")
data class BackendConfigurationProperties(
    /** Public URL of this instance, used for several URLs in messages sent to the Wallet. */
    val publicContext: URL = URI("http://localhost:8080").toURL(),
    /** Configuration for issued credentials. */
    val credentials: CredentialConfigurationProperties = CredentialConfigurationProperties(),
    /** Key used for signing issued credentials, and fallback for credentials absent from [credentialKeys]. */
    val issuerKey: KeyConfiguration = KeyConfiguration(),
    /** Optional key and certificate chain for JWT-signed issuer metadata (WRPAC). */
    val metadataKey: KeyConfiguration? = null,
    /** Optional Spring resource containing the compact WRPRC JWT to include in signed issuer metadata. */
    val metadataRegistrationCertificate: String? = null,
    /**
     * Signing key per credential, keyed by `vct` (SD-JWT) or ISO docType (mdoc).
     * Credentials not listed here are signed with [issuerKey].
     */
    val credentialKeys: Map<String, KeyConfiguration> = emptyMap(),
    /** Key used for signing authn requests for PID login */
    val verifierKey: KeyConfiguration = KeyConfiguration(),
    /** Profiles and stages of verified Lists of Trusted Entities, with custom anchors scoped per profile. */
    val trustLists: TrustListConfiguration = TrustListConfiguration(),
    /** Optional HAIP client authentication using Wallet Instance Attestations. */
    val walletAttestation: WalletAttestationConfiguration = WalletAttestationConfiguration(),
    /** Configure details about revocation lists. */
    val revocationList: RevocationListConfigurationProperties = RevocationListConfigurationProperties(),
    /** Issuer name for OID4VCI metadata. */
    val metadata: MetadataConfiguration = MetadataConfiguration(),
)

data class TrustListConfiguration(
    /** Only these profiles are loaded and authorized, including their custom anchors. */
    val profiles: Set<LoteProfile> = setOf(LoteProfile.WALLET, LoteProfile.PID),
    /** Commission trust infrastructure stages; empty permits custom anchors only. */
    val stages: List<LoTEStage> = listOf(LoTEStage.ACCEPTANCE, LoTEStage.DEVELOPMENT),
    /** Optional HTTPS URL overrides per enabled profile. */
    val urls: Map<LoteProfile, List<String>> = emptyMap(),
    /** Optional PEM anchors for authenticating LoTE signatures. */
    val signerCertificates: List<String> = emptyList(),
    /** Custom issuance and status anchors are authorized only for the profile they are configured under. */
    val trustedCertificates: Map<LoteProfile, TrustListCertificates> =
        listOf(LoteProfile.WALLET, LoteProfile.PID).associateWith {
            TrustListCertificates(
                issuance = listOf("classpath:certificates/asit-iaca-2026.pem"),
                status = listOf("classpath:certificates/asit-iaca-2026.pem"),
            )
        },
)

data class TrustListCertificates(
    val issuance: List<String> = emptyList(),
    val status: List<String> = emptyList(),
)

/** Old wallet URL/signer settings override their new equivalents when explicitly supplied. */
internal fun TrustListConfiguration.withWalletOverrides(wallet: WalletAttestationConfiguration) = copy(
    urls = wallet.walletProviderLoteUrls?.let { urls + (LoteProfile.WALLET to it) } ?: urls,
    signerCertificates = (signerCertificates + wallet.loteSignerCertificates).distinct(),
)

data class WalletAttestationConfiguration(
    /** When enabled, PAR and token requests require a WIA signed by a trusted Wallet Provider. */
    val enabled: Boolean = false,
    /** Legacy Wallet Provider URL override; otherwise use trustLists profiles/stages/URLs. */
    val walletProviderLoteUrls: List<String>? = null,
    /** Legacy additional LoTE signer anchors; prefer trustLists.signerCertificates. */
    val loteSignerCertificates: List<String> = emptyList(),
    /** Additional PEM-encoded Wallet Provider certificates or trust anchors. */
    val trustedCertificates: List<String> = emptyList(),
    /** Additional trust anchors for Key Attestation signatures. */
    val trustedKeyAttestationCertificates: List<String> = emptyList(),
    /**
     * When enabled, the `key_storage` values accepted in Key Attestations, published in `key_attestations_required`:
     * a Key Attestation has to contain one of them. Defaults to `iso_18045_high` and `iso_18045_moderate`; empty
     * accepts any.
     */
    val keyStorage: List<String> = DEFAULT_ATTACK_POTENTIAL_RESISTANCE,
    /** Like [keyStorage], for `user_authentication`. */
    val userAuthentication: List<String> = DEFAULT_ATTACK_POTENTIAL_RESISTANCE,
) {
    private companion object {
        /** The values of OpenID4VCI 1.0, D.2, of keys at least as resistant as a platform keystore declares. */
        val DEFAULT_ATTACK_POTENTIAL_RESISTANCE = listOf("iso_18045_high", "iso_18045_moderate")
    }
}

data class MetadataConfiguration(
    val name: String = "A-SIT Plus Wallet Issuer",
    val logo: String = "https://wallet.a-sit.plus/assets/images/logo.svg",
) {
    fun toDisplayProperties() = DisplayProperties(
        name = name,
        logo = DisplayLogoProperties(uri = logo)
    )
}

data class CredentialConfigurationProperties(
    /** Lifetime of the credentials issued, defaults to `P7D`. */
    private val lifetime: String = "P7D",
) {
    //eager evaluation → fail on load
    val lifeTime: Duration = Duration.parse(lifetime)
}

data class RevocationListConfigurationProperties(
    /** Lifetime of a single revocation list, defaults to `P7D`, i.e. 7 days. */
    private val lifetime: String = "P7D",
    /** Timeout after which to write revocation lists again, that have not been written recently, defaults to `P5D`. */
    private val regularWriteTimeout: String = "P5D",
    /**
     * Rate at which to check for dirty revocation lists that shall be written after a credential got revoked,
     * or after issuing used up the free indices of a list (see [minimumFreeIndices]), defaults to `PT10M`.
     */
    private val dirtyCheckRate: String = "PT10M",
    /**
     * Rate at which to check for outdated revocation lists that shall be written again, if nothing changed,
     * defaults to `PT1H`.
     */
    private val regularCheckRate: String = "PT1H",
    /**
     * Path at which the revocation lists shall be written to and read from, defaults to `cache/revocation-lists/`
     */
    val path: String = "cache/revocation-lists/",
    /**
     * Number of indices by which a revocation list grows, defaults to `1000`. Lists are published with valid entries
     * for indices not yet assigned, so newly issued credentials are covered by the list already published, and the
     * list need not be written on every issuance.
     */
    val capacityIncrement: Int = 1000,
    /**
     * Minimum number of unassigned indices a revocation list keeps, defaults to `500`. Once fewer are left, the
     * list grows by [capacityIncrement] and gets written on the next dirty check. Should exceed the number of
     * credentials issued per [dirtyCheckRate], since indices beyond the published list are not covered yet.
     */
    val minimumFreeIndices: Int = 500,
) {
    init {
        require(capacityIncrement > 0) { "capacityIncrement must be positive" }
        require(minimumFreeIndices >= 0) { "minimumFreeIndices must not be negative" }
    }

    val lifetimeDuration: Duration = Duration.parse(lifetime)
    val regularWriteTimeoutDuration: Duration = Duration.parse(regularWriteTimeout)
    val dirtyCheckRateDuration: Duration = Duration.parse(dirtyCheckRate)
    val regularCheckRateDuration: Duration = Duration.parse(regularCheckRate)
    private val basePath = path.let { if (it.endsWith("/")) it else "$it/" }

    /**
     * Cache directory for the CWT status list tokens of one status list group. The default group passes an empty
     * [slug], resolving to the legacy path, so cache files written by earlier versions stay valid.
     */
    fun cwtPath(slug: String = "") = basePath + "cwt/" + if (slug.isEmpty()) "" else "$slug/"

    /** Cache directory for the JWT status list tokens of one status list group, see [cwtPath]. */
    fun jwtPath(slug: String = "") = basePath + "jwt/" + if (slug.isEmpty()) "" else "$slug/"

    /**
     * Number of entries a revocation list has, when [maxIndex] is the highest index assigned so far: the smallest
     * multiple of [capacityIncrement] that leaves at least [minimumFreeIndices] indices after [maxIndex] unassigned.
     * Entry `0` is never assigned, since indices are 1-based.
     */
    fun statusListSize(maxIndex: Long): Long =
        ((maxIndex + minimumFreeIndices) / capacityIncrement + 1) * capacityIncrement
}

data class KeyConfiguration(
    val type: KeyType = KeyType.MEMORY,
    val file: KeyFileConfiguration? = null,
    val keystore: KeyStoreConfiguration? = null,
)

data class KeyFileConfiguration(
    val privateKey: URI,
    val publicKey: URI?,
    val certificate: URI?,
)

data class KeyStoreConfiguration(
    val path: URI,
    val type: String,
    val provider: String? = null,
    val password: String? = null,
    val alias: String,
    val aliasPassword: String? = null,
)

enum class KeyType {
    FILE,
    MEMORY,
    KEYSTORE,
}
