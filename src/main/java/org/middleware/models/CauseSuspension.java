package org.middleware.models;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Cause d'un blocage de compte. Un paiement ne lève qu'un blocage {@link #IMPAYE} ;
 * un {@link #LITIGE} (ou {@link #AUTRE}) ne se lève que par une réactivation à la main.
 */
public enum CauseSuspension {
    IMPAYE("Compte suspendu pour impayé. Régularisez votre abonnement pour le réactiver."),
    LITIGE("Compte suspendu : litige en cours. Contactez le support."),
    AUTRE("Compte suspendu. Contactez le support pour le réactiver.");

    /** Message montré au client. */
    public final String message;

    CauseSuspension(String message) {
        this.message = message;
    }

    /** Lecture tolérante (« impayé », « Litige »…). Null ou vide = null ; inconnu = AUTRE. */
    public static CauseSuspension lire(String valeur) {
        if (valeur == null || valeur.isBlank()) {
            return null;
        }
        String v = Normalizer.normalize(valeur.trim(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT);
        try {
            return valueOf(v);
        } catch (IllegalArgumentException e) {
            return AUTRE;
        }
    }
}
