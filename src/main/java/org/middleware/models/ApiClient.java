package org.middleware.models;

import jakarta.persistence.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Cle d'API d'un logiciel de facturation qui se connecte a Bridge.
 *
 * <p>La colonne apiKey contient l'empreinte « sha256:… » de la cle, jamais la cle
 * elle-meme. Les cles anciennes stockees en clair sont converties a leur premier usage.
 */
@Entity
@Table(name = "api_clients")
public class ApiClient {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(unique = true, nullable = false)
    public String apiKey;

    public String companyName;

    public String nif;

    public boolean active = true;

    public LocalDateTime expiresAt;

    @Column(name = "entreprise_id")
    public UUID entrepriseId;

    /** Nom donne par l'entreprise (« Logiciel de caisse », « ERP »…). */
    @Column(length = 120)
    public String libelle;

    /** Debut lisible de la cle (« brg_AbC1… ») pour la reconnaitre dans une liste. */
    @Column(length = 16)
    public String prefixe;

    @Column(name = "cree_le")
    public LocalDateTime creeLe;

    @Column(name = "revoquee_le")
    public LocalDateTime revoqueeLe;

    @Column(name = "derniere_utilisation")
    public LocalDateTime derniereUtilisation;
}
