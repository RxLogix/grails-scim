package grails.plugins.scim.security

import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant

/**
 * PVS-108066: verifies Gen 3 OAuth HS256 JWTs on SCIM requests.
 *
 * <p><b>Discriminator:</b> the presence of an {@code aud} claim. Gen 2 tokens do not carry {@code aud};
 * Gen 3 OAuth tokens always do (e.g. "PVS"). When {@code aud} is absent the method returns {@code null},
 * signalling the caller to fall through to the Gen 2 / Gen 1 verification path.</p>
 *
 * <p>All configuration (signing secret, expected audience, per-tenant auth method and SCIM enabled flag)
 * is read through {@link ScimOAuthConfigResolver}, whose default implementation reads
 * {@code grailsApplication.config} (populated from CMT).</p>
 *
 * <p>Auto-registered as a Spring bean by {@code GrailsScimGrailsPlugin.doWithSpring()}.</p>
 */
@CompileStatic
@Slf4j
class ScimOAuthBearerVerifier {

    static final String EXPECTED_ISSUER = 'pv-admin'
    static final String REQUIRED_SCOPE = 'scim'
    static final long DEFAULT_CLOCK_SKEW_SECONDS = 60L
    static final int MAX_TOKEN_LENGTH = 8192

    private static final String MAC_ALGORITHM = 'HmacSHA256'
    private static final Base64.Decoder URL_DECODER = Base64.urlDecoder
    private static final String GENERIC_FAILURE = 'Invalid OAuth token'

    ScimOAuthConfigResolver scimOAuthConfigResolver

    // ── Result ──

    static final class Result {
        final boolean valid
        final String tenantId
        final String jti
        final String reason

        private Result(boolean valid, String tenantId, String jti, String reason) {
            this.valid = valid
            this.tenantId = tenantId
            this.jti = jti
            this.reason = reason
        }

        boolean isInvalid() { !valid }

        static Result valid(String tenantId, String jti) {
            new Result(true, tenantId, jti, null)
        }

        static Result invalid(String reason) {
            new Result(false, null, null, reason)
        }
    }

    /**
     * Verifies a bearer token as a Gen 3 OAuth JWT.
     *
     * @return {@link Result} if this is an OAuth token (has {@code aud} claim),
     *         {@code null} if not an OAuth token (no {@code aud} — let Gen 2 / Gen 1 handle it).
     */
    Result verify(String token) {
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            return null
        }

        // 1. Structural check — must look like a JWT (3 dot-separated parts)
        String[] parts = token.split('\\.', -1)
        if (parts.length != 3 || parts.any { String p -> p.isEmpty() }) {
            return null
        }

        // 2. Decode header and payload (unverified) to check discriminator
        Map header
        Map payload
        try {
            header = decodeJson(parts[0])
            payload = decodeJson(parts[1])
        } catch (Exception ignored) {
            return null
        }

        // 3. Discriminator: aud claim present → OAuth token. Absent → not ours.
        Object audClaim = payload.get('aud')
        if (audClaim == null) {
            return null
        }

        // From here on, this IS an OAuth token — return Result, never null.

        // 4. Header must be HS256
        if (header.get('alg') != 'HS256') {
            log.debug('OAuth token rejected: unexpected algorithm {}', header.get('alg'))
            return Result.invalid(GENERIC_FAILURE)
        }

        // 5. Extract tenantId from claims
        String tenantId = asTenantIdString(payload.get('tid'))
        if (tenantId == null) {
            log.debug('OAuth token rejected: missing or invalid tenantId claim')
            return Result.invalid(GENERIC_FAILURE)
        }

        // 6. Check auth method for this tenant
        if (scimOAuthConfigResolver == null) {
            log.warn('OAuth token rejected: no ScimOAuthConfigResolver available')
            return Result.invalid(GENERIC_FAILURE)
        }

        String authMethod = scimOAuthConfigResolver.getAuthMethod(tenantId)
        if (authMethod != 'oauth') {
            log.debug('OAuth token rejected: tenant {} auth method is {} (not oauth)', tenantId, authMethod ?: 'jwt')
            return Result.invalid('OAuth not enabled for this tenant')
        }

        // 7. Check SCIM enabled for this tenant
        if (!scimOAuthConfigResolver.isScimEnabled(tenantId)) {
            log.debug('OAuth token rejected: SCIM disabled for tenant {}', tenantId)
            return Result.invalid('SCIM is not enabled')
        }

        // 8. Get signing secret
        byte[] secret = scimOAuthConfigResolver.getSigningSecret()
        if (secret == null || secret.length == 0) {
            log.warn('OAuth token rejected: signing secret not configured')
            return Result.invalid(GENERIC_FAILURE)
        }

        // 9. Verify HS256 signature
        byte[] expectedSig = hmac(secret, (parts[0] + '.' + parts[1]).getBytes(StandardCharsets.US_ASCII))
        byte[] presentedSig
        try {
            presentedSig = URL_DECODER.decode(parts[2])
        } catch (IllegalArgumentException ignored) {
            log.debug('OAuth token rejected: malformed signature')
            return Result.invalid(GENERIC_FAILURE)
        }
        if (!MessageDigest.isEqual(expectedSig, presentedSig)) {
            log.debug('OAuth token rejected: signature mismatch')
            return Result.invalid(GENERIC_FAILURE)
        }

        // 10. Validate issuer
        if (payload.get('iss') != EXPECTED_ISSUER) {
            log.debug('OAuth token rejected: unexpected issuer {}', payload.get('iss'))
            return Result.invalid(GENERIC_FAILURE)
        }

        // 11. Validate audience
        String expectedAud = scimOAuthConfigResolver.getExpectedAud()
        if (!expectedAud || !audienceContains(audClaim, expectedAud)) {
            log.debug('OAuth token rejected: audience {} does not contain {}', audClaim, expectedAud)
            return Result.invalid(GENERIC_FAILURE)
        }

        // 12. Validate expiry
        Long exp = asLong(payload.get('exp'))
        long nowSeconds = Instant.now().epochSecond
        if (exp == null || nowSeconds > exp + DEFAULT_CLOCK_SKEW_SECONDS) {
            log.debug('OAuth token rejected: expired')
            return Result.invalid(GENERIC_FAILURE)
        }

        // 13. Validate scope
        String scope = payload.get('scope') as String
        if (!scope || !scopeContains(scope, REQUIRED_SCOPE)) {
            log.debug('OAuth token rejected: scope {} does not contain {}', scope, REQUIRED_SCOPE)
            return Result.invalid(GENERIC_FAILURE)
        }

        String jti = payload.get('jti') as String
        log.trace('OAuth token accepted for tenant {} jti={}', tenantId, jti)
        return Result.valid(tenantId, jti)
    }

    // ── Helpers ──

    private static Map decodeJson(String base64url) {
        byte[] bytes = URL_DECODER.decode(base64url)
        Object parsed = new JsonSlurper().parseText(new String(bytes, StandardCharsets.UTF_8))
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException('Not a JSON object')
        }
        return (Map) parsed
    }

    private static byte[] hmac(byte[] secret, byte[] data) {
        Mac mac = Mac.getInstance(MAC_ALGORITHM)
        mac.init(new SecretKeySpec(secret, MAC_ALGORITHM))
        mac.doFinal(data)
    }

    /** Accepts both String and List audience claims per RFC 7519 §4.1.3. */
    private static boolean audienceContains(Object aud, String expected) {
        if (aud instanceof String) {
            return aud == expected
        }
        if (aud instanceof Collection) {
            return ((Collection) aud).contains(expected)
        }
        return false
    }

    /** Space-separated scope check per RFC 6749 §3.3. */
    private static boolean scopeContains(String scope, String required) {
        scope.trim().split('\\s+').any { String s -> s == required }
    }

    private static String asTenantIdString(Object value) {
        if (value instanceof Number) {
            return value.toString()
        }
        if (value instanceof String && !((String) value).isEmpty()) {
            return (String) value
        }
        return null
    }

    private static Long asLong(Object value) {
        value instanceof Number ? ((Number) value).longValue() : null
    }
}
