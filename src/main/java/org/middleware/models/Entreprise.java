package org.middleware.models;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.quarkus.hibernate.orm.panache.PanacheEntity;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
public class Entreprise extends PanacheEntityBase {
    //
    @Id
    @GeneratedValue
    @Column(nullable = false, updatable = false)
    public UUID id;
    //
    public String email;
    public String nom;
    public String nif;
    public String idNat;
    public String numeroImpot;
    public String rccm;
    public String adresse;
    public String telephone;
    public String nomMagasin;
    public String role;

    public String isf;

    // Secrets : lus a l'entree, jamais renvoyes dans une reponse JSON.
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "password", length = 255, nullable = false)
    public String password;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "token", columnDefinition = "TEXT")
    public String token;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "dgi_token", columnDefinition = "TEXT")
    public String dgiToken;

    /* Controle par la plateforme (proprietaire de Bridge). */

    /** Faux = compte suspendu : connexion, cles API et envois DGI refuses. Null = actif (comptes anciens). */
    @Column(name = "actif")
    public Boolean actif = true;

    @Column(name = "cree_le")
    public LocalDateTime creeLe;

    @Column(name = "suspendu_le")
    public LocalDateTime suspenduLe;

    @Column(name = "motif_suspension", length = 500)
    public String motifSuspension;

    /** Suspension posée par le contrôle des échéances : levée par un paiement. */
    @Column(name = "suspension_automatique")
    public Boolean suspensionAutomatique = false;

    /** Abonnement payé jusqu'à cette date (incluse). Null = non suivi. */
    @Column(name = "paye_jusquau")
    public java.time.LocalDate payeJusquau;

    /** Échéance de paiement dépassée (le compte n'est pas suspendu pour autant). */
    public boolean paiementEnRetard(java.time.LocalDate aujourdhui) {
        return payeJusquau != null && payeJusquau.isBefore(aujourdhui);
    }

    /* Raccordement e-MCF (DGI). */

    /**
     * TEST ou PRODUCTION. Null = l'entreprise suit l'environnement par défaut de la
     * plateforme (dgi.environnement.defaut) : tout le monde passe en production le jour
     * de l'homologation, sans toucher aux comptes.
     */
    @Column(name = "environnement_dgi", length = 12)
    public String environnementDgi;

    /** NID de l'e-MCF lié au jeton, renvoyé par /api/info/status. */
    @Column(name = "nim", length = 40)
    public String nim;

    /** Validité du jeton e-MCF annoncée par la DGI (texte tel que reçu). */
    @Column(name = "dgi_jeton_valide_jusqua", length = 40)
    public String dgiJetonValideJusqua;

    @Column(name = "dgi_verifie_le")
    public LocalDateTime dgiVerifieLe;

    /** Cause du blocage posé par Bridge : IMPAYE, LITIGE ou AUTRE (voir {@link CauseSuspension}). */
    @Column(name = "cause_suspension", length = 12)
    public String causeSuspension;

    /*
     * Blocage posé par Talo (client suspendu chez Talo : impayé Talo ou litige), recopié
     * ici pour qu'un accès direct à Bridge (plugin Excel, connexion directe) ne le
     * contourne pas. Seul Talo le pose et le lève (route interne).
     */
    @Column(name = "verrou_talo")
    public Boolean verrouTalo = false;

    @Column(name = "cause_verrou_talo", length = 12)
    public String causeVerrouTalo;

    @Column(name = "motif_verrou_talo", length = 500)
    public String motifVerrouTalo;

    @Column(name = "verrou_talo_le")
    public LocalDateTime verrouTaloLe;

    /** Pas de blocage propre à Bridge (impayé Bridge ou décision de la plateforme). */
    public boolean bridgeActif() {
        return !Boolean.FALSE.equals(actif);
    }

    public boolean verrouilleParTalo() {
        return Boolean.TRUE.equals(verrouTalo);
    }

    /** Compte utilisable : ni bloqué par Bridge, ni par Talo. */
    public boolean estActif() {
        return bridgeActif() && !verrouilleParTalo();
    }

    /** Cause du blocage Bridge ; les blocages anciens sans cause : automatique = impayé. */
    public CauseSuspension causeBridge() {
        CauseSuspension c = CauseSuspension.lire(causeSuspension);
        if (c != null) {
            return c;
        }
        return Boolean.TRUE.equals(suspensionAutomatique) ? CauseSuspension.IMPAYE : CauseSuspension.AUTRE;
    }

    public CauseSuspension causeTalo() {
        CauseSuspension c = CauseSuspension.lire(causeVerrouTalo);
        return c == null ? CauseSuspension.AUTRE : c;
    }

    /**
     * Corps du refus 403 « COMPTE_SUSPENDU ». Le blocage Bridge passe avant celui de
     * Talo ; {@code origine} permet à Talo de ne pas prendre son propre verrou pour
     * un blocage Bridge.
     */
    public Map<String, String> refusSuspendu() {
        boolean talo = bridgeActif() && verrouilleParTalo();
        CauseSuspension cause = talo ? causeTalo() : causeBridge();
        String motif = talo ? motifVerrouTalo : motifSuspension;
        Map<String, String> m = new LinkedHashMap<>();
        m.put("code", "COMPTE_SUSPENDU");
        m.put("origine", talo ? "TALO" : "BRIDGE");
        m.put("cause", cause.name());
        m.put("erreur", cause.message);
        m.put("motif", motif == null ? "" : motif);
        return m;
    }
}
