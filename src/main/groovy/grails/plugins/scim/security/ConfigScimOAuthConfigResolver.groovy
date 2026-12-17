package grails.plugins.scim.security

import grails.core.GrailsApplication
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Default {@link ScimOAuthConfigResolver} reading from {@code grailsApplication.config}.
 *
 * <ul>
 *   <li>{@code grails.scim.oauth.jwt.secret} — global base64 HS256 signing secret (at least 32 bytes decoded)</li>
 *   <li>{@code grails.scim.oauth.expected_aud} — this app's audience identifier (e.g. "PVS")</li>
 *   <li>{@code <tenantId>.grails.scim.auth.method} — per-tenant: "jwt" or "oauth"</li>
 *   <li>{@code <tenantId>.grails.scim.enabled} — per-tenant SCIM kill switch</li>
 * </ul>
 *
 * A signing secret that is not valid base64 or is too short is logged once and treated as absent.
 */
@CompileStatic
@Slf4j
class ConfigScimOAuthConfigResolver implements ScimOAuthConfigResolver {

    static final String SIGNING_SECRET_KEY = 'grails.scim.oauth.jwt.secret'
    static final String EXPECTED_AUD_KEY = 'grails.scim.oauth.expected_aud'
    static final String AUTH_METHOD_INFIX = '.grails.scim.auth.method'
    static final String SCIM_ENABLED_INFIX = '.grails.scim.enabled'
    static final int MIN_SECRET_LENGTH = 32

    GrailsApplication grailsApplication

    private final AtomicBoolean reportedInvalidSecret = new AtomicBoolean(false)

    @Override
    byte[] getSigningSecret() {
        String configured = grailsApplication.config.getProperty(SIGNING_SECRET_KEY, String)
        if (!configured) {
            return null
        }
        byte[] decoded = decodeSecret(configured.trim())
        if (decoded == null && reportedInvalidSecret.compareAndSet(false, true)) {
            log.error('Configured value for {} is not a valid base64 secret of at least {} bytes', SIGNING_SECRET_KEY, MIN_SECRET_LENGTH)
        }
        return decoded
    }

    @Override
    String getExpectedAud() {
        grailsApplication.config.getProperty(EXPECTED_AUD_KEY, String)
    }

    @Override
    String getAuthMethod(String tenantId) {
        if (!tenantId) {
            return null
        }
        grailsApplication.config.getProperty(tenantId + AUTH_METHOD_INFIX, String)
    }

    @Override
    boolean isScimEnabled(String tenantId) {
        if (!tenantId) {
            return false
        }
        Boolean enabled = grailsApplication.config.getProperty(tenantId + SCIM_ENABLED_INFIX, Boolean)
        return enabled != null && enabled
    }

    private static byte[] decodeSecret(String value) {
        try {
            byte[] decoded = Base64.decoder.decode(value)
            return decoded.length >= MIN_SECRET_LENGTH ? decoded : null
        } catch (IllegalArgumentException ignored) {
            return null
        }
    }
}
