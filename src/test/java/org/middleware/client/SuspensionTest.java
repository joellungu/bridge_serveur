package org.middleware.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.middleware.models.Entreprise;

class SuspensionTest {

    private static String jwt(String corps) {
        Base64.Encoder b = Base64.getUrlEncoder().withoutPadding();
        return b.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + b.encodeToString(corps.getBytes(StandardCharsets.UTF_8)) + ".signature";
    }

    @Test
    void emailLuDansLeJetonPourRefuserUnCompteSuspendu() {
        assertEquals("client@test.cd", ClientAuthFilter.emailDuJwt(jwt("{\"email\":\"client@test.cd\"}")));
        assertEquals("autre@test.cd", ClientAuthFilter.emailDuJwt(jwt("{\"upn\":\"autre@test.cd\"}")));
        assertEquals("", ClientAuthFilter.emailDuJwt("pas.un.jwt"));
    }

    @Test
    void reponseCompteSuspenduAvecMotif() {
        Entreprise e = new Entreprise();
        e.motifSuspension = "Paiement de novembre en attente";
        var corps = ClientAuthFilter.corpsSuspendu(e);
        assertEquals("COMPTE_SUSPENDU", corps.get("code"));
        assertEquals("Paiement de novembre en attente", corps.get("motif"));
    }

    @Test
    void echeanceDePaiement() {
        Entreprise e = new Entreprise();
        LocalDate aujourdhui = LocalDate.of(2026, 12, 1);
        assertFalse(e.paiementEnRetard(aujourdhui));
        e.payeJusquau = LocalDate.of(2026, 11, 30);
        assertTrue(e.paiementEnRetard(aujourdhui));
        e.payeJusquau = LocalDate.of(2026, 12, 1);
        assertFalse(e.paiementEnRetard(aujourdhui));
    }
}
