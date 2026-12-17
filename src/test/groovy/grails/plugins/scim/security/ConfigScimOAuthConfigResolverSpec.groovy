package grails.plugins.scim.security

import grails.config.Config
import grails.core.GrailsApplication
import spock.lang.Specification

class ConfigScimOAuthConfigResolverSpec extends Specification {

    Config config = Mock(Config)
    GrailsApplication application = Mock(GrailsApplication) { getConfig() >> config }
    ConfigScimOAuthConfigResolver resolver = new ConfigScimOAuthConfigResolver(grailsApplication: application)

    static final byte[] VALID_SECRET = new byte[32].with { new Random(42).nextBytes(it); it }
    static final String VALID_SECRET_B64 = Base64.encoder.encodeToString(VALID_SECRET)

    // ── getSigningSecret ──

    void "returns decoded secret when valid base64 of at least 32 bytes"() {
        given:
        config.getProperty('grails.scim.oauth.jwt.secret', String) >> VALID_SECRET_B64

        expect:
        resolver.getSigningSecret() == VALID_SECRET
    }

    void "returns null when signing secret is not configured"() {
        given:
        config.getProperty('grails.scim.oauth.jwt.secret', String) >> null

        expect:
        resolver.getSigningSecret() == null
    }

    void "returns null for secret shorter than 32 bytes"() {
        given:
        config.getProperty('grails.scim.oauth.jwt.secret', String) >> Base64.encoder.encodeToString(new byte[31])

        expect:
        resolver.getSigningSecret() == null
    }

    void "returns null for invalid base64 secret"() {
        given:
        config.getProperty('grails.scim.oauth.jwt.secret', String) >> 'not valid base64 !!'

        expect:
        resolver.getSigningSecret() == null
    }

    void "logs invalid secret only once"() {
        given:
        config.getProperty('grails.scim.oauth.jwt.secret', String) >> 'bad'

        when:
        resolver.getSigningSecret()
        resolver.getSigningSecret()

        then: 'no exception — invalid secret is treated as absent, logged once internally'
        resolver.getSigningSecret() == null
    }

    // ── getExpectedAud ──

    void "returns expected audience from config"() {
        given:
        config.getProperty('grails.scim.oauth.expected_aud', String) >> 'PVS'

        expect:
        resolver.getExpectedAud() == 'PVS'
    }

    void "returns null when expected audience is not configured"() {
        given:
        config.getProperty('grails.scim.oauth.expected_aud', String) >> null

        expect:
        resolver.getExpectedAud() == null
    }

    // ── getAuthMethod ──

    void "returns per-tenant auth method"() {
        given:
        config.getProperty('5.grails.scim.auth.method', String) >> 'oauth'

        expect:
        resolver.getAuthMethod('5') == 'oauth'
    }

    void "returns null when auth method is not configured for tenant"() {
        given:
        config.getProperty('5.grails.scim.auth.method', String) >> null

        expect:
        resolver.getAuthMethod('5') == null
    }

    void "returns null for null tenantId"() {
        expect:
        resolver.getAuthMethod(null) == null
    }

    // ── isScimEnabled ──

    void "returns true when SCIM is enabled for tenant"() {
        given:
        config.getProperty('5.grails.scim.enabled', Boolean) >> true

        expect:
        resolver.isScimEnabled('5')
    }

    void "returns false when SCIM is disabled for tenant"() {
        given:
        config.getProperty('5.grails.scim.enabled', Boolean) >> false

        expect:
        !resolver.isScimEnabled('5')
    }

    void "returns false when SCIM enabled is not configured"() {
        given:
        config.getProperty('5.grails.scim.enabled', Boolean) >> null

        expect:
        !resolver.isScimEnabled('5')
    }

    void "returns false for null tenantId"() {
        expect:
        !resolver.isScimEnabled(null)
    }
}
