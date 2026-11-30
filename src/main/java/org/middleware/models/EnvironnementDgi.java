package org.middleware.models;

import java.util.Arrays;
import java.util.Locale;

/**
 * Environnement e-MCF de la DGI (e-MCF API v1.3, « URL de l'API ») :
 * TEST = https://developper.dgirdc.cd/edef, PRODUCTION = https://edef.dgirdc.cd.
 * Le jeton e-MCF est propre à un environnement : un jeton de test est refusé en production.
 */
public enum EnvironnementDgi {
    TEST,
    PRODUCTION;

    /** « test », « prod », « PRODUCTION »… ; vide ou null = aucun choix. */
    public static EnvironnementDgi lire(String valeur) {
        if (valeur == null || valeur.isBlank()) {
            return null;
        }
        String v = valeur.trim().toUpperCase(Locale.ROOT);
        if (v.startsWith("PROD")) {
            return PRODUCTION;
        }
        if (v.equals("TEST")) {
            return TEST;
        }
        throw new IllegalArgumentException("Environnement DGI inconnu : « " + valeur + " » (TEST ou PRODUCTION).");
    }

    /**
     * Environnement à utiliser pour une entreprise, dans cet ordre :
     * <ol>
     *   <li>le choix enregistré pour l'entreprise (passage en production après homologation) ;</li>
     *   <li>l'ancienne liste d'e-mails de test (configuration {@code dgi.api.test-company-emails}) ;</li>
     *   <li>l'environnement par défaut de la plateforme ({@code dgi.environnement.defaut}).</li>
     * </ol>
     */
    public static EnvironnementDgi choisir(String choixEntreprise, String email, String emailsTest, String defaut) {
        EnvironnementDgi choix = lire(choixEntreprise);
        if (choix != null) {
            return choix;
        }
        if (email != null && !email.isBlank() && emailsTest != null) {
            String e = email.trim().toLowerCase(Locale.ROOT);
            boolean listee = Arrays.stream(emailsTest.split(","))
                    .map(x -> x.trim().toLowerCase(Locale.ROOT))
                    .anyMatch(e::equals);
            if (listee) {
                return TEST;
            }
        }
        EnvironnementDgi parDefaut = lire(defaut);
        return parDefaut != null ? parDefaut : PRODUCTION;
    }
}
