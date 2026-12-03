package org.middleware.resource;

import io.quarkus.panache.common.Page;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.middleware.client.EntrepriseAppelante;
import org.middleware.models.Entreprise;
import org.middleware.models.InvoiceEntity;
import org.middleware.service.DgiTotalsCalculator;

/**
 * Journal électronique des factures de l'entreprise (exigence 1.20) : toutes les
 * factures envoyées, normalisées ou non, quel que soit le canal, avec le code DEF/DGI.
 * Le détail d'une facture permet de la rouvrir et de la réimprimer.
 */
@Path("/api/journal")
@Produces(MediaType.APPLICATION_JSON)
@PermitAll
public class JournalResource {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    @Context
    ContainerRequestContext contexte;

    @Inject
    JsonWebToken jwt;

    /** État affiché : NORMALISEE, EN_ATTENTE, REJETEE ou ANNULEE. */
    static String statut(String s) {
        String v = s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
        return switch (v) {
            case "CONFIRMED" -> "NORMALISEE";
            case "PENDING", "PHASE1", "" -> "EN_ATTENTE";
            case "CANCELLED" -> "ANNULEE";
            default -> "REJETEE";
        };
    }

    private static String date(LocalDateTime d) {
        return d == null ? null : ISO.format(d);
    }

    private static Map<String, Object> ligne(InvoiceEntity f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.id);
        m.put("rn", f.rn);
        m.put("type", f.type);
        m.put("statut", statut(f.status));
        m.put("client", f.client == null ? null : f.client.name);
        m.put("clientNif", f.client == null ? null : f.client.nif);
        DgiTotalsCalculator.Totaux t = DgiTotalsCalculator.calculer(f);
        m.put("total", f.total != null ? f.total : t.fiable() ? t.total() : null);
        m.put("devise", f.currency == null || f.currency.isBlank() ? "CDF" : f.currency);
        m.put("codeDefDgi", f.codeDEFDGI);
        m.put("erreurCode", f.errorCode);
        m.put("erreur", f.errorDesc);
        m.put("operateur", f.operator == null ? null : f.operator.name);
        m.put("environnementDgi", f.environnementDgi);
        m.put("articles", f.items == null ? 0 : f.items.size());
        m.put("creeLe", date(f.createdAt));
        m.put("normaliseeLe", date(f.normaliseeLe != null ? f.normaliseeLe
                : "CONFIRMED".equals(f.status) ? f.updatedAt : null));
        return m;
    }

    /**
     * Factures de l'entreprise, des plus récentes aux plus anciennes. Filtres : période
     * (date d'envoi, journées incluses), état, recherche (numéro, client, NIF, code DEF).
     */
    @GET
    public Response lister(@QueryParam("du") String du, @QueryParam("au") String au,
                           @QueryParam("statut") String statut, @QueryParam("q") String q,
                           @QueryParam("page") Integer page, @QueryParam("taille") Integer taille) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("erreur", "Clé d'API ou jeton requis")).build();
        }
        StringBuilder hql = new StringBuilder("nif = :nif");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("nif", e.nif);
        try {
            if (du != null && !du.isBlank()) {
                hql.append(" and createdAt >= :du");
                p.put("du", LocalDate.parse(du.trim()).atStartOfDay());
            }
            if (au != null && !au.isBlank()) {
                hql.append(" and createdAt < :au");
                p.put("au", LocalDate.parse(au.trim()).plusDays(1).atStartOfDay());
            }
        } catch (Exception ex) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erreur", "Dates invalides : format AAAA-MM-JJ attendu.")).build();
        }
        String st = statut == null ? "" : statut.trim().toUpperCase(Locale.ROOT);
        switch (st) {
            case "NORMALISEE", "NORMALISEES" -> hql.append(" and status = 'CONFIRMED'");
            case "EN_ATTENTE" -> hql.append(" and (status is null or status in ('PENDING', 'PHASE1'))");
            case "ANNULEE", "ANNULEES" -> hql.append(" and status = 'CANCELLED'");
            case "REJETEE", "REJETEES" -> hql.append(
                    " and status is not null and status not in ('CONFIRMED', 'PENDING', 'PHASE1', 'CANCELLED')");
            default -> {
                // Tous les états.
            }
        }
        if (q != null && !q.isBlank()) {
            hql.append(" and (lower(rn) like :q or lower(client.name) like :q"
                    + " or lower(client.nif) like :q or lower(codeDEFDGI) like :q)");
            p.put("q", "%" + q.trim().toLowerCase(Locale.ROOT) + "%");
        }
        int n = page == null ? 0 : Math.max(0, page);
        int t = taille == null ? 50 : Math.max(1, Math.min(taille, 500));
        long total = InvoiceEntity.count(hql.toString(), p);
        List<InvoiceEntity> l = InvoiceEntity.<InvoiceEntity>find(hql + " order by createdAt desc", p)
                .page(Page.of(n, t)).list();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("total", total);
        r.put("page", n);
        r.put("taille", t);
        r.put("factures", l.stream().map(JournalResource::ligne).toList());
        return Response.ok(r).build();
    }

    /** Détail complet d'une facture du journal (pour la rouvrir ou la réimprimer). */
    @GET
    @Path("/{id}")
    public Response detail(@PathParam("id") UUID id) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("erreur", "Clé d'API ou jeton requis")).build();
        }
        InvoiceEntity f = InvoiceEntity.findById(id);
        if (f == null || e.nif == null || !e.nif.equals(f.nif)) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erreur", "Facture introuvable")).build();
        }
        Map<String, Object> m = ligne(f);
        m.put("uid", f.uid);
        m.put("mode", f.mode);
        m.put("isf", f.isf);
        m.put("nif", f.nif);
        m.put("entreprise", f.companyName);
        m.put("environnementDgi", f.environnementDgi);
        // Elements de securite necessaires a la reimpression / au ticket POS.
        m.put("qrCode", f.qrCode);
        m.put("nim", f.nim);
        m.put("compteurs", f.counters);
        m.put("dateDgi", f.dateTime);
        Map<String, Object> client = new LinkedHashMap<>();
        if (f.client != null) {
            client.put("nif", f.client.nif);
            client.put("nom", f.client.name);
            client.put("type", f.client.type);
            client.put("contact", f.client.contact);
            client.put("adresse", f.client.address);
        }
        m.put("clientDetail", client);
        List<Map<String, Object>> articles = new ArrayList<>();
        if (f.items != null) {
            for (InvoiceEntity.Item it : f.items) {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("code", it.code);
                a.put("nom", it.name);
                a.put("type", it.type);
                a.put("groupe", it.taxGroup);
                a.put("prix", it.price);
                a.put("quantite", it.quantity);
                a.put("unite", it.unit);
                a.put("prixOriginal", it.originalPrice);
                a.put("modification", it.priceModification);
                a.put("taxeSpecifique", it.taxSpecificAmount);
                articles.add(a);
            }
        }
        m.put("articlesDetail", articles);
        List<Map<String, Object>> paiements = new ArrayList<>();
        if (f.payments != null) {
            for (InvoiceEntity.Payment pmt : f.payments) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("mode", pmt.name);
                pm.put("montant", pmt.amount);
                paiements.add(pm);
            }
        }
        m.put("paiements", paiements);
        DgiTotalsCalculator.Totaux t = DgiTotalsCalculator.calculer(f);
        m.put("tva", t.fiable() ? t.tva() : null);
        m.put("qrCode", f.qrCode);
        m.put("compteurs", f.counters);
        m.put("nim", f.nim);
        m.put("dateDgi", f.dateTime);
        m.put("reference", f.reference);
        m.put("referenceType", f.referenceType);
        m.put("referenceDesc", f.referenceDesc);
        m.put("tauxUsd", f.curRate);
        m.put("cmta", f.cmta);
        m.put("cmtb", f.cmtb);
        m.put("cmtc", f.cmtc);
        m.put("cmtd", f.cmtd);
        m.put("cmte", f.cmte);
        m.put("cmtf", f.cmtf);
        m.put("cmtg", f.cmtg);
        m.put("cmth", f.cmth);
        return Response.ok(m).build();
    }
}
