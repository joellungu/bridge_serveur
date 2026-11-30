package org.middleware.resource;

import io.quarkus.panache.common.Sort;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.middleware.models.CauseSuspension;
import org.middleware.models.Entreprise;
import org.middleware.models.EnvironnementDgi;
import org.middleware.models.InvoiceEntity;
import org.middleware.service.AbonnementService;
import org.middleware.service.CleApiService;
import org.middleware.service.DgiService;
import org.middleware.service.Plateforme;

/**
 * Controle de la plateforme sur toutes les entreprises clientes de Bridge :
 * liste et activite, suspension, cles d'API. Reserve aux comptes designes par
 * {@code BRIDGE_PLATEFORME_EMAILS}. Bridge ne garde aucune donnee commerciale
 * (ni clients ni produits) : seulement les comptes et la trace des envois DGI.
 */
@Path("/plateforme")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@RolesAllowed(Plateforme.ROLE)
public class PlateformeResource {

    private static final String CONFIRMEE = "CONFIRMED";

    @Inject
    CleApiService cleApiService;

    @Inject
    DgiService dgiService;

    /** Fiche d'une entreprise cliente, sans aucun secret. */
    public record EntrepriseVue(
            UUID id,
            String nom,
            String nomMagasin,
            String nif,
            String isf,
            String email,
            String telephone,
            boolean actif,
            LocalDateTime creeLe,
            LocalDateTime suspenduLe,
            String motifSuspension,
            boolean jetonDgiConfigure,
            long factures,
            long facturesNormalisees,
            long facturesEnErreur,
            LocalDateTime derniereFacture,
            long clesActives,
            String environnementDgi,
            boolean environnementParDefaut,
            String nim,
            String jetonDgiValideJusqua,
            LocalDate payeJusquau,
            boolean paiementEnRetard,
            boolean suspensionAutomatique,
            String causeSuspension,
            boolean verrouTalo,
            String causeVerrouTalo,
            String motifVerrouTalo,
            LocalDateTime verrouTaloLe,
            boolean utilisable) {
    }

    /** Réactivation (paiement reçu) et/ou nouvelle échéance d'abonnement. */
    public static class Paiement {
        /** Abonnement payé jusqu'à cette date incluse ; null = inchangée. */
        public LocalDate payeJusquau;
    }

    /** Passage d'une entreprise en production (après homologation) ou retour en test. */
    public static class ChangementEnvironnement {
        /** TEST, PRODUCTION, ou vide pour suivre l'environnement par défaut. */
        public String environnement;
        /** Jeton e-MCF de cet environnement (obligatoire pour passer en production). */
        public String dgiToken;
    }

    public record EntrepriseDetail(EntrepriseVue entreprise, List<CleApiService.VueCle> cles) {
    }

    /** Envoi DGI recent, pour suivre l'activite de toutes les entreprises. */
    public record Envoi(String nif, String entreprise, String rn, String type, String status,
                        String errorCode, BigDecimal total, String currency, LocalDateTime creeLe) {
    }

    public static class Suspension {
        public String motif;
        /** IMPAYE (levé par un paiement), LITIGE ou AUTRE (levés à la main seulement). */
        public String cause;
        /** Vrai : les cles d'API de l'entreprise sont aussi revoquees. */
        public boolean revoquerCles;
    }

    public static class NouvelleCle {
        public String libelle;
        public Integer joursValidite;
    }

    // -------------------------------------------------------------------

    @GET
    @Path("/resume")
    public Map<String, Object> resume() {
        LocalDateTime debutJour = LocalDate.now().atStartOfDay();
        return Map.of(
                "entreprises", Entreprise.count(),
                "entreprisesSuspendues", Entreprise.count("actif = false or verrouTalo = true"),
                "facturesAujourdhui", InvoiceEntity.count("createdAt >= ?1", debutJour),
                "normaliseesAujourdhui", InvoiceEntity.count("createdAt >= ?1 and status = ?2", debutJour, CONFIRMEE),
                "erreursAujourdhui", InvoiceEntity.count(
                        "createdAt >= ?1 and errorCode is not null and errorCode <> ''", debutJour));
    }

    @GET
    @Path("/entreprises")
    public List<EntrepriseVue> entreprises(@QueryParam("q") String q, @QueryParam("statut") String statut) {
        String requete = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Entreprise> toutes = Entreprise.listAll(Sort.ascending("nom"));
        return toutes.stream()
                .filter(e -> statut == null || statut.isBlank()
                        || ("suspendues".equals(statut) && !e.estActif())
                        || ("actives".equals(statut) && e.estActif())
                        || ("en_retard".equals(statut) && e.paiementEnRetard(AbonnementService.aujourdhui())))
                .filter(e -> requete.isEmpty() || String.join(" ",
                                texte(e.nom), texte(e.nomMagasin), texte(e.nif), texte(e.email), texte(e.isf))
                        .toLowerCase(Locale.ROOT).contains(requete))
                .map(this::vue)
                .toList();
    }

    @GET
    @Path("/entreprises/{id}")
    public EntrepriseDetail entreprise(@PathParam("id") UUID id) {
        Entreprise e = trouver(id);
        return new EntrepriseDetail(vue(e), cleApiService.lister(e));
    }

    @POST
    @Path("/entreprises/{id}/suspendre")
    @Transactional
    public EntrepriseVue suspendre(@PathParam("id") UUID id, Suspension demande) {
        Entreprise e = trouver(id);
        CauseSuspension cause = demande != null ? CauseSuspension.lire(demande.cause) : null;
        // Déjà suspendu : on change la cause (ex. impayé devenu litige), pas la date.
        if (e.bridgeActif() || e.suspenduLe == null) {
            e.suspenduLe = LocalDateTime.now();
        }
        e.actif = false;
        e.suspensionAutomatique = false;
        e.causeSuspension = (cause != null ? cause : CauseSuspension.AUTRE).name();
        e.motifSuspension = demande != null && demande.motif != null ? demande.motif.trim() : null;
        if (demande != null && demande.revoquerCles) {
            cleApiService.revoquerTout(e);
        }
        return vue(e);
    }

    @POST
    @Path("/entreprises/{id}/reactiver")
    @Transactional
    public Response reactiver(@PathParam("id") UUID id, Paiement paiement) {
        Entreprise e = trouver(id);
        LocalDate echeance = paiement != null && paiement.payeJusquau != null ? paiement.payeJusquau : e.payeJusquau;
        if (echeance != null && echeance.isBefore(AbonnementService.aujourdhui())) {
            // Sinon le contrôle des échéances le suspendrait de nouveau dans l'heure.
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Indiquez la nouvelle échéance (payé jusqu'au) : celle du "
                            + echeance + " est dépassée.")
                    .build();
        }
        e.actif = true;
        e.suspensionAutomatique = false;
        e.causeSuspension = null;
        e.suspenduLe = null;
        e.motifSuspension = null;
        if (paiement != null && paiement.payeJusquau != null) {
            e.payeJusquau = paiement.payeJusquau;
        }
        return Response.ok(vue(e)).build();
    }

    /** Paiement reçu : nouvelle échéance, sans changer l'état du compte. */
    @POST
    @Path("/entreprises/{id}/paiement")
    @Transactional
    public EntrepriseVue paiement(@PathParam("id") UUID id, Paiement paiement) {
        Entreprise e = trouver(id);
        e.payeJusquau = paiement != null ? paiement.payeJusquau : null;
        // Compte suspendu pour impayé : le paiement le réactive (pas un litige).
        AbonnementService.reactiverApresPaiement(e, AbonnementService.aujourdhui());
        return vue(e);
    }

    /**
     * Suppression definitive, seulement pour un compte qui n'a jamais rien envoye
     * a la DGI. Sinon l'historique fiscal doit etre conserve : suspendre le compte.
     */
    @DELETE
    @Path("/entreprises/{id}")
    @Transactional
    public Response supprimer(@PathParam("id") UUID id) {
        Entreprise e = trouver(id);
        long factures = e.nif == null ? 0 : InvoiceEntity.count("nif", e.nif);
        if (factures > 0) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(Map.of("erreur", "Cette entreprise a " + factures
                            + " facture(s) envoyee(s) a la DGI : suspendez le compte au lieu de le supprimer."))
                    .build();
        }
        cleApiService.revoquerTout(e);
        e.delete();
        return Response.noContent().build();
    }

    @POST
    @Path("/entreprises/{id}/environnement-dgi")
    @Transactional
    public Response changerEnvironnement(@PathParam("id") UUID id, ChangementEnvironnement demande) {
        Entreprise e = Entreprise.findById(id);
        if (e == null) {
            throw new NotFoundException("Entreprise introuvable");
        }
        EnvironnementDgi choix;
        try {
            choix = EnvironnementDgi.lire(demande != null ? demande.environnement : null);
        } catch (IllegalArgumentException ex) {
            return Response.status(Response.Status.BAD_REQUEST).entity(ex.getMessage()).build();
        }
        String jeton = demande != null && demande.dgiToken != null && !demande.dgiToken.isBlank()
                ? demande.dgiToken.trim()
                : (e.dgiToken != null && !e.dgiToken.isBlank() ? e.dgiToken : e.token);
        EnvironnementDgi cible = dgiService.environnementPour(choix != null ? choix.name() : null, e.email);
        DgiService.VerificationDgi v = dgiService.verifierJeton(cible, jeton);
        // Le jeton doit être accepté par la DGI sur l'environnement visé.
        if (!v.valide()) {
            return Response.status(Response.Status.CONFLICT).entity(v).build();
        }
        if (!DgiService.memeNif(e.nif, v.nif())) {
            return Response.status(Response.Status.CONFLICT)
                    .entity("Ce jeton e-MCF appartient au NIF " + v.nif() + ", pas au NIF " + e.nif + ".")
                    .build();
        }
        e.environnementDgi = choix != null ? choix.name() : null;
        e.dgiToken = jeton;
        EntrepriseResource.noterVerification(e, v);
        return Response.ok(vue(e)).build();
    }

    @GET
    @Path("/entreprises/{id}/cles")
    public List<CleApiService.VueCle> cles(@PathParam("id") UUID id) {
        return cleApiService.lister(trouver(id));
    }

    /** La cle n'est affichee qu'une fois, dans cette reponse. */
    @POST
    @Path("/entreprises/{id}/cles")
    public Response creerCle(@PathParam("id") UUID id, NouvelleCle demande) {
        CleApiService.CleCreee cle = cleApiService.creer(trouver(id),
                demande != null ? demande.libelle : null,
                demande != null ? demande.joursValidite : null);
        return Response.status(Response.Status.CREATED).entity(cle).build();
    }

    @DELETE
    @Path("/entreprises/{id}/cles/{cleId}")
    public Response revoquerCle(@PathParam("id") UUID id, @PathParam("cleId") Long cleId) {
        if (!cleApiService.revoquer(trouver(id), cleId)) {
            throw new NotFoundException("Cle introuvable");
        }
        return Response.noContent().build();
    }

    @GET
    @Path("/activite")
    public List<Envoi> activite(@QueryParam("nif") String nif, @QueryParam("limit") Integer limit) {
        int max = limit == null || limit <= 0 ? 50 : Math.min(limit, 500);
        var requete = nif == null || nif.isBlank()
                ? InvoiceEntity.<InvoiceEntity>findAll(Sort.descending("createdAt"))
                : InvoiceEntity.<InvoiceEntity>find("nif", Sort.descending("createdAt"), nif.trim());
        return requete.page(0, max).list().stream()
                .map(f -> new Envoi(f.nif, f.companyName, f.rn, f.type, f.status, f.errorCode,
                        f.total, f.currency, f.createdAt))
                .toList();
    }

    // -------------------------------------------------------------------

    private Entreprise trouver(UUID id) {
        Entreprise e = Entreprise.findById(id);
        if (e == null) {
            throw new NotFoundException("Entreprise introuvable");
        }
        return e;
    }

    private EntrepriseVue vue(Entreprise e) {
        String nif = e.nif;
        long factures = nif == null ? 0 : InvoiceEntity.count("nif", nif);
        long normalisees = nif == null ? 0 : InvoiceEntity.count("nif = ?1 and status = ?2", nif, CONFIRMEE);
        long erreurs = nif == null ? 0
                : InvoiceEntity.count("nif = ?1 and errorCode is not null and errorCode <> ''", nif);
        InvoiceEntity derniere = nif == null ? null
                : InvoiceEntity.<InvoiceEntity>find("nif", Sort.descending("createdAt"), nif).firstResult();
        long cles = cleApiService.lister(e).stream().filter(CleApiService.VueCle::active).count();
        return new EntrepriseVue(e.id, e.nom, e.nomMagasin, e.nif, e.isf, e.email, e.telephone,
                e.bridgeActif(), e.creeLe, e.suspenduLe, e.motifSuspension,
                (e.dgiToken != null && !e.dgiToken.isBlank()) || (e.token != null && !e.token.isBlank()),
                factures, normalisees, erreurs, derniere != null ? derniere.createdAt : null, cles,
                dgiService.environnementPour(e.environnementDgi, e.email).name(),
                e.environnementDgi == null || e.environnementDgi.isBlank(),
                e.nim, e.dgiJetonValideJusqua,
                e.payeJusquau, e.paiementEnRetard(AbonnementService.aujourdhui()),
                Boolean.TRUE.equals(e.suspensionAutomatique),
                e.bridgeActif() ? null : e.causeBridge().name(),
                e.verrouilleParTalo(),
                e.verrouilleParTalo() ? e.causeTalo().name() : null,
                e.motifVerrouTalo,
                e.verrouTaloLe,
                e.estActif());
    }

    private static String texte(String s) {
        return s == null ? "" : s;
    }
}
