package org.middleware.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.middleware.models.Entreprise;
import org.middleware.models.InvoiceEntity;
import org.middleware.models.RapportFiscal;

/**
 * Rapports statistiques du SFE (tableau de conformité v1.2, sections 3 et 4) :
 * <ul>
 *   <li>X quotidien : depuis le dernier Z, sans rien clôturer ;</li>
 *   <li>X périodique : période choisie par l'utilisateur ;</li>
 *   <li>Z : depuis le dernier Z, numéroté ; il clôture la période ;</li>
 *   <li>A : détail des articles depuis le dernier A, numéroté.</li>
 * </ul>
 * Calcul sur toutes les factures normalisées de l'entreprise, quel que soit le canal
 * (logiciel de bureau, mobile, plugin Excel, intégrateur). Montants par devise : une
 * facture en USD n'est jamais additionnée à une facture en CDF.
 */
@ApplicationScoped
public class RapportFiscalService {

    public static final String X_QUOTIDIEN = "X_QUOTIDIEN";
    public static final String X_PERIODIQUE = "X_PERIODIQUE";
    public static final String Z = "Z";
    public static final String A = "A";

    static final Set<String> AVOIRS = Set.of("FA", "EA");
    static final List<String> ORDRE_TYPES = List.of("FV", "FT", "FA", "EV", "ET", "EA");
    static final Map<String, String> TYPES = Map.of(
            "FV", "Facture de vente",
            "FT", "Facture d'acompte ou d'avance",
            "FA", "Facture d'avoir",
            "EV", "Facture de vente à l'exportation",
            "ET", "Facture d'acompte à l'exportation",
            "EA", "Facture d'avoir à l'exportation");
    static final Map<String, String> CATEGORIES = Map.of("BIE", "Biens", "SER", "Services", "TAX", "Taxes");

    /** Avant toute facture : début d'un premier Z ou d'un premier A. */
    static final LocalDateTime ORIGINE = LocalDateTime.of(2000, 1, 1, 0, 0);

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    @Inject
    ObjectMapper mapper;

    @Inject
    DgiService dgiService;

    // ------------------------------------------------------------------ calculs

    /** Montant total, montant taxable (base HT) et taxe. */
    static final class Montants {
        BigDecimal total = ZERO;
        BigDecimal taxable = ZERO;
        BigDecimal taxe = ZERO;

        void ajouter(Montants m) {
            total = total.add(m.total);
            taxable = taxable.add(m.taxable);
            taxe = taxe.add(m.taxe);
        }

        Map<String, Object> vers(Map<String, Object> m) {
            m.put("total", total);
            m.put("taxable", taxable);
            m.put("taxe", taxe);
            return m;
        }
    }

    private static String maj(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String devise(InvoiceEntity f) {
        String d = maj(f.currency);
        return d.isEmpty() ? "CDF" : d;
    }

    private static String typeDe(InvoiceEntity f) {
        String t = maj(f.type);
        return t.isEmpty() ? "FV" : t;
    }

    /** Taux affiché d'un groupe : « 16 % », « exonéré », « taxe (N) ». */
    static String libelleTaux(String groupe) {
        if ("N".equals(groupe)) {
            return "montant = taxe";
        }
        BigDecimal t = DgiTotalsCalculator.taux(groupe);
        if (t == null) {
            return "inconnu";
        }
        return t.signum() == 0 ? "0 %" : t.movePointRight(2).stripTrailingZeros().toPlainString() + " %";
    }

    /**
     * Montants par groupe de taxation d'une facture, selon les règles de calcul du SFE
     * (section 5 : base du groupe, taxe arrondie au supérieur ; groupe N = taxe).
     */
    static Map<String, Montants> parGroupe(InvoiceEntity f) {
        boolean ht = "HT".equals(maj(f.mode));
        Map<String, BigDecimal> sommes = new TreeMap<>();
        if (f.items != null) {
            for (InvoiceEntity.Item it : f.items) {
                if (it == null || it.price == null || it.quantity == null) {
                    continue;
                }
                sommes.merge(maj(it.taxGroup),
                        it.price.multiply(it.quantity).setScale(2, RoundingMode.HALF_UP), BigDecimal::add);
            }
        }
        Map<String, Montants> r = new TreeMap<>();
        for (Map.Entry<String, BigDecimal> e : sommes.entrySet()) {
            BigDecimal s = e.getValue().setScale(2, RoundingMode.HALF_UP);
            Montants m = new Montants();
            BigDecimal taux = DgiTotalsCalculator.taux(e.getKey());
            if ("N".equals(e.getKey())) {
                m.total = s;
                m.taxe = s;
            } else if (taux == null || taux.signum() == 0) {
                m.total = s;
                m.taxable = s;
            } else if (ht) {
                BigDecimal taxe = s.multiply(taux).setScale(2, RoundingMode.CEILING);
                m.taxable = s;
                m.taxe = taxe;
                m.total = s.add(taxe);
            } else {
                BigDecimal taxe = s.multiply(taux)
                        .divide(BigDecimal.ONE.add(taux), 10, RoundingMode.HALF_UP)
                        .setScale(2, RoundingMode.CEILING);
                m.total = s;
                m.taxe = taxe;
                m.taxable = s.subtract(taxe);
            }
            r.put(e.getKey(), m);
        }
        return r;
    }

    static Montants totalDe(Map<String, Montants> groupes) {
        Montants t = new Montants();
        groupes.values().forEach(t::ajouter);
        return t;
    }

    /** Montant TTC d'une ligne d'article (prix HT majoré de la taxe en mode HT). */
    static BigDecimal montantLigne(InvoiceEntity f, InvoiceEntity.Item it) {
        BigDecimal s = it.price.multiply(it.quantity).setScale(2, RoundingMode.HALF_UP);
        BigDecimal taux = DgiTotalsCalculator.taux(it.taxGroup);
        if ("HT".equals(maj(f.mode)) && taux != null && taux.signum() > 0) {
            return s.add(s.multiply(taux).setScale(2, RoundingMode.CEILING));
        }
        return s;
    }

    /**
     * Contenu d'un X ou d'un Z (exigence 3.3, points g à m) : par devise, montants par
     * type de facture et par groupe, nombre de factures, modes de paiement, réductions
     * commerciales, avoirs ; plus le nombre de ventes incomplètes.
     */
    public static Map<String, Object> contenuXZ(List<InvoiceEntity> normalisees, long ventesIncompletes) {
        Map<String, List<InvoiceEntity>> parDevise = new TreeMap<>();
        for (InvoiceEntity f : normalisees) {
            parDevise.computeIfAbsent(devise(f), d -> new ArrayList<>()).add(f);
        }
        List<Map<String, Object>> devises = new ArrayList<>();
        for (Map.Entry<String, List<InvoiceEntity>> d : parDevise.entrySet()) {
            Map<String, Montants> totalType = new TreeMap<>();
            Map<String, Map<String, Montants>> groupesType = new TreeMap<>();
            Map<String, Long> nombreType = new TreeMap<>();
            Map<String, BigDecimal> paiements = new TreeMap<>();
            Map<String, BigDecimal> remboursements = new TreeMap<>();
            BigDecimal remises = ZERO;
            long facturesRemisees = 0;
            BigDecimal ventes = ZERO;
            BigDecimal avoirs = ZERO;
            long nombreAvoirs = 0;
            Montants net = new Montants();
            for (InvoiceEntity f : d.getValue()) {
                String t = typeDe(f);
                boolean avoir = AVOIRS.contains(t);
                Map<String, Montants> g = parGroupe(f);
                Montants tf = totalDe(g);
                totalType.computeIfAbsent(t, x -> new Montants()).ajouter(tf);
                Map<String, Montants> gt = groupesType.computeIfAbsent(t, x -> new TreeMap<>());
                g.forEach((k, v) -> gt.computeIfAbsent(k, x -> new Montants()).ajouter(v));
                nombreType.merge(t, 1L, Long::sum);
                if (avoir) {
                    avoirs = avoirs.add(tf.total);
                    nombreAvoirs++;
                    net.total = net.total.subtract(tf.total);
                    net.taxable = net.taxable.subtract(tf.taxable);
                    net.taxe = net.taxe.subtract(tf.taxe);
                } else {
                    ventes = ventes.add(tf.total);
                    net.ajouter(tf);
                }
                // j) Modes de paiement (ESPÈCES si la facture n'en précise aucun).
                Map<String, BigDecimal> cible = avoir ? remboursements : paiements;
                boolean paye = false;
                if (f.payments != null) {
                    for (InvoiceEntity.Payment p : f.payments) {
                        if (p != null && p.amount != null) {
                            String mode = maj(p.name);
                            cible.merge(mode.isEmpty() ? "ESPECES" : mode, p.amount, BigDecimal::add);
                            paye = true;
                        }
                    }
                }
                if (!paye) {
                    cible.merge("ESPECES", tf.total, BigDecimal::add);
                }
                // k) Réductions commerciales : prix d'origine supérieur au prix facturé.
                BigDecimal remiseFacture = ZERO;
                if (f.items != null) {
                    for (InvoiceEntity.Item it : f.items) {
                        if (it != null && it.originalPrice != null && it.price != null && it.quantity != null
                                && it.originalPrice.compareTo(it.price) > 0) {
                            remiseFacture = remiseFacture.add(it.originalPrice.subtract(it.price)
                                    .multiply(it.quantity).setScale(2, RoundingMode.HALF_UP));
                        }
                    }
                }
                if (remiseFacture.signum() > 0) {
                    remises = remises.add(remiseFacture);
                    facturesRemisees++;
                }
            }

            List<Map<String, Object>> types = new ArrayList<>();
            List<String> ordre = new ArrayList<>(ORDRE_TYPES);
            totalType.keySet().stream().filter(t -> !ordre.contains(t)).forEach(ordre::add);
            for (String t : ordre) {
                if (!totalType.containsKey(t)) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", t);
                m.put("libelle", TYPES.getOrDefault(t, t));
                m.put("nombre", nombreType.get(t));
                totalType.get(t).vers(m);
                List<Map<String, Object>> groupes = new ArrayList<>();
                groupesType.get(t).forEach((g, v) -> {
                    Map<String, Object> mg = new LinkedHashMap<>();
                    mg.put("groupe", g);
                    mg.put("taux", libelleTaux(g));
                    groupes.add(v.vers(mg));
                });
                m.put("groupes", groupes);
                types.add(m);
            }
            Map<String, Object> md = new LinkedHashMap<>();
            md.put("devise", d.getKey());
            md.put("nombreFactures", (long) d.getValue().size());
            md.put("parType", types);
            md.put("ventes", ventes);
            md.put("avoirs", Map.of("nombre", nombreAvoirs, "montant", avoirs));
            md.put("net", net.vers(new LinkedHashMap<>()));
            md.put("paiements", liste(paiements, "mode", "montant"));
            md.put("remboursements", liste(remboursements, "mode", "montant"));
            md.put("remises", Map.of("factures", facturesRemisees, "montant", remises));
            devises.add(md);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("nombreFactures", (long) normalisees.size());
        r.put("ventesIncompletes", ventesIncompletes);
        r.put("devises", devises);
        return r;
    }

    /**
     * Contenu d'un A (exigence 4.2) : pour chaque article, code, nom, prix unitaire, taux,
     * quantités vendue et retournée (avoirs), stock (non suivi par le SFE), montants ;
     * puis les montants par catégorie (biens, services, taxes) et par groupe.
     */
    public static Map<String, Object> contenuA(List<InvoiceEntity> normalisees) {
        Map<String, Map<String, Object>> articles = new LinkedHashMap<>();
        Map<String, Map<String, Object>> categories = new TreeMap<>();
        for (InvoiceEntity f : normalisees) {
            boolean avoir = AVOIRS.contains(typeDe(f));
            String dev = devise(f);
            if (f.items == null) {
                continue;
            }
            for (InvoiceEntity.Item it : f.items) {
                if (it == null || it.price == null || it.quantity == null) {
                    continue;
                }
                String code = it.code == null || it.code.isBlank() ? maj(it.name) : it.code.trim();
                String groupe = maj(it.taxGroup);
                BigDecimal montant = montantLigne(f, it);
                Map<String, Object> a = articles.computeIfAbsent(dev + "|" + code + "|" + groupe, k -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("code", code);
                    m.put("nom", it.name);
                    m.put("categorie", CATEGORIES.getOrDefault(maj(it.type), maj(it.type)));
                    m.put("groupe", groupe);
                    m.put("taux", libelleTaux(groupe));
                    m.put("devise", dev);
                    m.put("prixUnitaire", it.price);
                    m.put("quantiteVendue", BigDecimal.ZERO);
                    m.put("quantiteRetournee", BigDecimal.ZERO);
                    m.put("stock", null);
                    m.put("montantVendu", ZERO);
                    m.put("montantRetourne", ZERO);
                    return m;
                });
                if (!avoir) {
                    a.put("prixUnitaire", it.price);
                }
                ajouter(a, avoir ? "quantiteRetournee" : "quantiteVendue", it.quantity);
                ajouter(a, avoir ? "montantRetourne" : "montantVendu", montant);

                String categorie = CATEGORIES.getOrDefault(maj(it.type), maj(it.type));
                Map<String, Object> c = categories.computeIfAbsent(dev + "|" + categorie + "|" + groupe, k -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("categorie", categorie);
                    m.put("groupe", groupe);
                    m.put("taux", libelleTaux(groupe));
                    m.put("devise", dev);
                    m.put("quantite", BigDecimal.ZERO);
                    m.put("montant", ZERO);
                    return m;
                });
                ajouter(c, "quantite", avoir ? it.quantity.negate() : it.quantity);
                ajouter(c, "montant", avoir ? montant.negate() : montant);
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("nombreFactures", (long) normalisees.size());
        r.put("articles", new ArrayList<>(articles.values()));
        r.put("categories", new ArrayList<>(categories.values()));
        r.put("stock", "Stock non suivi par le logiciel : quantités en stock non disponibles.");
        return r;
    }

    private static void ajouter(Map<String, Object> m, String cle, BigDecimal v) {
        m.put(cle, ((BigDecimal) m.get(cle)).add(v));
    }

    private static List<Map<String, Object>> liste(Map<String, BigDecimal> m, String cle, String valeur) {
        List<Map<String, Object>> l = new ArrayList<>();
        m.forEach((k, v) -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put(cle, k);
            e.put(valeur, v);
            l.add(e);
        });
        return l;
    }

    // ------------------------------------------------------------------ génération

    public static String titre(String type, Integer numero) {
        return switch (type) {
            case X_QUOTIDIEN -> "Rapport X quotidien";
            case X_PERIODIQUE -> "Rapport X périodique";
            case Z -> "Rapport Z n° " + numero;
            case A -> "Rapport A n° " + numero;
            default -> "Rapport " + type;
        };
    }

    /** Moment retenu pour une facture normalisée (confirmation DGI, sinon mise à jour). */
    private static final String MOMENT = "coalesce(normaliseeLe, updatedAt, createdAt)";

    /**
     * Dernier Z ou A de l'entreprise dans cet environnement e-MCF : au passage en
     * production, la numérotation et la période repartent de zéro (les rapports de
     * test d'homologation n'y comptent pas).
     */
    private static RapportFiscal dernier(Entreprise e, String type, String environnement) {
        return RapportFiscal.find(
                        "entrepriseId = ?1 and type = ?2 and environnementDgi = ?3 order by genereLe desc",
                        e.id, type, environnement)
                .firstResult();
    }

    /**
     * Génère, enregistre et renvoie un rapport. {@code du}/{@code au} ne servent qu'au X
     * périodique (journées incluses).
     */
    @Transactional
    public RapportFiscal generer(Entreprise e, String type, LocalDate du, LocalDate au, String par) {
        LocalDateTime maintenant = LocalDateTime.now();
        // Les factures de test d'homologation ne doivent pas entrer dans les
        // rapports de production (et inversement).
        String environnement = dgiService.environnementPour(e.environnementDgi, e.email).name();
        LocalDateTime debut;
        LocalDateTime fin = maintenant;
        switch (type) {
            case X_QUOTIDIEN, Z -> {
                RapportFiscal z = dernier(e, Z, environnement);
                debut = z == null ? ORIGINE : z.au;
            }
            case A -> {
                RapportFiscal a = dernier(e, A, environnement);
                debut = a == null ? ORIGINE : a.au;
            }
            case X_PERIODIQUE -> {
                if (du == null || au == null || au.isBefore(du)) {
                    throw new IllegalArgumentException("Période invalide : indiquez « du » et « au » (au ≥ du).");
                }
                // Journées incluses (requête « > début ») ; affichage à la seconde.
                debut = du.atStartOfDay().minusSeconds(1);
                fin = au.atTime(23, 59, 59);
            }
            default -> throw new IllegalArgumentException("Type de rapport inconnu : " + type);
        }

        List<InvoiceEntity> normalisees = InvoiceEntity.list(
                "nif = ?1 and status = 'CONFIRMED' and (environnementDgi = ?2 or environnementDgi is null) and "
                        + MOMENT + " > ?3 and " + MOMENT + " <= ?4 order by " + MOMENT,
                e.nif, environnement, debut, fin);
        Map<String, Object> corps;
        if (A.equals(type)) {
            corps = contenuA(normalisees);
        } else {
            long incompletes = InvoiceEntity.count(
                    "nif = ?1 and status <> 'CONFIRMED' and status <> 'CANCELLED' and "
                            + "(environnementDgi = ?2 or environnementDgi is null) and createdAt > ?3 and createdAt <= ?4",
                    e.nif, environnement, debut, fin);
            corps = contenuXZ(normalisees, incompletes);
        }

        RapportFiscal r = new RapportFiscal();
        r.entrepriseId = e.id;
        r.nif = e.nif;
        r.type = type;
        r.environnementDgi = environnement;
        if (Z.equals(type) || A.equals(type)) {
            RapportFiscal precedent = dernier(e, type, environnement);
            r.numero = precedent == null || precedent.numero == null ? 1 : precedent.numero + 1;
        }
        r.du = debut.equals(ORIGINE) ? null : X_PERIODIQUE.equals(type) ? du.atStartOfDay() : debut;
        r.au = fin;
        r.genereLe = maintenant;
        r.generePar = par;

        Map<String, Object> contenu = new LinkedHashMap<>();
        contenu.put("type", type);
        contenu.put("titre", titre(type, r.numero));
        contenu.put("numero", r.numero);
        contenu.put("environnementDgi", environnement);
        Map<String, Object> ent = new LinkedHashMap<>();
        ent.put("denomination", e.nomMagasin != null && !e.nomMagasin.isBlank() ? e.nomMagasin : e.nom);
        ent.put("raisonSociale", e.nom);
        ent.put("nif", e.nif);
        ent.put("isf", e.isf);
        ent.put("nim", e.nim);
        ent.put("adresse", e.adresse);
        ent.put("telephone", e.telephone);
        contenu.put("entreprise", ent);
        Map<String, Object> periode = new LinkedHashMap<>();
        periode.put("du", r.du == null ? null : ISO.format(r.du));
        periode.put("au", ISO.format(r.au));
        periode.put("depuisLeDebut", r.du == null);
        contenu.put("periode", periode);
        contenu.put("genereLe", ISO.format(maintenant));
        contenu.put("generePar", par);
        contenu.putAll(corps);
        try {
            r.contenu = mapper.writeValueAsString(contenu);
        } catch (Exception ex) {
            throw new IllegalStateException("Rapport illisible : " + ex.getMessage(), ex);
        }
        r.persist();
        return r;
    }
}
