package org.middleware.resource;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** NIF et nom du client exigés comme la DGI : un particulier (PP) peut s'en passer. */
class ExigenceClientTest {

    @Test
    void particulierSansNifNiNom() {
        assertNull(InvoiceResource.exigenceClient("PP", true, true));
        assertNull(InvoiceResource.exigenceClient("pe", true, true));
    }

    @Test
    void societesEtAdministrations() {
        assertTrue(InvoiceResource.exigenceClient("PM", true, false).contains("42"));
        assertTrue(InvoiceResource.exigenceClient("PC", false, true).contains("41"));
        // Administration : NIF facultatif, nom obligatoire.
        assertNull(InvoiceResource.exigenceClient("AO", true, false));
        assertNotNull(InvoiceResource.exigenceClient("AO", false, true));
        assertNull(InvoiceResource.exigenceClient("PL", false, false));
    }
}
