package org.middleware.resource;

import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.middleware.models.CauseSuspension;
import org.middleware.models.Entreprise;
import org.middleware.service.CleApiService;

/**
 * Routes réservées à Talo (serveur des clients), protégées par un jeton partagé
 * {@code BRIDGE_INTERNAL_TOKEN} envoyé dans l'en-tête {@code X-Bridge-Internal-Token}.
 * Sans jeton configuré, ces routes n'existent pas (404).
 *
 * <p>Verrou Talo : quand Talo suspend un client (impayé Talo, litige), il le recopie
 * ici pour que le client ne le contourne pas en passant directement par Bridge. Ce
 * verrou est indépendant du blocage propre à Bridge : Talo ne lève jamais un blocage
 * Bridge, et la plateforme Bridge ne lève pas le verrou Talo.
 */
@Path("/internal/entreprises")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@PermitAll
public class InterneResource {

    public static final String EN_TETE = "X-Bridge-Internal-Token";

    @ConfigProperty(name = "bridge.internal.token")
    Optional<String> jetonInterne;

    @Inject
    CleApiService cleApiService;

    public static class Etat {
        /** Faux : Talo pose son verrou ; vrai : Talo le lève. */
        public Boolean actif;
        /** IMPAYE, LITIGE ou AUTRE. */
        public String cause;
        public String motif;
        /** Clé d'API de l'entreprise, si Talo ne connaît pas son identifiant Bridge. */
        public String cleApi;
    }

    /** Comparaison en temps constant ; jeton non configuré = toujours refusé. */
    public static boolean jetonValide(String attendu, String recu) {
        if (attendu == null || attendu.isBlank() || recu == null) {
            return false;
        }
        return MessageDigest.isEqual(attendu.trim().getBytes(StandardCharsets.UTF_8),
                recu.trim().getBytes(StandardCharsets.UTF_8));
    }

    /** Pose ou lève le verrou Talo, sans toucher au blocage propre à Bridge. */
    static void appliquerVerrouTalo(Entreprise e, boolean actif, CauseSuspension cause, String motif,
                                    LocalDateTime maintenant) {
        if (actif) {
            e.verrouTalo = false;
            e.causeVerrouTalo = null;
            e.motifVerrouTalo = null;
            e.verrouTaloLe = null;
            return;
        }
        if (!e.verrouilleParTalo()) {
            e.verrouTaloLe = maintenant;
        }
        e.verrouTalo = true;
        e.causeVerrouTalo = (cause != null ? cause : CauseSuspension.AUTRE).name();
        e.motifVerrouTalo = motif == null || motif.isBlank() ? null : motif.trim();
    }

    @POST
    @Path("/{id}/etat")
    @Transactional
    public Response etatParId(@PathParam("id") String id, @HeaderParam(EN_TETE) String jeton, Etat etat) {
        Response refus = controler(jeton, etat);
        if (refus != null) {
            return refus;
        }
        Entreprise e;
        try {
            e = Entreprise.findById(UUID.fromString(id.trim()));
        } catch (IllegalArgumentException ex) {
            e = null;
        }
        return appliquer(e, etat);
    }

    @POST
    @Path("/etat")
    @Transactional
    public Response etatParCle(@HeaderParam(EN_TETE) String jeton, Etat etat) {
        Response refus = controler(jeton, etat);
        if (refus != null) {
            return refus;
        }
        return appliquer(cleApiService.entrepriseDeCle(etat.cleApi), etat);
    }

    private Response controler(String jeton, Etat etat) {
        String attendu = jetonInterne.orElse("");
        if (attendu.isBlank()) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        if (!jetonValide(attendu, jeton)) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("erreur", "Jeton interne invalide")).build();
        }
        if (etat == null || etat.actif == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("erreur", "Champ « actif » obligatoire")).build();
        }
        return null;
    }

    private static Response appliquer(Entreprise e, Etat etat) {
        if (e == null) {
            return Response.status(Response.Status.NOT_FOUND)
                    .entity(Map.of("erreur", "Entreprise introuvable")).build();
        }
        appliquerVerrouTalo(e, etat.actif, CauseSuspension.lire(etat.cause), etat.motif, LocalDateTime.now());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entrepriseId", e.id);
        m.put("verrouTalo", e.verrouilleParTalo());
        m.put("bridgeActif", e.bridgeActif());
        m.put("utilisable", e.estActif());
        return Response.ok(m).build();
    }
}
