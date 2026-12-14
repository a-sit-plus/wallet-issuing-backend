package at.asitplus.wallet.backend

import at.asitplus.catching
import at.asitplus.openid.AuthenticationRequestParameters
import at.asitplus.openid.CredentialResponseParameters
import at.asitplus.openid.JarRequestParameters
import at.asitplus.openid.TokenResponseParameters
import at.asitplus.signum.indispensable.josef.JsonWebToken
import at.asitplus.wallet.backend.auth.SpringSecurityAuthenticationSupplier.toOidcUserInfoExtended
import at.asitplus.wallet.backend.data.OidcIssuerCredentialDataProvider
import at.asitplus.wallet.lib.agent.EphemeralKeyWithSelfSignedCert
import at.asitplus.wallet.lib.agent.EphemeralKeyWithoutCert
import at.asitplus.wallet.lib.jws.JwsHeaderCertOrJwk
import at.asitplus.wallet.lib.jws.SignJwt
import at.asitplus.wallet.lib.jws.SignJwtFun
import at.asitplus.wallet.lib.oauth2.DPoP
import at.asitplus.wallet.lib.oauth2.OAuth2Client
import at.asitplus.wallet.lib.oauth2.RequestInfo
import at.asitplus.wallet.lib.oauth2.SimpleAuthorizationService
import at.asitplus.wallet.lib.oidvci.BuildDPoPHeader
import at.asitplus.wallet.lib.oidvci.JwtProofCreator
import at.asitplus.wallet.lib.oidvci.OpenId4VciClient
import at.asitplus.wallet.lib.oidvci.OpenId4VciClient.RequestOptions
import at.asitplus.wallet.lib.oidvci.OpenId4VciServer
import at.asitplus.wallet.lib.openid.AuthenticationResponseResult
import com.benasher44.uuid.uuid4
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import org.springframework.security.core.context.SecurityContextHolder

class Client {

    val randomKeyAdapter = EphemeralKeyWithSelfSignedCert()

    val oauth2Client = OAuth2Client()

    val oid4vciClient = OpenId4VciClient(
        proofCreators = listOf(JwtProofCreator(randomKeyAdapter, clientId = oauth2Client.clientId))
    )

}

/** Exercise the authorization-code path through the PAR endpoint required by current VC-K. */
suspend fun SimpleAuthorizationService.pushedRequest(request: AuthenticationRequestParameters): JarRequestParameters {
    val pushed = par(request, null).getOrThrow()
    return JarRequestParameters(clientId = request.clientId.shouldNotBeNull(), requestUri = pushed.requestUri.shouldNotBeNull())
}

/**
 * Runs the whole issuance flow for [requestOptions] against the internal authorization server, taking the user from
 * the current Spring Security context, and returns the credential response.
 */
suspend fun loadCredential(
    credentialIssuer: OpenId4VciServer,
    authorizationServer: SimpleAuthorizationService,
    requestOptions: RequestOptions,
    lifetime: Duration = 1.minutes,
    vctIntegrity: (String) -> String? = { null },
): CredentialResponseParameters {
    val client = Client()
    val signDpop: SignJwtFun<JsonWebToken> = SignJwt(EphemeralKeyWithoutCert(), JwsHeaderCertOrJwk())
    val state = uuid4().toString()
    val credentialFormat = OpenId4VciClient
        .selectSupportedCredentialFormat(requestOptions, credentialIssuer.metadata)
        .shouldNotBeNull()
    val scope = credentialFormat.scope
    val authnRequest = client.oauth2Client.createAuthRequest(state, authorizationDetails = null, scope = scope)
    val authorizationCode = authorizationServer.authorize(authorizationServer.pushedRequest(authnRequest)) {
        catching {
            toOidcUserInfoExtended(SecurityContextHolder.getContext().authentication)
                ?: throw IllegalArgumentException("No authenticated user")
        }
    }.getOrThrow()
    authorizationCode.shouldBeInstanceOf<AuthenticationResponseResult.Redirect>()
    val tokenRequest = client.oauth2Client.createTokenRequestParameters(
        OAuth2Client.AuthorizationForToken.Code(authorizationCode.params.shouldNotBeNull().code.shouldNotBeNull()),
        state = state,
        authorizationDetails = null,
        scope = scope
    )
    val accessToken: TokenResponseParameters = authorizationServer.token(
        request = tokenRequest,
        httpRequest = RequestInfo(
            url = Paths.TokenUrl,
            method = HttpMethod.Post,
            headers = headersOf(HttpHeaders.DPoP, BuildDPoPHeader(
                signDpop = signDpop,
                url = Paths.TokenUrl,
                httpMethod = HttpMethod.Post.value,
                nonce = authorizationServer.getDpopNonce(),
            ).toString())
        )
    ).getOrThrow()
    val credentialRequest = client.oid4vciClient.createCredential(
        tokenResponse = accessToken,
        metadata = credentialIssuer.metadata,
        credentialFormat = credentialFormat,
        clientNonce = credentialIssuer.nonceWithDpopNonce().getOrThrow().response.clientNonce
    ).getOrThrow()
    return credentialIssuer.credential(
        authorizationHeader = accessToken.toHttpHeaderValue(),
        params = credentialRequest.first(),
        credentialDataProvider = OidcIssuerCredentialDataProvider(lifetime = lifetime, vctIntegrity = vctIntegrity),
        request = RequestInfo(
            url = credentialIssuer.metadata.credentialEndpointUrl.shouldNotBeNull(),
            method = HttpMethod.Post,
            headers = headersOf(HttpHeaders.DPoP, BuildDPoPHeader(
                signDpop = signDpop,
                url = credentialIssuer.metadata.credentialEndpointUrl.shouldNotBeNull(),
                accessToken = accessToken.accessToken,
                nonce = authorizationServer.getDpopNonce(),
            ).toString()),
        ),
    ).getOrThrow()
        .shouldBeInstanceOf<OpenId4VciServer.CredentialResponse.Plain>()
        .response
}
