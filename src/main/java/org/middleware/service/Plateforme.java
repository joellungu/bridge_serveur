package org.middleware.service;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Comptes « plateforme » : le proprietaire de Bridge, qui controle toutes les
 * entreprises clientes (liste, suspension, cles d'API, activite).
 *
 * <p>Ils sont designes uniquement par la configuration du serveur
 * ({@code BRIDGE_PLATEFORME_EMAILS}, e-mails separes par des virgules) : aucune
 * requete ne peut s'attribuer ce role.
 */
@ApplicationScoped
public class Plateforme {

    public static final String ROLE = "PLATEFORME";

    @ConfigProperty(name = "bridge.plateforme.emails")
    Optional<List<String>> emails;

    public boolean estPlateforme(String email) {
        return email != null && adresses().contains(email.trim().toLowerCase(Locale.ROOT));
    }

    private Set<String> adresses() {
        return emails.orElse(List.of()).stream()
                .map(e -> e.trim().toLowerCase(Locale.ROOT))
                .filter(e -> !e.isEmpty())
                .collect(Collectors.toSet());
    }
}
