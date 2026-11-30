package org.middleware.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.middleware.models.EnvironnementDgi;

class EnvironnementDgiTest {

    private static final String LISTE = "ancien@test.cd, Autre@Test.cd";

    @Test
    void choixDeLEntrepriseEnPremier() {
        assertEquals(EnvironnementDgi.PRODUCTION,
                EnvironnementDgi.choisir("PRODUCTION", "ancien@test.cd", LISTE, "TEST"));
        assertEquals(EnvironnementDgi.TEST,
                EnvironnementDgi.choisir("test", "client@exemple.cd", LISTE, "PRODUCTION"));
    }

    @Test
    void ancienneListeDeTestPuisDefautDeLaPlateforme() {
        assertEquals(EnvironnementDgi.TEST, EnvironnementDgi.choisir(null, " AUTRE@test.cd ", LISTE, "PRODUCTION"));
        assertEquals(EnvironnementDgi.TEST, EnvironnementDgi.choisir("", "client@exemple.cd", LISTE, "TEST"));
        // Après l'homologation : DGI_ENVIRONNEMENT_DEFAUT=PRODUCTION.
        assertEquals(EnvironnementDgi.PRODUCTION,
                EnvironnementDgi.choisir(null, "client@exemple.cd", LISTE, "PRODUCTION"));
        assertEquals(EnvironnementDgi.PRODUCTION, EnvironnementDgi.choisir(null, null, null, null));
    }

    @Test
    void lectureTolerante() {
        assertEquals(EnvironnementDgi.PRODUCTION, EnvironnementDgi.lire("prod"));
        assertNull(EnvironnementDgi.lire("  "));
        assertThrows(IllegalArgumentException.class, () -> EnvironnementDgi.lire("recette"));
    }

    @Test
    void statutDgiValideRefuseOuIndisponible() {
        DgiService dgi = new DgiService();
        DgiService.VerificationDgi ok = dgi.lireStatut(EnvironnementDgi.TEST, 200,
                "{\"status\":true,\"version\":\"1.0\",\"nif\":\"A1234567B\",\"nim\":\"NIM001\","
                        + "\"tokenValid\":\"2027-06-30T23:59:59\",\"pendingRequestsCount\":0}");
        assertTrue(ok.valide());
        assertEquals("A1234567B", ok.nif());
        assertEquals("NIM001", ok.nim());
        assertEquals("2027-06-30T23:59:59", ok.jetonValideJusqua());

        DgiService.VerificationDgi refuse = dgi.lireStatut(EnvironnementDgi.PRODUCTION, 401, "");
        assertTrue(refuse.refuse());
        assertTrue(refuse.message().contains("PRODUCTION"));

        DgiService.VerificationDgi panne = dgi.lireStatut(EnvironnementDgi.TEST, 503, "");
        assertFalse(panne.valide());
        assertFalse(panne.refuse());
    }

    @Test
    void nifComparesSansEspacesNiCasse() {
        assertTrue(DgiService.memeNif("a1234567b", "A 1234567 B"));
        assertFalse(DgiService.memeNif("A1234567B", "A7654321C"));
        assertTrue(DgiService.memeNif(null, "A7654321C"));
    }
}
