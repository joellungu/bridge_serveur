package org.middleware.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.middleware.models.InvoiceEntity;
import org.middleware.resource.JournalResourceTestAcces;

/** Rapports X/Z (exigence 3.3) et A (4.2) calculés comme le SFE. */
class RapportFiscalServiceTest {

    private static InvoiceEntity.Item article(String code, String groupe, String prix, String qte) {
        InvoiceEntity.Item it = new InvoiceEntity.Item();
        it.code = code;
        it.name = "Article " + code;
        it.type = "BIE";
        it.taxGroup = groupe;
        it.price = new BigDecimal(prix);
        it.quantity = new BigDecimal(qte);
        return it;
    }

    private static InvoiceEntity facture(String type, String mode, String devise, InvoiceEntity.Item... items) {
        InvoiceEntity f = new InvoiceEntity();
        f.type = type;
        f.mode = mode;
        f.currency = devise;
        f.items = new java.util.ArrayList<>(List.of(items));
        return f;
    }

    @Test
    @SuppressWarnings("unchecked")
    void rapportXZParTypeGroupePaiementEtDevise() {
        InvoiceEntity vente = facture("FV", "ttc", "CDF", article("A1", "B", "116", "2"), article("A2", "A", "50", "1"));
        InvoiceEntity.Payment carte = new InvoiceEntity.Payment();
        carte.name = "MOBILEMONEY";
        carte.amount = new BigDecimal("282");
        vente.payments.add(carte);
        InvoiceEntity ht = facture("FV", "ht", "CDF", article("A1", "B", "100", "1"));
        ht.items.get(0).originalPrice = new BigDecimal("120");
        InvoiceEntity avoir = facture("FA", "ttc", "CDF", article("A1", "B", "116", "1"));
        InvoiceEntity usd = facture("FV", "ttc", "USD", article("A3", "B", "11.60", "1"));

        Map<String, Object> r = RapportFiscalService.contenuXZ(List.of(vente, ht, avoir, usd), 2);
        assertEquals(4L, r.get("nombreFactures"));
        assertEquals(2L, r.get("ventesIncompletes"));
        List<Map<String, Object>> devises = (List<Map<String, Object>>) r.get("devises");
        assertEquals(2, devises.size());
        Map<String, Object> cdf = devises.get(0);
        assertEquals("CDF", cdf.get("devise"));

        List<Map<String, Object>> types = (List<Map<String, Object>>) cdf.get("parType");
        Map<String, Object> fv = types.get(0);
        assertEquals("FV", fv.get("type"));
        assertEquals(2L, fv.get("nombre"));
        // TTC : 232 (B) + 50 (A) ; HT : 100 + 16 de taxe.
        assertEquals(new BigDecimal("398.00"), fv.get("total"));
        assertEquals(new BigDecimal("48.00"), fv.get("taxe"));
        Map<String, Object> fa = types.get(1);
        assertEquals("FA", fa.get("type"));
        assertEquals(new BigDecimal("116.00"), fa.get("total"));

        // Paiements : mobile money déclaré, espèces par défaut pour la facture sans paiement.
        List<Map<String, Object>> paiements = (List<Map<String, Object>>) cdf.get("paiements");
        assertEquals("ESPECES", paiements.get(0).get("mode"));
        assertEquals(new BigDecimal("116.00"), paiements.get(0).get("montant"));
        assertEquals("MOBILEMONEY", paiements.get(1).get("mode"));
        // Remise de 20 sur l'article HT ; avoir de 116 ; net = 398 - 116.
        assertEquals(new BigDecimal("20.00"), ((Map<String, Object>) cdf.get("remises")).get("montant"));
        assertEquals(new BigDecimal("116.00"), ((Map<String, Object>) cdf.get("avoirs")).get("montant"));
        assertEquals(new BigDecimal("282.00"), ((Map<String, Object>) cdf.get("net")).get("total"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void rapportAQuantitesVenduesEtRetournees() {
        InvoiceEntity v1 = facture("FV", "ttc", "CDF", article("A1", "B", "116", "3"));
        InvoiceEntity v2 = facture("FV", "ht", "CDF", article("A1", "B", "100", "1"));
        InvoiceEntity retour = facture("FA", "ttc", "CDF", article("A1", "B", "116", "1"));
        Map<String, Object> r = RapportFiscalService.contenuA(List.of(v1, v2, retour));
        List<Map<String, Object>> articles = (List<Map<String, Object>>) r.get("articles");
        assertEquals(1, articles.size());
        Map<String, Object> a = articles.get(0);
        assertEquals(new BigDecimal("4"), a.get("quantiteVendue"));
        assertEquals(new BigDecimal("1"), a.get("quantiteRetournee"));
        // 348 TTC + 116 (100 HT + 16) ; retour 116.
        assertEquals(new BigDecimal("464.00"), a.get("montantVendu"));
        assertEquals(new BigDecimal("116.00"), a.get("montantRetourne"));
        assertEquals("16 %", a.get("taux"));
        assertEquals(null, a.get("stock"));
    }

    @Test
    void etatsDuJournal() {
        assertEquals("NORMALISEE", JournalResourceTestAcces.statut("CONFIRMED"));
        assertEquals("EN_ATTENTE", JournalResourceTestAcces.statut("PENDING"));
        assertEquals("REJETEE", JournalResourceTestAcces.statut("REJECTED"));
        assertEquals("REJETEE", JournalResourceTestAcces.statut("FAILED"));
        assertEquals("ANNULEE", JournalResourceTestAcces.statut("CANCELLED"));
    }
}
