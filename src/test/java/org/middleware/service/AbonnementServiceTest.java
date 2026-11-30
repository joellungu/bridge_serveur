package org.middleware.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.middleware.models.Entreprise;

class AbonnementServiceTest {

    private static final LocalDate AUJOURDHUI = LocalDate.of(2026, 12, 1);

    private static Entreprise client(LocalDate payeJusquau) {
        Entreprise e = new Entreprise();
        e.actif = true;
        e.payeJusquau = payeJusquau;
        return e;
    }

    @Test
    void echeanceDepasseeAvecOuSansDelaiDeGrace() {
        // Payé jusqu'au 30/11 inclus : suspendu le 1er décembre.
        assertTrue(AbonnementService.aSuspendre(client(LocalDate.of(2026, 11, 30)), AUJOURDHUI, 0, false));
        assertFalse(AbonnementService.aSuspendre(client(AUJOURDHUI), AUJOURDHUI, 0, false));
        // Trois jours de grâce : pas encore.
        assertFalse(AbonnementService.aSuspendre(client(LocalDate.of(2026, 11, 30)), AUJOURDHUI, 3, false));
        // Paiement non suivi, compte plateforme ou déjà suspendu : jamais.
        assertFalse(AbonnementService.aSuspendre(client(null), AUJOURDHUI, 0, false));
        assertFalse(AbonnementService.aSuspendre(client(LocalDate.of(2026, 1, 1)), AUJOURDHUI, 0, true));
        Entreprise suspendu = client(LocalDate.of(2026, 1, 1));
        suspendu.actif = false;
        assertFalse(AbonnementService.aSuspendre(suspendu, AUJOURDHUI, 0, false));
    }

    @Test
    void suspensionAutomatiquePuisPaiement() {
        Entreprise e = client(LocalDate.of(2026, 11, 30));
        AbonnementService.suspendreAutomatiquement(e, LocalDateTime.of(2026, 12, 1, 0, 30));
        assertFalse(e.estActif());
        assertTrue(e.suspensionAutomatique);
        assertEquals("Abonnement expiré le 30/11/2026 (suspension automatique)", e.motifSuspension);

        // Un paiement qui ne couvre pas aujourd'hui ne réactive pas.
        e.payeJusquau = LocalDate.of(2026, 11, 30);
        assertFalse(AbonnementService.reactiverApresPaiement(e, AUJOURDHUI));
        e.payeJusquau = LocalDate.of(2026, 12, 31);
        assertTrue(AbonnementService.reactiverApresPaiement(e, AUJOURDHUI));
        assertTrue(e.estActif());
        assertFalse(e.suspensionAutomatique);
    }

    @Test
    void unPaiementNeLevePasUneSuspensionManuelle() {
        Entreprise e = client(LocalDate.of(2026, 12, 31));
        e.actif = false;
        e.suspensionAutomatique = false;
        e.motifSuspension = "Demande du client";
        assertFalse(AbonnementService.reactiverApresPaiement(e, AUJOURDHUI));
        assertFalse(e.estActif());
    }
    @Test
    void unPaiementLeveUnImpayeManuelMaisPasUnLitige() {
        Entreprise impaye = client(LocalDate.of(2026, 12, 31));
        impaye.actif = false;
        impaye.causeSuspension = "IMPAYE";
        impaye.motifSuspension = "Paiement en attente";
        assertTrue(AbonnementService.reactiverApresPaiement(impaye, AUJOURDHUI));
        assertTrue(impaye.estActif());
        assertNull(impaye.causeSuspension);

        Entreprise litige = client(LocalDate.of(2026, 12, 31));
        litige.actif = false;
        litige.causeSuspension = "LITIGE";
        assertFalse(AbonnementService.reactiverApresPaiement(litige, AUJOURDHUI));
        assertFalse(litige.estActif());

        // Suspendu automatiquement pour impayé, puis passé en litige : le paiement ne lève rien.
        Entreprise devenuLitige = client(LocalDate.of(2026, 11, 30));
        AbonnementService.suspendreAutomatiquement(devenuLitige, LocalDateTime.of(2026, 12, 1, 0, 30));
        assertEquals("IMPAYE", devenuLitige.causeSuspension);
        devenuLitige.suspensionAutomatique = false;
        devenuLitige.causeSuspension = "LITIGE";
        devenuLitige.payeJusquau = LocalDate.of(2026, 12, 31);
        assertFalse(AbonnementService.reactiverApresPaiement(devenuLitige, AUJOURDHUI));
    }

    @Test
    void lePaiementNeLevePasLeVerrouTalo() {
        Entreprise e = client(LocalDate.of(2026, 11, 30));
        e.verrouTalo = true;
        e.causeVerrouTalo = "IMPAYE";
        // Échéance Bridge dépassée : Bridge pose aussi son blocage, indépendant de Talo.
        assertTrue(AbonnementService.aSuspendre(e, AUJOURDHUI, 0, false));
        AbonnementService.suspendreAutomatiquement(e, LocalDateTime.of(2026, 12, 1, 0, 30));
        e.payeJusquau = LocalDate.of(2026, 12, 31);
        assertTrue(AbonnementService.reactiverApresPaiement(e, AUJOURDHUI));
        assertTrue(e.bridgeActif());
        assertFalse(e.estActif());
        assertTrue(e.verrouilleParTalo());
    }
}
