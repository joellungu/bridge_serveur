package org.middleware.resource;

import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.middleware.models.ApiClient;
import org.middleware.models.Entreprise;
import org.middleware.service.DgiService;

/**
 * État du compte de facturation, pour les logiciels raccordés (Talo, intégrateurs).
 * Appel léger, sans la DGI : un compte suspendu reçoit 403 « COMPTE_SUSPENDU »
 * (filtre {@code ClientAuthFilter}) avec le motif, un compte actif son résumé.
 */
@Path("/api/compte")
@Produces(MediaType.APPLICATION_JSON)
public class CompteResource {

    @Context
    ContainerRequestContext requestContext;

    @Inject
    JsonWebToken jwt;

    @Inject
    DgiService dgiService;

    @GET
    @PermitAll
    public Response compte() {
        Entreprise e = entreprise();
        if (e == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Clé API ou jeton requis").build();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("actif", e.estActif());
        m.put("nom", e.nom);
        m.put("nif", e.nif);
        m.put("isf", e.isf);
        m.put("environnementDgi", dgiService.environnementPour(e.environnementDgi, e.email).name());
        m.put("nim", e.nim);
        m.put("payeJusquau", e.payeJusquau);
        // Identité de l'entreprise (ses propres données) : en-têtes des factures.
        m.put("id", e.id);
        m.put("email", e.email);
        m.put("nomMagasin", e.nomMagasin);
        m.put("idNat", e.idNat);
        m.put("numeroImpot", e.numeroImpot);
        m.put("rccm", e.rccm);
        m.put("adresse", e.adresse);
        m.put("telephone", e.telephone);
        return Response.ok(m).build();
    }

    private Entreprise entreprise() {
        Object client = requestContext != null ? requestContext.getProperty("client") : null;
        if (client instanceof ApiClient c) {
            if (c.entrepriseId != null) {
                return Entreprise.findById(c.entrepriseId);
            }
            return c.nif == null ? null : Entreprise.find("nif", c.nif).firstResult();
        }
        try {
            String email = jwt != null ? jwt.getClaim("email") : null;
            return email == null ? null : Entreprise.find("email", email).firstResult();
        } catch (Exception ignored) {
            return null;
        }
    }
}
