package grails.plugins.scim.security

import groovy.json.JsonOutput
import spock.lang.Specification
import spock.lang.Unroll

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.nio.charset.StandardCharsets
import java.time.Instant

class ScimOAuthBearerVerifierSpec extends Specification {

    static final byte[] SECRET = new byte[32].with { new Random(99).nextBytes(it); it }
    static final long NOW = Instant.now().epochSecond

    ScimOAuthConfigResolver configResolver = Mock(ScimOAuthConfigResolver) {
        getSigningSecret() >> SECRET
        getExpectedAud() >> 'PVS'
        getAuthMethod(_) >> 'oauth'
        isScimEnabled(_) >> true
    }

    ScimOAuthBearerVerifier verifier = new ScimOAuthBearerVerifier(scimOAuthConfigResolver: configResolver)

    // ── Helper: build a signed HS256 JWT ──

    private static String buildToken(Map headerOverrides = [:], Map payloadOverrides = [:], byte[] signingSecret = SECRET) {
        Map header = [alg: 'HS256', typ: 'JWT'] + headerOverrides
        Map payload = [
            iss     : 'pv-admin',
            sub     : 'test-client-id',
            aud     : 'PVS',
            tid     : 42,
            scope   : 'scim',
            iat     : NOW - 10,
            exp     : NOW + 3600
        ] + payloadOverrides
        String h = b64url(JsonOutput.toJson(header))
        String p = b64url(JsonOutput.toJson(payload))
        String sig = b64urlBytes(hmac(signingSecret, (h + '.' + p).getBytes(StandardCharsets.US_ASCII)))
        return h + '.' + p + '.' + sig
    }

    // ── Discrimination: returns null for non-OAuth tokens ──

    void "returns null for token without aud claim (Gen 2 token)"() {
        given:
        String token = buildToken([:], [aud: null])

        expect:
        verifier.verify(token) == null
    }

    void "returns null for non-JWT string"() {
        expect:
        verifier.verify('not-a-jwt') == null
    }

    void "returns null for two-part token"() {
        expect:
        verifier.verify('a.b') == null
    }

    void "returns null for null token"() {
        expect:
        verifier.verify(null) == null
    }

    void "returns null for empty token"() {
        expect:
        verifier.verify('') == null
    }

    void "returns null for token exceeding max length"() {
        expect:
        verifier.verify('a.' + ('b' * 9000) + '.c') == null
    }

    // ── Valid token ──

    void "accepts valid OAuth token"() {
        given:
        String token = buildToken([:], [jti: 'unique-token-id'])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result != null
        result.valid
        result.tenantId == '42'
        result.jti == 'unique-token-id'
    }

    void "accepts token with list audience containing expected aud"() {
        given:
        String token = buildToken([:], [aud: ['PVS', 'PVR']])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.valid
        result.tenantId == '42'
    }

    void "accepts token with string tid"() {
        given:
        String token = buildToken([:], [tid: '42'])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.valid
        result.tenantId == '42'
    }

    // ── Signature verification ──

    void "rejects token with wrong signature"() {
        given:
        byte[] wrongSecret = new byte[32].with { new Random(1).nextBytes(it); it }
        String token = buildToken([:], [:], wrongSecret)

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result != null
        result.invalid
    }

    void "rejects token with tampered payload"() {
        given:
        String token = buildToken()
        String[] parts = token.split('\\.')
        String forgedPayload = b64url(JsonOutput.toJson([iss: 'pv-admin', aud: 'PVS', tid: 999, scope: 'scim', exp: NOW + 3600]))

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(parts[0] + '.' + forgedPayload + '.' + parts[2])

        then:
        result.invalid
    }

    // ── Claim validation ──

    void "rejects token with wrong issuer"() {
        given:
        String token = buildToken([:], [iss: 'wrong-issuer'])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    void "rejects token with wrong audience"() {
        given:
        String token = buildToken([:], [aud: 'PVR'])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    void "rejects expired token beyond clock skew"() {
        given:
        String token = buildToken([:], [exp: NOW - 61])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    void "accepts token expired within clock skew"() {
        given:
        String token = buildToken([:], [exp: NOW - 30])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.valid
    }

    void "rejects token without exp claim"() {
        given:
        String token = buildToken([:], [exp: null])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    void "rejects token with wrong scope"() {
        given:
        String token = buildToken([:], [scope: 'admin'])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    void "rejects token without scope"() {
        given:
        String token = buildToken([:], [scope: null])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    void "accepts token with multiple scopes including scim"() {
        given:
        String token = buildToken([:], [scope: 'scim email'])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.valid
    }

    void "rejects token without tid"() {
        given:
        String token = buildToken([:], [tid: null])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    // ── Algorithm check ──

    void "rejects non-HS256 algorithm"() {
        given:
        String token = buildToken([alg: 'RS256'], [:])

        when:
        ScimOAuthBearerVerifier.Result result = verifier.verify(token)

        then:
        result.invalid
    }

    // ── Config resolver checks ──

    void "rejects token when auth method is jwt (not oauth)"() {
        given:
        ScimOAuthConfigResolver jwtResolver = Mock(ScimOAuthConfigResolver) {
            getSigningSecret() >> SECRET
            getExpectedAud() >> 'PVS'
            getAuthMethod(_) >> 'jwt'
            isScimEnabled(_) >> true
        }
        ScimOAuthBearerVerifier v = new ScimOAuthBearerVerifier(scimOAuthConfigResolver: jwtResolver)
        String token = buildToken()

        when:
        ScimOAuthBearerVerifier.Result result = v.verify(token)

        then:
        result.invalid
    }

    void "rejects token when auth method is null (defaults to jwt)"() {
        given:
        ScimOAuthConfigResolver nullMethodResolver = Mock(ScimOAuthConfigResolver) {
            getSigningSecret() >> SECRET
            getExpectedAud() >> 'PVS'
            getAuthMethod(_) >> null
            isScimEnabled(_) >> true
        }
        ScimOAuthBearerVerifier v = new ScimOAuthBearerVerifier(scimOAuthConfigResolver: nullMethodResolver)
        String token = buildToken()

        when:
        ScimOAuthBearerVerifier.Result result = v.verify(token)

        then:
        result.invalid
    }

    void "rejects token when SCIM is disabled for tenant"() {
        given:
        ScimOAuthConfigResolver disabledResolver = Mock(ScimOAuthConfigResolver) {
            getSigningSecret() >> SECRET
            getExpectedAud() >> 'PVS'
            getAuthMethod(_) >> 'oauth'
            isScimEnabled(_) >> false
        }
        ScimOAuthBearerVerifier v = new ScimOAuthBearerVerifier(scimOAuthConfigResolver: disabledResolver)
        String token = buildToken()

        when:
        ScimOAuthBearerVerifier.Result result = v.verify(token)

        then:
        result.invalid
    }

    void "rejects token when signing secret is not configured"() {
        given:
        ScimOAuthConfigResolver noSecretResolver = Mock(ScimOAuthConfigResolver) {
            getSigningSecret() >> null
            getExpectedAud() >> 'PVS'
            getAuthMethod(_) >> 'oauth'
            isScimEnabled(_) >> true
        }
        ScimOAuthBearerVerifier v = new ScimOAuthBearerVerifier(scimOAuthConfigResolver: noSecretResolver)
        String token = buildToken()

        when:
        ScimOAuthBearerVerifier.Result result = v.verify(token)

        then:
        result.invalid
    }

    void "rejects token when expected aud is not configured"() {
        given:
        ScimOAuthConfigResolver noAudResolver = Mock(ScimOAuthConfigResolver) {
            getSigningSecret() >> SECRET
            getExpectedAud() >> null
            getAuthMethod(_) >> 'oauth'
            isScimEnabled(_) >> true
        }
        ScimOAuthBearerVerifier v = new ScimOAuthBearerVerifier(scimOAuthConfigResolver: noAudResolver)
        String token = buildToken()

        when:
        ScimOAuthBearerVerifier.Result result = v.verify(token)

        then:
        result.invalid
    }

    void "returns null when config resolver is not wired"() {
        given:
        ScimOAuthBearerVerifier v = new ScimOAuthBearerVerifier()
        String token = buildToken()

        when:
        ScimOAuthBearerVerifier.Result result = v.verify(token)

        then: 'has aud so recognised as OAuth, but no resolver → invalid'
        result.invalid
    }

    // ── Helpers ──

    private static String b64url(String s) {
        Base64.urlEncoder.withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8))
    }

    private static String b64urlBytes(byte[] bytes) {
        Base64.urlEncoder.withoutPadding().encodeToString(bytes)
    }

    private static byte[] hmac(byte[] secret, byte[] data) {
        Mac mac = Mac.getInstance('HmacSHA256')
        mac.init(new SecretKeySpec(secret, 'HmacSHA256'))
        mac.doFinal(data)
    }
}
