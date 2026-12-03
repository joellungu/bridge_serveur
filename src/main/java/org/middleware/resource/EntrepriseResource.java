package org.middleware.resource;


import java.net.URI;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.eclipse.microprofile.jwt.JsonWebToken;
import org.middleware.models.Entreprise;
import org.middleware.models.EnvironnementDgi;
import org.middleware.service.CleApiService;
import org.middleware.service.DgiService;
import org.middleware.service.JwtService;
import org.middleware.service.Plateforme;
import org.mindrot.jbcrypt.BCrypt;

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Comptes des entreprises clientes de Bridge.
 *
 * <p>Une entreprise ne voit et ne modifie que son propre compte. La liste de
 * toutes les entreprises, la suppression et la suspension sont reservees a la
 * plateforme ({@link PlateformeResource}).
 */
@Path("/entreprises")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class EntrepriseResource {


    @Inject
    JsonWebToken jwt;

    @Inject
    JwtService jwtService;

    @Inject
    CleApiService cleApiService;

    @Inject
    DgiService dgiService;

    @Inject
    Plateforme plateforme;

    // ========= DTO LOGIN =========
    public static class LoginRequest {
        public String email;
        public String password;
    }

    // ========= DTO CREATE/UPDATE =========
    public static class UserDTO {
        public String email;
        public String nom;
        public String nif;
        public String idNat;
        public String numeroImpot;
        public String rccm;
        public String adresse;
        public String telephone;
        public String nomMagasin;
        /** Ignore : le role n'est jamais choisi par la requete. */
        public String role;
        public String isf;
        public String token;
        public String dgiToken;
        public String password;
        /** TEST ou PRODUCTION ; vide = environnement par défaut de la plateforme. */
        public String environnementDgi;

        public UserDTO() {}
    }

    /** Demande de nouvelle cle d'API. */
    public static class NouvelleCle {
        public String libelle;
        /** Duree de validite en jours (vide = sans expiration). */
        public Integer joursValidite;
    }

    // -------------------------
    // Compte de l'entreprise connectee
    // -------------------------

    @GET
    @RolesAllowed({"USER", "ADMIN"})
    @Path("/current")
    public Entreprise getAdmin() {
        return entrepriseConnectee();
    }

    @GET
    @Path("/{id}")
    @RolesAllowed({"USER", "ADMIN", Plateforme.ROLE})
    public Entreprise get(@PathParam("id") UUID id) {
        return autorisee(id);
    }

    @POST
    @Path("/save")
    @PermitAll
    @Transactional
    public Response create(UserDTO dto) {
        if (dto == null || dto.email == null || dto.password == null || dto.nom == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                .entity("Champs obligatoires manquants")
                .build();
        }
        if (Entreprise.find("lower(email) = ?1", dto.email.trim().toLowerCase(Locale.ROOT)).firstResult() != null) {
            return Response.status(Response.Status.CONFLICT)
                    .entity("Email déjà utilisé")
                    .build();
        }
        if (dto.token == null || dto.token.isEmpty()) {
            return Response.status(Response.Status.BAD_REQUEST)
                .entity("Le champ 'token' est obligatoire")
                .build();
        }

        // Raccordement e-MCF : le jeton est vérifié auprès de la DGI avant de créer le compte.
        EnvironnementDgi choix;
        try {
            choix = EnvironnementDgi.lire(dto.environnementDgi);
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(e.getMessage()).build();
        }
        String jetonDgi = dto.dgiToken != null && !dto.dgiToken.isBlank() ? dto.dgiToken : dto.token;
        DgiService.VerificationDgi verification = dgiService.verifierJeton(
                dgiService.environnementPour(choix != null ? choix.name() : null, dto.email), jetonDgi);
        if (verification.refuse()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(verification.message()).build();
        }
        if (verification.valide() && dto.nif != null && !DgiService.memeNif(dto.nif, verification.nif())) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Ce jeton e-MCF appartient au NIF " + verification.nif()
                            + ", pas au NIF " + dto.nif + " déclaré.")
                    .build();
        }

        Entreprise user = new Entreprise();
        // Le role n'est plus choisi par la requete : tout nouveau compte est une entreprise cliente.
        user.role = "USER";
        user.nif = dto.nif;
        user.idNat = dto.idNat;
        user.numeroImpot = dto.numeroImpot;
        user.rccm = dto.rccm;
        user.adresse = dto.adresse;
        user.telephone = dto.telephone;
        user.nomMagasin = dto.nomMagasin;
        user.email = dto.email.trim().toLowerCase(Locale.ROOT);
        user.isf = dto.isf;
        user.password = BCrypt.hashpw(dto.password, BCrypt.gensalt());
        user.nom = dto.nom;
        user.dgiToken = dto.dgiToken != null ? dto.dgiToken : dto.token;
        user.token = dto.token;
        user.actif = true;
        user.creeLe = LocalDateTime.now();
        user.environnementDgi = choix != null ? choix.name() : null;
        noterVerification(user, verification);
        if (user.nif == null || user.nif.isBlank()) {
            user.nif = verification.nif();
        }
        user.persist();

        HashMap data = buildAuthResponse(user);
        data.put("verificationDgi", verification);

        return Response.created(URI.create("/entreprises/" + user.id))
                .entity(data)
                .build();
    }

    @PUT
    @Path("/{id}")
    @RolesAllowed({"USER", "ADMIN", Plateforme.ROLE})
    @Transactional
    public Entreprise update(@PathParam("id") UUID id, UserDTO dto) {
        Entreprise user = autorisee(id);
        if (dto == null) {
            return user;
        }
        // Champs non fournis : valeur actuelle conservee. Le role ne change jamais ici.
        user.email = garder(dto.email, user.email);
        user.nif = garder(dto.nif, user.nif);
        user.idNat = garder(dto.idNat, user.idNat);
        user.numeroImpot = garder(dto.numeroImpot, user.numeroImpot);
        user.rccm = garder(dto.rccm, user.rccm);
        user.adresse = garder(dto.adresse, user.adresse);
        user.telephone = garder(dto.telephone, user.telephone);
        user.nomMagasin = garder(dto.nomMagasin, user.nomMagasin);
        user.isf = garder(dto.isf, user.isf);
        user.nom = garder(dto.nom, user.nom);
        user.dgiToken = garder(dto.dgiToken, user.dgiToken);
        user.token = garder(dto.token, user.token);
        if (dto.password != null && !dto.password.isEmpty()) {
            user.password = BCrypt.hashpw(dto.password, BCrypt.gensalt());
        }
        return user;
    }

    // -------------------------
    // Cles d'API de l'entreprise (logiciels qui se connectent a Bridge)
    // -------------------------

    @GET
    @Path("/current/cles")
    @RolesAllowed({"USER", "ADMIN"})
    public List<CleApiService.VueCle> mesCles() {
        return cleApiService.lister(entrepriseConnectee());
    }

    /** Vérifie à nouveau le jeton e-MCF de l'entreprise connectée (NIF, NIM, validité). */
    @POST
    @Path("/current/verifier-dgi")
    @RolesAllowed({"USER", "ADMIN"})
    @Transactional
    public DgiService.VerificationDgi verifierDgi() {
        Entreprise e = entrepriseConnectee();
        DgiService.VerificationDgi v = dgiService.verifierJeton(
                dgiService.environnementPour(e.environnementDgi, e.email),
                e.dgiToken != null && !e.dgiToken.isBlank() ? e.dgiToken : e.token);
        noterVerification(e, v);
        return v;
    }

    static void noterVerification(Entreprise e, DgiService.VerificationDgi v) {
        if (v == null || !v.valide()) {
            return;
        }
        e.nim = v.nim();
        e.dgiJetonValideJusqua = v.jetonValideJusqua();
        e.dgiVerifieLe = LocalDateTime.now();
    }

    /** La cle n'est affichee qu'une fois, dans cette reponse. */
    @POST
    @Path("/current/cles")
    @RolesAllowed({"USER", "ADMIN"})
    public Response creerCle(NouvelleCle demande) {
        CleApiService.CleCreee cle = cleApiService.creer(entrepriseConnectee(),
                demande != null ? demande.libelle : null,
                demande != null ? demande.joursValidite : null);
        return Response.status(Response.Status.CREATED).entity(cle).build();
    }

    @DELETE
    @Path("/current/cles/{cleId}")
    @RolesAllowed({"USER", "ADMIN"})
    public Response revoquerCle(@PathParam("cleId") Long cleId) {
        if (!cleApiService.revoquer(entrepriseConnectee(), cleId)) {
            throw new NotFoundException("Cle introuvable");
        }
        return Response.noContent().build();
    }

    // -------------------------
    // LOGIN
    // -------------------------

    @POST
    @Path("/login")
    @PermitAll
    public Response login(LoginRequest request) {
        Entreprise entreprise = request == null || request.email == null ? null
                : Entreprise.find("lower(email) = ?1", request.email.trim().toLowerCase(Locale.ROOT)).firstResult();

        if (entreprise == null || request.password == null || entreprise.password == null
                || !BCrypt.checkpw(request.password, entreprise.password)) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity("Email ou mot de passe incorrect")
                    .build();
        }
        if (!entreprise.estActif()) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(entreprise.refusSuspendu())
                    .build();
        }
        HashMap data = buildAuthResponse(entreprise);

        return Response.ok(data).build();
    }

    // -------------------------
    // Outils
    // -------------------------

    private Entreprise entrepriseConnectee() {
        String email = jwt.getClaim("email");
        if (email == null) {
            throw new NotAuthorizedException("Token invalide");
        }
        Entreprise e = Entreprise.find("email", email).firstResult();
        if (e == null) {
            throw new NotAuthorizedException("Utilisateur non trouvé");
        }
        if (!e.estActif()) {
            throw new ForbiddenException("Compte suspendu");
        }
        return e;
    }

    /** L'entreprise elle-meme, ou n'importe laquelle pour la plateforme. */
    private Entreprise autorisee(UUID id) {
        Entreprise cible = Entreprise.findById(id);
        if (jwt.getGroups() != null && jwt.getGroups().contains(Plateforme.ROLE)) {
            if (cible == null) {
                throw new NotFoundException("Entreprise introuvable");
            }
            return cible;
        }
        Entreprise moi = entrepriseConnectee();
        if (cible == null || !moi.id.equals(cible.id)) {
            throw new ForbiddenException("Acces limite a votre propre compte");
        }
        return cible;
    }

    private static String garder(String nouveau, String actuel) {
        return nouveau != null ? nouveau : actuel;
    }

    private HashMap buildAuthResponse(Entreprise entreprise) {
        HashMap data = new HashMap();
        data.put("bridge_token", jwtService.generateJWT(entreprise));
        data.put("data", toUserData(entreprise));
        return data;
    }

    private HashMap toUserData(Entreprise entreprise) {
        HashMap user = new HashMap();
        user.put("id", entreprise.id != null ? entreprise.id.toString() : null);
        user.put("email", entreprise.email);
        user.put("nom", entreprise.nom);
        user.put("nif", entreprise.nif);
        user.put("idNat", entreprise.idNat);
        user.put("numeroImpot", entreprise.numeroImpot);
        user.put("rccm", entreprise.rccm);
        user.put("adresse", entreprise.adresse);
        user.put("telephone", entreprise.telephone);
        user.put("nomMagasin", entreprise.nomMagasin);
        user.put("role", entreprise.role);
        user.put("isf", entreprise.isf);
        user.put("nim", entreprise.nim);
        // Compte du propriétaire de Bridge : les logiciels affichent l'espace « Plateforme ».
        user.put("plateforme", plateforme.estPlateforme(entreprise.email));
        user.put("environnementDgi", entreprise.environnementDgi);
        // Donnees de l'entreprise connectee elle-meme (utilisees par le logiciel de bureau).
        user.put("token", entreprise.token);
        user.put("dgiToken", entreprise.dgiToken);
        return user;
    }

}
