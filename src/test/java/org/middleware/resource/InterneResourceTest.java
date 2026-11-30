package org.middleware.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.middleware.models.CauseSuspension;
import org.middleware.models.Entreprise;

class InterneResourceTest {

    private static final LocalDateTime MAINTENANT = LocalDateTime.of(2026, 11, 30, 15, 0);

    @Test
    void jetonInterneObligatoireEtExact() {
        assertFalse(InterneResource.jetonValide("", "x"));
        assertFalse(InterneResource.jetonValide(null, null));
        assertFalse(InterneResource.jetonValide("secret", null));
        assertFalse(InterneResource.jetonValide("secret", "secreT"));
        assertTrue(InterneResource.jetonValide("secret", " secret "));
    }

    @Test
    void verrouTaloIndependantDuBlocageBridge() {
        Entreprise e = new Entreprise();
        InterneResource.appliquerVerrouTalo(e, false, CauseSuspension.LITIGE, " Litige facture 12 ", MAINTENANT);
        assertTrue(e.bridgeActif());
        assertFalse(e.estActif());
        assertEquals("LITIGE", e.causeVerrouTalo);
        assertEquals("Litige facture 12", e.motifVerrouTalo);
        var refus = e.refusSuspendu();
        assertEquals("TALO", refus.get("origine"));
        assertEquals("LITIGE", refus.get("cause"));
        assertEquals(CauseSuspension.LITIGE.message, refus.get("erreur"));

        // Bridge bloque aussi : son blocage passe avant, Talo le voit comme blocage Bridge.
        e.actif = false;
        e.causeSuspension = "IMPAYE";
        e.motifSuspension = "Abonnement expiré";
        assertEquals("BRIDGE", e.refusSuspendu().get("origine"));
        assertEquals("IMPAYE", e.refusSuspendu().get("cause"));

        // Talo lève son verrou : le blocage Bridge reste.
        InterneResource.appliquerVerrouTalo(e, true, null, null, MAINTENANT);
        assertFalse(e.verrouilleParTalo());
        assertNull(e.causeVerrouTalo);
        assertFalse(e.estActif());
    }

    @Test
    void changementDeCauseGardeLaDateDuVerrou() {
        Entreprise e = new Entreprise();
        InterneResource.appliquerVerrouTalo(e, false, CauseSuspension.IMPAYE, null, MAINTENANT);
        InterneResource.appliquerVerrouTalo(e, false, CauseSuspension.LITIGE, null, MAINTENANT.plusDays(2));
        assertEquals(MAINTENANT, e.verrouTaloLe);
        assertEquals("LITIGE", e.causeVerrouTalo);
    }

    @Test
    void lectureDesCauses() {
        assertEquals(CauseSuspension.IMPAYE, CauseSuspension.lire("impayé"));
        assertEquals(CauseSuspension.LITIGE, CauseSuspension.lire(" Litige "));
        assertEquals(CauseSuspension.AUTRE, CauseSuspension.lire("n'importe quoi"));
        assertNull(CauseSuspension.lire(""));
        // Ancien blocage sans cause : automatique = impayé, manuel = autre.
        Entreprise auto = new Entreprise();
        auto.actif = false;
        auto.suspensionAutomatique = true;
        assertEquals(CauseSuspension.IMPAYE, auto.causeBridge());
        Entreprise manuel = new Entreprise();
        manuel.actif = false;
        assertEquals(CauseSuspension.AUTRE, manuel.causeBridge());
    }
}
