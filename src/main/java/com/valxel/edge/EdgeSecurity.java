package com.valxel.edge;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.server.BearerTokenServerAuthenticationEntryPoint;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;
import reactor.core.publisher.Mono;

/**
 * The public API's way in: every call carries a partner's bearer token, from the product's realm by
 * the client-credentials grant, issued for the public API (app.edge.audience). No sessions, no
 * cookies, no CSRF (nothing a browser sends by itself). Health stays open; metrics are on the
 * management port. A call without a valid token is refused (401) and on record.
 */
@Configuration(proxyBeanMethods = false)
public class EdgeSecurity {

    @Bean
    SecurityWebFilterChain edge(ServerHttpSecurity http, EdgeProperties props, EdgeAudit audit) {
        BearerTokenServerAuthenticationEntryPoint bearer = new BearerTokenServerAuthenticationEntryPoint();
        return http
                .authorizeExchange(auth -> auth
                        // Actuator is served only on the management port (never an endpoint), where the
                        // platform's Prometheus scrapes metrics without a partner's token.
                        .pathMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .anyExchange().authenticated())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtDecoder(decoder(props.issuer(), props.audience())))
                        .authenticationEntryPoint((exchange, ex) -> {
                            audit.refused("", "no valid token", exchange.getRequest().getMethod().name(), "");
                            return bearer.commence(exchange, ex);
                        }))
                .csrf(ServerHttpSecurity.CsrfSpec::disable) // bearer tokens only: nothing for a browser to forge
                .requestCache(c -> c.requestCache(NoOpServerRequestCache.getInstance()))
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .build();
    }

    /** Signed by the realm, current, and issued for the public API; keys fetched on first use. */
    static ReactiveJwtDecoder decoder(String issuer, String audience) {
        if (issuer.isBlank() || audience.isBlank()) {
            return token -> Mono.error(new BadJwtException("set app.edge.issuer and app.edge.audience"));
        }
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withIssuerLocation(issuer).build();
        OAuth2TokenValidator<Jwt> forTheApi = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), forTheApi));
        return decoder;
    }
}
