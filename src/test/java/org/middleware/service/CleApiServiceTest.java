package org.middleware.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.middleware.client.ClientAuthFilterAcces;

/** Cles d'API : empreinte stockee, reconnaissance des JWT (sans base de donnees). */
class CleApiServiceTest {

    @Test
    void empreinteStableEtDifferenteDeLaCle() {
        String cle = "brg_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_xyz";
        String e = CleApiService.empreinte(cle);
        assertTrue(e.startsWith("sha256:"));
        assertEquals(7 + 64, e.length());
        assertEquals(e, CleApiService.empreinte(cle));
        assertNotEquals(e, CleApiService.empreinte(cle + "x"));
        assertFalse(e.contains(cle));
    }

    @Test
    void jwtLaissePasserCleAnalysee() {
        assertTrue(ClientAuthFilterAcces.estJwt("aaa.bbb.ccc"));
        assertFalse(ClientAuthFilterAcces.estJwt("brg_AbCdEfGh"));
        assertFalse(ClientAuthFilterAcces.estJwt("a.b"));
    }
}
