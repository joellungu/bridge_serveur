package org.middleware.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.middleware.client.EntrepriseAppelante;
import org.middleware.models.Entreprise;
import org.middleware.models.RapportFiscal;
import org.middleware.service.RapportFiscalService;

/**
 * Rapports statistiques X, Z et A de l'entreprise appelante (clé d'API ou jeton
 * Bridge). Chaque rapport généré est enregistré (journal électronique, exigence 1.20)
 * et peut être relu tel quel. Les droits par rôle (un caissier ne voit pas les
 * rapports) sont appliqués par le logiciel client (Talo).
 */
@Path("/api/rapports")
@Produces(MediaType.APPLICATION_JSON)
@PermitAll
public class RapportResource {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    @Context
    ContainerRequestContext contexte;

    @Inject
    JsonWebToken jwt;

    @Inject
    RapportFiscalService service;

    @Inject
    ObjectMapper mapper;

    public static class DemandeX {
        /** Période du X périodique (AAAA-MM-JJ, journées incluses) ; vide = X quotidien. */
        public String du;
        public String au;
    }

    private Response nonAuthentifie() {
        return Response.status(Response.Status.UNAUTHORIZED)
                .entity(Map.of("erreur", "Clé d'API ou jeton requis")).build();
    }

    private Map<String, Object> resume(RapportFiscal r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id);
        m.put("type", r.type);
        m.put("titre", RapportFiscalService.titre(r.type, r.numero));
        m.put("numero", r.numero);
        m.put("environnementDgi", r.environnementDgi);
        m.put("du", r.du == null ? null : ISO.format(r.du));
        m.put("au", r.au == null ? null : ISO.format(r.au));
        m.put("genereLe", ISO.format(r.genereLe));
        m.put("generePar", r.generePar);
        return m;
    }

    private Response complet(RapportFiscal r, Response.Status statut) {
        Map<String, Object> m = resume(r);
        try {
            m.put("contenu", mapper.readTree(r.contenu));
        } catch (Exception e) {
            m.put("contenu", null);
        }
        return Response.status(statut).entity(m).build();
    }

    /** Journal des rapports générés, du plus récent au plus ancien. */
    @GET
    public Response lister(@QueryParam("type") String type, @QueryParam("limite") Integer limite) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return nonAuthentifie();
        }
        int max = limite == null ? 200 : Math.max(1, Math.min(limite, 1000));
        List<RapportFiscal> l = type == null || type.isBlank()
                ? RapportFiscal.find("entrepriseId = ?1 order by genereLe desc", e.id).page(0, max).list()
                : RapportFiscal.find("entrepriseId = ?1 and type = ?2 order by genereLe desc",
                        e.id, type.trim().toUpperCase()).page(0, max).list();
        return Response.ok(l.stream().map(this::resume).toList()).build();
    }

    @GET
    @Path("/{id}")
    public Response lire(@PathParam("id") UUID id) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return nonAuthentifie();
        }
        RapportFiscal r = RapportFiscal.findById(id);
        if (r == null || !e.id.equals(r.entrepriseId)) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("erreur", "Rapport introuvable")).build();
        }
        return complet(r, Response.Status.OK);
    }

    /** X quotidien (depuis le dernier Z) ou X périodique (du … au …). Ne clôture rien. */
    @POST
    @Path("/x")
    @Consumes(MediaType.WILDCARD)
    public Response x(DemandeX demande, @HeaderParam("X-Utilisateur") String utilisateur) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return nonAuthentifie();
        }
        boolean periodique = demande != null && (present(demande.du) || present(demande.au));
        try {
            LocalDate du = periodique ? LocalDate.parse(demande.du.trim()) : null;
            LocalDate au = periodique ? LocalDate.parse(demande.au.trim()) : null;
            return complet(service.generer(e,
                    periodique ? RapportFiscalService.X_PERIODIQUE : RapportFiscalService.X_QUOTIDIEN,
                    du, au, EntrepriseAppelante.auteur(contexte, jwt, utilisateur)), Response.Status.CREATED);
        } catch (Exception ex) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erreur", ex instanceof IllegalArgumentException ? ex.getMessage()
                            : "Dates invalides : format AAAA-MM-JJ attendu.")).build();
        }
    }

    /** Z : clôture de la période écoulée depuis le dernier Z (numéroté, définitif). */
    @POST
    @Path("/z")
    @Consumes(MediaType.WILDCARD)
    public Response z(@HeaderParam("X-Utilisateur") String utilisateur) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return nonAuthentifie();
        }
        return complet(service.generer(e, RapportFiscalService.Z, null, null,
                EntrepriseAppelante.auteur(contexte, jwt, utilisateur)), Response.Status.CREATED);
    }

    /** A : détail des articles depuis le dernier A (numéroté). */
    @POST
    @Path("/a")
    @Consumes(MediaType.WILDCARD)
    public Response a(@HeaderParam("X-Utilisateur") String utilisateur) {
        Entreprise e = EntrepriseAppelante.de(contexte, jwt);
        if (e == null) {
            return nonAuthentifie();
        }
        return complet(service.generer(e, RapportFiscalService.A, null, null,
                EntrepriseAppelante.auteur(contexte, jwt, utilisateur)), Response.Status.CREATED);
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }
}
