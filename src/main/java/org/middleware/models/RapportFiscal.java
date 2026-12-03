package org.middleware.models;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Rapport statistique généré (tableau de conformité SFE, sections 3 et 4) :
 * X quotidien, X périodique, Z (clôture) ou A (articles). Tout rapport généré est
 * conservé dans le journal électronique (exigence 1.20) et peut être réimprimé.
 * Z et A sont numérotés par entreprise : chacun couvre la période écoulée depuis le
 * précédent de même type.
 */
@Entity
@Table(name = "rapport_fiscal", indexes = {
        @Index(name = "idx_rapport_entreprise", columnList = "entreprise_id, type, genere_le")})
public class RapportFiscal extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    public UUID id;

    @Column(name = "entreprise_id", nullable = false)
    public UUID entrepriseId;

    @Column(name = "nif", length = 40)
    public String nif;

    /** X_QUOTIDIEN, X_PERIODIQUE, Z ou A. */
    @Column(name = "type", length = 16, nullable = false)
    public String type;

    /** Numéro de Z ou de A (1, 2, 3…) ; vide pour un X. */
    @Column(name = "numero")
    public Integer numero;

    /** Environnement e-MCF du rapport : TEST ou PRODUCTION. */
    @Column(name = "environnement_dgi", length = 12)
    public String environnementDgi;

    @Column(name = "du")
    public LocalDateTime du;

    @Column(name = "au")
    public LocalDateTime au;

    @Column(name = "genere_le", nullable = false)
    public LocalDateTime genereLe;

    /** Qui l'a demandé (utilisateur Talo, compte Bridge ou clé d'API). */
    @Column(name = "genere_par", length = 200)
    public String generePar;

    /** Contenu complet du rapport (JSON), tel qu'imprimé. */
    @Column(name = "contenu", columnDefinition = "text")
    public String contenu;
}
