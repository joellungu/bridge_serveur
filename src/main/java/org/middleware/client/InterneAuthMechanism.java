package org.middleware.client;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.quarkus.vertx.http.runtime.security.HttpCredentialTransport;
import io.smallrye.mutiny.Uni;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.Optional;
import java.util.Set;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.middleware.resource.InterneResource;
import org.middleware.service.Plateforme;

/**
 * Talo administre Bridge pour le compte de la plateforme : sur {@code /plateforme/*},
 * l'en-tête {@code X-Bridge-Internal-Token} (jeton partagé {@code BRIDGE_INTERNAL_TOKEN})
 * vaut un compte plateforme. Les logiciels clients parlent à Talo, qui relaie ici
 * seulement pour ses comptes plateforme ({@code TALO_PLATEFORME_EMAILS}).
 *
 * <p>Sans cet en-tête, ou hors de {@code /plateforme}, rien ne change : l'authentification
 * JWT habituelle s'applique.
 */
@ApplicationScoped
public class InterneAuthMechanism implements HttpAuthenticationMechanism {

    @ConfigProperty(name = "bridge.internal.token")
    Optional<String> jetonInterne;

    static boolean concerne(String chemin, String jeton) {
        return jeton != null && chemin != null
                && (chemin.equals("/plateforme") || chemin.startsWith("/plateforme/"));
    }

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext contexte, IdentityProviderManager fournisseurs) {
        String jeton = contexte.request().getHeader(InterneResource.EN_TETE);
        if (!concerne(contexte.normalizedPath(), jeton)) {
            return Uni.createFrom().optional(Optional.empty());
        }
        if (!InterneResource.jetonValide(jetonInterne.orElse(""), jeton)) {
            return Uni.createFrom().failure(new AuthenticationFailedException("Jeton interne invalide"));
        }
        return Uni.createFrom().item(QuarkusSecurityIdentity.builder()
                .setPrincipal(new QuarkusPrincipal("talo-plateforme"))
                .addRole(Plateforme.ROLE)
                .build());
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext contexte) {
        return Uni.createFrom().nullItem();
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return Set.of();
    }

    @Override
    public Uni<HttpCredentialTransport> getCredentialTransport(RoutingContext contexte) {
        return Uni.createFrom().item(
                new HttpCredentialTransport(HttpCredentialTransport.Type.OTHER_HEADER, InterneResource.EN_TETE));
    }
}
