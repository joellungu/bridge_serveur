package org.middleware.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.middleware.models.ApiClient;
import org.middleware.models.Entreprise;
import org.middleware.repository.ApiClientRepository;

/**
 * Cles d'API des logiciels de facturation qui se connectent a Bridge.
 *
 * <p>Une cle appartient a une entreprise (NIF). Elle n'est montree qu'une fois, a sa
 * creation : Bridge n'en garde que l'empreinte SHA-256. L'entreprise peut en avoir
 * plusieurs (un logiciel de caisse, un ERP…) et les revoquer une a une ; la
 * plateforme peut faire de meme pour n'importe quelle entreprise.
 */
@ApplicationScoped
public class CleApiService {

    private static final String PREFIXE_EMPREINTE = "sha256:";
    private static final SecureRandom HASARD = new SecureRandom();

    @Inject
    ApiClientRepository repository;

    /** Vue d'une cle, sans secret. */
    public record VueCle(Long id, String libelle, String prefixe, boolean active, LocalDateTime creeLe,
                         LocalDateTime expireLe, LocalDateTime revoqueeLe, LocalDateTime derniereUtilisation) {
        static VueCle de(ApiClient c) {
            return new VueCle(c.id, c.libelle, c.prefixe, c.active && c.revoqueeLe == null, c.creeLe,
                    c.expiresAt, c.revoqueeLe, c.derniereUtilisation);
        }
    }

    /** Cle tout juste creee : le secret n'apparait qu'ici. */
    public record CleCreee(String cle, VueCle details) {
    }

    public static String empreinte(String cle) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(cle.getBytes(StandardCharsets.UTF_8));
            return PREFIXE_EMPREINTE + HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<VueCle> lister(Entreprise e) {
        return repository.list("entrepriseId = ?1 or (entrepriseId is null and nif = ?2) order by id desc", e.id, e.nif)
                .stream().map(VueCle::de).toList();
    }

    @Transactional
    public CleCreee creer(Entreprise e, String libelle, Integer joursValidite) {
        byte[] octets = new byte[32];
        HASARD.nextBytes(octets);
        String cle = "brg_" + Base64.getUrlEncoder().withoutPadding().encodeToString(octets);
        ApiClient c = new ApiClient();
        c.apiKey = empreinte(cle);
        c.prefixe = cle.substring(0, 10);
        c.libelle = libelle == null || libelle.isBlank() ? "Cle API" : libelle.trim();
        c.entrepriseId = e.id;
        c.nif = e.nif;
        c.companyName = e.nomMagasin != null && !e.nomMagasin.isBlank() ? e.nomMagasin : e.nom;
        c.active = true;
        c.creeLe = LocalDateTime.now();
        if (joursValidite != null && joursValidite > 0) {
            c.expiresAt = c.creeLe.plusDays(joursValidite);
        }
        repository.persist(c);
        return new CleCreee(cle, VueCle.de(c));
    }

    /** Revoque une cle de l'entreprise ; faux si elle ne lui appartient pas. */
    @Transactional
    public boolean revoquer(Entreprise e, Long id) {
        ApiClient c = repository.findById(id);
        if (c == null || !appartient(c, e)) {
            return false;
        }
        c.active = false;
        if (c.revoqueeLe == null) {
            c.revoqueeLe = LocalDateTime.now();
        }
        return true;
    }

    /** Revoque toutes les cles d'une entreprise (suspension). */
    @Transactional
    public int revoquerTout(Entreprise e) {
        int n = 0;
        for (ApiClient c : repository.list("entrepriseId = ?1 or (entrepriseId is null and nif = ?2)", e.id, e.nif)) {
            if (c.active) {
                c.active = false;
                c.revoqueeLe = LocalDateTime.now();
                n++;
            }
        }
        return n;
    }

    /**
     * Cle presentee par un logiciel : renvoie le client si elle est valide et si
     * l'entreprise n'est pas suspendue. Note la derniere utilisation et convertit
     * une cle ancienne stockee en clair.
     */
    @Transactional
    /**
     * Entreprise suspendue à laquelle appartient une clé encore valide : sert à répondre
     * « compte suspendu » plutôt que « clé invalide ». Null dans tous les autres cas.
     */
    public Entreprise entrepriseSuspenduePour(String cle) {
        ApiClient c = repository.findValidClient(cle);
        if (c == null) {
            return null;
        }
        Entreprise e = c.entrepriseId != null
                ? Entreprise.findById(c.entrepriseId)
                : Entreprise.find("nif", c.nif).firstResult();
        return e != null && !e.estActif() ? e : null;
    }

    /** Entreprise d'une clé encore valide, quel que soit son état (route interne Talo). */
    public Entreprise entrepriseDeCle(String cle) {
        ApiClient c = cle == null || cle.isBlank() ? null : repository.findValidClient(cle);
        if (c == null) {
            return null;
        }
        return c.entrepriseId != null
                ? Entreprise.findById(c.entrepriseId)
                : Entreprise.find("nif", c.nif).firstResult();
    }

    public ApiClient reconnaitre(String cle) {
        ApiClient c = repository.findValidClient(cle);
        if (c == null) {
            return null;
        }
        Entreprise e = c.entrepriseId != null
                ? Entreprise.findById(c.entrepriseId)
                : Entreprise.find("nif", c.nif).firstResult();
        if (e != null && !e.estActif()) {
            return null;
        }
        if (!c.apiKey.startsWith(PREFIXE_EMPREINTE)) {
            c.apiKey = empreinte(cle);
            if (c.prefixe == null) {
                c.prefixe = cle.length() > 10 ? cle.substring(0, 10) : cle;
            }
        }
        if (c.entrepriseId == null && e != null) {
            c.entrepriseId = e.id;
        }
        c.derniereUtilisation = LocalDateTime.now();
        return c;
    }

    private static boolean appartient(ApiClient c, Entreprise e) {
        return e.id.equals(c.entrepriseId) || (c.entrepriseId == null && e.nif != null && e.nif.equals(c.nif));
    }
}
