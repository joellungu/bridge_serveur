package org.middleware.service;

import io.smallrye.jwt.build.Jwt;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.middleware.models.Entreprise;

import java.util.HashSet;
import java.util.Set;

@ApplicationScoped
public class JwtService {

    @Inject
    Plateforme plateforme;

    public String generateJWT(Entreprise entreprise) {
        Set<String> roles = new HashSet<>();
        roles.add(entreprise.role == null || entreprise.role.isBlank() ? "USER" : entreprise.role);
        // Le role plateforme vient uniquement de la configuration du serveur.
        if (plateforme.estPlateforme(entreprise.email)) {
            roles.add(Plateforme.ROLE);
        }
        return Jwt.issuer("bridge")
            .subject(entreprise.id.toString())
            .groups(roles)
            .claim("email", entreprise.email)
            .expiresIn(31536000) // 1 an
        .sign();
    }
}
