package org.middleware.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.middleware.models.InvoiceEntity;

/** Groupes Q, R (8 %) et S (hors champ) — loi de finances rectificative 2026. */
class GroupesLfr2026Test {

    private static InvoiceEntity facture(String mode, String groupe, String prix) {
        InvoiceEntity.Item it = new InvoiceEntity.Item();
        it.code = "A1";
        it.name = "Article";
        it.taxGroup = groupe;
        it.price = new BigDecimal(prix);
        it.quantity = BigDecimal.ONE;
        InvoiceEntity f = new InvoiceEntity();
        f.mode = mode;
        f.items = new ArrayList<>(List.of(it));
        return f;
    }

    @Test
    void tauxDesNouveauxGroupes() {
        assertEquals(new BigDecimal("0.08"), DgiTotalsCalculator.taux("Q"));
        assertEquals(new BigDecimal("0.08"), DgiTotalsCalculator.taux("r"));
        assertEquals(0, DgiTotalsCalculator.taux("S").signum());
        assertEquals("8 %", RapportFiscalService.libelleTaux("Q"));
        assertEquals("0 %", RapportFiscalService.libelleTaux("S"));
    }

    @Test
    void totauxQRS() {
        // TTC 108 en Q : TVA 8 ; HT 100 en R : 108 dont 8 ; S hors champ : pas de TVA.
        DgiTotalsCalculator.Totaux q = DgiTotalsCalculator.calculer(facture("ttc", "Q", "108"));
        assertTrue(q.fiable());
        assertEquals(new BigDecimal("108.00"), q.total());
        assertEquals(new BigDecimal("8.00"), q.tva());

        DgiTotalsCalculator.Totaux r = DgiTotalsCalculator.calculer(facture("ht", "R", "100"));
        assertEquals(new BigDecimal("108.00"), r.total());
        assertEquals(new BigDecimal("8.00"), r.tva());

        DgiTotalsCalculator.Totaux s = DgiTotalsCalculator.calculer(facture("ttc", "S", "250"));
        assertTrue(s.fiable());
        assertEquals(new BigDecimal("250.00"), s.total());
        assertEquals(new BigDecimal("0.00"), s.tva());
    }
}
