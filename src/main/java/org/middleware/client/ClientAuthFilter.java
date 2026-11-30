package org.middleware.client;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.middleware.models.ApiClient;
import org.middleware.models.Entreprise;
import org.middleware.service.CleApiService;
import org.middleware.service.ClientTokenService;

/**
 * Authentification des logiciels intégrateurs par clé d'API sur l'API de
 * facturation ({@code /api/invoice}, {@code /api/info}).
 *
 * <ul>
 *   <li>Clé d'API valide : l'entreprise est reconnue (propriété « client »).</li>
 *   <li>Jeton de connexion (JWT, applications Talo) : laissé à l'authentification JWT.</li>
 *   <li>Sans en-tête : chaque endpoint décide (la plupart exigent une authentification).</li>
 *   <li>Clé inconnue, révoquée ou expirée : 401. Compte suspendu (clé ou JWT) : 403 COMPTE_SUSPENDU avec le motif.</li>
 * </ul>
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
@ApplicationScoped
public class ClientAuthFilter implements ContainerRequestFilter {

    @Inject
    CleApiService cleApiService;

    @Inject
    ClientTokenService tokenService;

    @Override
    public void filter(ContainerRequestContext ctx) {
        // Le chemin peut commencer ou non par « / » selon l'implémentation.
        String path = ctx.getUriInfo().getPath().replaceFirst("^/+", "");
        if (!(path.startsWith("api/invoice") || path.startsWith("api/info") || path.startsWith("api/compte"))) {
            return;
        }

        String header = ctx.getHeaderString("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return;
        }
        String token = header.substring(7).trim();
        if (estJwt(token)) {
            // Le jeton est vérifié plus loin ; ici, seulement refuser clairement un
            // compte suspendu (l'e-mail lu ne sert qu'à interdire, jamais à autoriser).
            Entreprise e = entrepriseDuJwt(token);
            if (e != null && !e.estActif()) {
                suspendu(ctx, e);
            }
            return;
        }

        ApiClient client = tokenService.getClient(token);
        if (client == null) {
            Entreprise suspendue = cleApiService.entrepriseSuspenduePour(token);
            if (suspendue != null) {
                suspendu(ctx, suspendue);
                return;
            }
            abort(ctx, "Clé API invalide, révoquée ou expirée");
            return;
        }
        ctx.setProperty("client", client);
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    static String emailDuJwt(String jwt) {
        try {
            String[] parties = jwt.split("\\.");
            JsonNode corps = JSON.readTree(new String(Base64.getUrlDecoder().decode(parties[1]), StandardCharsets.UTF_8));
            String email = corps.path("email").asText("");
            return email.isBlank() ? corps.path("upn").asText("") : email;
        } catch (Exception e) {
            return "";
        }
    }

    private Entreprise entrepriseDuJwt(String jwt) {
        String email = emailDuJwt(jwt);
        return email.isBlank() ? null : Entreprise.find("email", email).firstResult();
    }

    /** 403 explicite : le logiciel peut afficher le motif au lieu de « clé invalide ». */
    static Map<String, String> corpsSuspendu(Entreprise e) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("code", "COMPTE_SUSPENDU");
        m.put("erreur", "Compte suspendu. Contactez le support pour le réactiver.");
        m.put("motif", e.motifSuspension == null ? "" : e.motifSuspension);
        return m;
    }

    private void suspendu(ContainerRequestContext ctx, Entreprise e) {
        ctx.abortWith(Response.status(Response.Status.FORBIDDEN)
                .type(jakarta.ws.rs.core.MediaType.APPLICATION_JSON)
                .entity(corpsSuspendu(e))
                .build());
    }

    /** Un JWT a trois parties séparées par des points ; nos clés n'en ont pas. */
    static boolean estJwt(String token) {
        return token.chars().filter(c -> c == '.').count() == 2;
    }

    private void abort(ContainerRequestContext ctx, String msg) {
        ctx.abortWith(
                Response.status(Response.Status.UNAUTHORIZED)
                        .entity(msg)
                        .build()
        );
    }
}
