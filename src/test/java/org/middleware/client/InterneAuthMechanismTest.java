package org.middleware.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Le jeton interne de Talo ne vaut compte plateforme que sur /plateforme. */
class InterneAuthMechanismTest {

    @Test
    void seulementSurLaPlateforme() {
        assertTrue(InterneAuthMechanism.concerne("/plateforme/entreprises", "jeton"));
        assertTrue(InterneAuthMechanism.concerne("/plateforme", "jeton"));
        assertFalse(InterneAuthMechanism.concerne("/plateformes-autres", "jeton"));
        assertFalse(InterneAuthMechanism.concerne("/api/invoice/upload-excel", "jeton"));
        assertFalse(InterneAuthMechanism.concerne("/entreprises/current", "jeton"));
        assertFalse(InterneAuthMechanism.concerne("/plateforme/entreprises", null));
    }
}
