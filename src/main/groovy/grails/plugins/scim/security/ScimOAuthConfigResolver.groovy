package grails.plugins.scim.security

import groovy.transform.CompileStatic

/**
 * Resolves OAuth configuration needed by {@link ScimOAuthBearerVerifier}.
 * The default {@link ConfigScimOAuthConfigResolver} reads from
 * {@code grailsApplication.config} (populated from CMT in PVS/PVR/PVCM).
 * Host applications may override the bean with a custom implementation.
 */
@CompileStatic
interface ScimOAuthConfigResolver {

    /** Global HS256 signing secret (raw bytes, decoded from base64 {@code grails.scim.oauth.jwt.secret}). */
    byte[] getSigningSecret()

    /** Expected audience claim for this app (e.g. "PVS", "PVR", "PVCM"). */
    String getExpectedAud()

    /** Per-tenant auth method: {@code "jwt"} or {@code "oauth"}. Null treated as {@code "jwt"}. */
    String getAuthMethod(String tenantId)

    /** Per-tenant SCIM enabled flag ({@code grails.scim.enabled}). */
    boolean isScimEnabled(String tenantId)
}
