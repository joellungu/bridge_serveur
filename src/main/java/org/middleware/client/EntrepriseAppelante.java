package org.middleware.client;

import jakarta.ws.rs.container.ContainerRequestContext;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.middleware.models.ApiClient;
import org.middleware.models.Entreprise;

/**
 * Entreprise qui appelle l'API : par sa clé d'API (Talo, intégrateurs, reconnue par
 * {@link ClientAuthFilter}) ou par le jeton de connexion Bridge. Un compte bloqué a
 * déjà été refusé (403) par le filtre ; ici, il est traité comme inconnu.
 */
public final class EntrepriseAppelante {

    private EntrepriseAppelante() {
    }

    public static Entreprise de(ContainerRequestContext contexte, JsonWebToken jwt) {
        Object client = contexte != null ? contexte.getProperty("client") : null;
        Entreprise e = null;
        if (client instanceof ApiClient c) {
            e = c.entrepriseId != null ? Entreprise.findById(c.entrepriseId)
                    : c.nif == null ? null : Entreprise.find("nif", c.nif).firstResult();
        } else {
            try {
                String email = jwt != null ? jwt.getClaim("email") : null;
                e = email == null ? null : Entreprise.find("email", email).firstResult();
            } catch (Exception ignore) {
                e = null;
            }
        }
        return e != null && e.estActif() ? e : null;
    }

    /** Auteur affiché : utilisateur transmis par Talo, sinon le compte ou la clé. */
    public static String auteur(ContainerRequestContext contexte, JsonWebToken jwt, String utilisateur) {
        if (utilisateur != null && !utilisateur.isBlank()) {
            return utilisateur.trim();
        }
        try {
            String email = jwt != null ? jwt.getClaim("email") : null;
            if (email != null && !email.isBlank()) {
                return email;
            }
        } catch (Exception ignore) {
            // Clé d'API : pas de jeton.
        }
        Object client = contexte != null ? contexte.getProperty("client") : null;
        return client instanceof ApiClient c && c.libelle != null ? "Clé d'API « " + c.libelle + " »" : "Clé d'API";
    }
}
