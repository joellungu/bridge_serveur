package org.middleware.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.faulttolerance.Retry;
import org.middleware.dto.DgiInvoiceRequest;
import org.middleware.dto.DgiResponse;
import org.middleware.models.Entreprise;
import org.middleware.models.EnvironnementDgi;
import org.middleware.models.InvoiceEntity;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.logging.Level;
import java.util.logging.Logger;

@ApplicationScoped
public class DgiService {

    private static final Logger LOG = Logger.getLogger(DgiService.class.getName());
    private static final int DGI_TIMEOUT_SECONDS = 30;

    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper mapper = new ObjectMapper();

    @ConfigProperty(name = "dgi.api.invoice.test")
    String invoiceApiTestUrl;

    @ConfigProperty(name = "dgi.api.invoice.prod")
    String invoiceApiProdUrl;

    @ConfigProperty(name = "dgi.api.info.test")
    String infoApiTestUrl;

    @ConfigProperty(name = "dgi.api.info.prod")
    String infoApiProdUrl;

    @ConfigProperty(name = "dgi.api.test-company-emails")
    String testCompanyEmails;

    /** Environnement des entreprises sans choix propre : TEST avant l'homologation, PRODUCTION après. */
    @ConfigProperty(name = "dgi.environnement.defaut", defaultValue = "PRODUCTION")
    String environnementDefaut;

    /** Comparer les totaux DGI au calcul SFE avant de confirmer (protocole e-MCF). */
    @ConfigProperty(name = "dgi.totals.check", defaultValue = "true")
    boolean totalsCheckEnabled;

    /** Écart toléré entre les totaux DGI et SFE (arrondis). */
    @ConfigProperty(name = "dgi.totals.tolerance", defaultValue = "1.00")
    BigDecimal totalsTolerance;

    public DgiService() {
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * Soumet une facture à la DGI (ÉTAPE 1)
     * Mise à jour et sauvegarde l'InvoiceEntity avec le statut et les données
     * 
     * @param invoice La facture à soumettre
     * @param dgiToken Le token d'authentification DGI
     * @return InvoiceEntity mise à jour avec:
     *         - status = "PHASE1" en succès
     *         - status = "PENDING" + errorCode/errorDesc en cas d'erreur
     *         - uid, total, curTotal, vtotal si succès
     */
    @Retry(maxRetries = 3, delay = 2, delayUnit = ChronoUnit.SECONDS)
    public InvoiceEntity submitInvoicePhase1(InvoiceEntity invoice, String dgiToken) {
        try {
            LOG.info("=== PHASE 1: Soumission de la facture RN=" + invoice.rn + " ===");
            // Trace l'environnement e-MCF reellement utilise : les rapports de
            // production ne doivent pas melanger les factures de test. L'appelant
            // (compte authentifie) peut l'avoir deja fixe : on le respecte.
            if ((invoice.environnementDgi == null || invoice.environnementDgi.isBlank())
                    && invoice.email != null && !invoice.email.isBlank()) {
                invoice.environnementDgi = environnementPour(invoice.email).name();
            }
            
            // Vérification que la facture n'est pas déjà soumise
            if ("CONFIRMED".equals(invoice.status)) {
                LOG.warning("Facture déjà soumise: " + invoice.rn + " (Statut: " + invoice.status + ")");
                invoice.errorCode = "INVOICE_ALREADY_SUBMITTED";
                invoice.errorDesc = "Cette facture a déjà été soumise à la DGI";
                invoice.persist();
                return invoice;
            }
            
            // Étape 1: Soumission de la facture
            JsonNode submissionResponse = submitInvoiceToDgi(invoice, dgiToken);
            
            if (hasError(submissionResponse)) {
                LOG.warning("Erreur lors de la soumission Phase 1: " + submissionResponse.toString());
                invoice.errorCode = extractField(submissionResponse, "errorCode");
                invoice.errorDesc = extractField(submissionResponse, "errorDesc");
                invoice.persist();
                return invoice;
            }
            
            // Extraction et mise à jour des données de soumission
            invoice.uid = extractField(submissionResponse, "uid");
            invoice.total = extractBigDecimal(submissionResponse, "total");
            invoice.curTotal = extractBigDecimal(submissionResponse, "curTotal");
            invoice.vtotal = extractBigDecimal(submissionResponse, "vtotal");
            invoice.status = "PHASE1";
            invoice.errorCode = null;
            invoice.errorDesc = null;
            
            // Sauvegarde de l'entité
            invoice.persist();
            
            LOG.info("✓ PHASE 1 complétée avec succès - UID: " + invoice.uid);
            
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Exception PHASE 1: " + e.getMessage(), e);
            invoice.status = "PENDING";
            invoice.errorCode = "DGI_PHASE1_ERROR";
            invoice.errorDesc = "Erreur lors de la soumission: " + e.getMessage();
            invoice.persist();
        }
        
        return invoice;
    }

    /**
     * Confirme la soumission d'une facture à la DGI (ÉTAPE 2)
     * Mise à jour et sauvegarde l'InvoiceEntity avec les données de confirmation
     * 
     * @param invoice La facture à confirmer (doit avoir un UID de PHASE 1)
     * @param dgiToken Le token d'authentification DGI
     * @return InvoiceEntity mise à jour avec:
     *         - status = "CONFIRMED" en succès
     *         - status = "PHASE1" + errorCode/errorDesc en cas d'erreur
     *         - qrCode, dateTime, codeDEFDGI, nim si succès
     */
    @Retry(maxRetries = 3, delay = 2, delayUnit = ChronoUnit.SECONDS)
    public InvoiceEntity confirmInvoicePhase2(InvoiceEntity invoice, String dgiToken) {
        try {
            LOG.info("=== PHASE 2: Confirmation de la facture UID=" + invoice.uid + " ===");
            
            // Vérification que la facture est en Phase 1
            if (!"PHASE1".equals(invoice.status)) {
                LOG.warning("Facture non prête pour confirmation: " + invoice.rn + " (Statut: " + invoice.status + ")");
                invoice.errorCode = "INVALID_INVOICE_STATUS";
                invoice.errorDesc = "La facture doit être en statut PHASE1 pour être confirmée";
                invoice.persist();
                return invoice;
            }
            
            // Vérification que l'UID existe
            if (invoice.uid == null || invoice.uid.isEmpty()) {
                LOG.warning("UID manquant pour la confirmation");
                invoice.errorCode = "MISSING_UID";
                invoice.errorDesc = "L'UID de soumission est manquant. Veuillez compléter PHASE 1";
                invoice.persist();
                return invoice;
            }

            // Contrôle exigé par le protocole e-MCF : le SFE compare les totaux
            // calculés par la DGI avec son propre calcul et annule la demande
            // en cas d'écart, au lieu de normaliser une facture fausse.
            String ecart = totalsCheckEnabled
                    ? DgiTotalsCalculator.ecart(invoice, invoice.total, invoice.vtotal, totalsTolerance)
                    : null;
            if (ecart != null) {
                LOG.warning("Ecart de totaux pour RN=" + invoice.rn + " : " + ecart);
                cancelInvoiceWithDgi(invoice, dgiToken);
                invoice.status = "CANCELLED";
                invoice.errorCode = "ECART_TOTAUX";
                invoice.errorDesc = ecart;
                invoice.persist();
                return invoice;
            }
            
            // Étape 2: Confirmation
            JsonNode confirmationResponse = confirmInvoiceWithDgi(invoice, dgiToken);
            
            if (hasError(confirmationResponse)) {
                LOG.warning("Erreur lors de la confirmation Phase 2: " + confirmationResponse.toString());
                invoice.errorCode = extractField(confirmationResponse, "errorCode");
                invoice.errorDesc = extractField(confirmationResponse, "errorDesc");
                // Reste en PHASE1 en cas d'erreur confirmation
                invoice.status = "PHASE1";
                invoice.persist();
                return invoice;
            }
            
            // Extraction et mise à jour des données de confirmation
            invoice.qrCode = extractField(confirmationResponse, "qrCode");
            invoice.dateTime = extractField(confirmationResponse, "dateTime");
            invoice.codeDEFDGI = extractField(confirmationResponse, "codeDEFDGI");
            invoice.counters = extractField(confirmationResponse, "counters");
            invoice.nim = extractField(confirmationResponse, "nim");
            invoice.status = "CONFIRMED";
            invoice.normaliseeLe = java.time.LocalDateTime.now();
            invoice.errorCode = null;
            invoice.errorDesc = null;
            
            // Sauvegarde de l'entité
            invoice.persist();
            
            LOG.info("✓ PHASE 2 complétée avec succès - QR Code: " + invoice.qrCode);
            
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Exception PHASE 2: " + e.getMessage(), e);
            invoice.status = "PHASE1";
            invoice.errorCode = "DGI_PHASE2_ERROR";
            invoice.errorDesc = "Erreur lors de la confirmation: " + e.getMessage();
            invoice.persist();
        }
        
        return invoice;
    }

    /**
     * Soumet automatiquement une facture complètement (PHASE 1 + PHASE 2)
     * Retourne l'InvoiceEntity mise à jour
     * 
     * @param invoice La facture à soumettre
     * @param dgiToken Le token d'authentification DGI
     * @return InvoiceEntity mise à jour avec status et erreurs
     */
    @Retry(maxRetries = 2, delay = 2, delayUnit = ChronoUnit.SECONDS)
    public InvoiceEntity submitInvoice(InvoiceEntity invoice, String dgiToken) {
        LOG.info("=== Soumission complète de la facture (PHASE 1 + PHASE 2) ===");
        
        // PHASE 1: Soumission, sauf si elle attend deja la confirmation
        if (!"PHASE1".equals(invoice.status)) {
            invoice = submitInvoicePhase1(invoice, dgiToken);
        }
        
        // Si Phase 1 échoue, retourner l'entité avec l'erreur
        if (!("PHASE1".equals(invoice.status))) {
            return invoice;
        }
        
        // PHASE 2: Confirmation
        return confirmInvoicePhase2(invoice, dgiToken);
    }

    /**
     * Effectue la requête HTTP de soumission à la DGI
     */
    private JsonNode submitInvoiceToDgi(InvoiceEntity invoice, String dgiToken) 
            throws IOException, InterruptedException {
        String jsonPayload = mapper.writeValueAsString(DgiInvoiceRequest.from(invoice));
        
        LOG.fine("Payload soumission: " + jsonPayload.substring(0, Math.min(100, jsonPayload.length())) + "...");
        
        String targetInvoiceUrl = resolveInvoiceApiUrl(invoice);
        LOG.info("URL DGI facture selectionnee pour " + invoice.email + ": " + targetInvoiceUrl);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(targetInvoiceUrl))
                .timeout(Duration.ofSeconds(DGI_TIMEOUT_SECONDS))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + dgiToken)
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        
        LOG.info("[PHASE 1 Response] HTTP " + response.statusCode());
        LOG.fine("Response body: " + response.body());

        return parseDgiResponse(response);
    }

    /**
     * Effectue la requête HTTP de confirmation à la DGI
     */
    private JsonNode confirmInvoiceWithDgi(InvoiceEntity invoice, String dgiToken) 
            throws IOException, InterruptedException {
        
        Map<String, Object> confirmData = Map.of(
                "total", invoice.total != null ? invoice.total : BigDecimal.ZERO,
                "vtotal", invoice.vtotal != null ? invoice.vtotal : BigDecimal.ZERO
        );

        String jsonPayload = mapper.writeValueAsString(confirmData);
        
        LOG.fine("Payload confirmation: " + jsonPayload);
        
        String confirmUrl = resolveInvoiceApiUrl(invoice) + "/" + invoice.uid + "/confirm";
        LOG.info("URL de confirmation: " + confirmUrl);
        
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(confirmUrl))
                .timeout(Duration.ofSeconds(DGI_TIMEOUT_SECONDS))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + dgiToken)
                .PUT(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        
        LOG.info("[PHASE 2 Response] HTTP " + response.statusCode());
        LOG.fine("Response body: " + response.body());

        return parseDgiResponse(response);
    }

    /**
     * Annule une demande de facture en attente (action CANCEL du protocole
     * e-MCF). Aucun élément de sécurité n'est émis pour cette demande.
     */
    private void cancelInvoiceWithDgi(InvoiceEntity invoice, String dgiToken) {
        try {
            String cancelUrl = resolveInvoiceApiUrl(invoice) + "/" + invoice.uid + "/cancel";
            LOG.info("URL d'annulation: " + cancelUrl);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(cancelUrl))
                    .timeout(Duration.ofSeconds(DGI_TIMEOUT_SECONDS))
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + dgiToken)
                    .PUT(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            LOG.info("[CANCEL Response] HTTP " + response.statusCode());
        } catch (Exception e) {
            // La demande expirera d'elle-même après 2 minutes côté e-MCF.
            LOG.log(Level.WARNING, "Annulation DGI impossible pour UID=" + invoice.uid + ": " + e.getMessage(), e);
        }
    }

    public JsonNode getInfoStatus(String dgiToken) throws IOException, InterruptedException {
        return getInfo("status", dgiToken);
    }

    public JsonNode getInfo(String endpoint, String dgiToken) throws IOException, InterruptedException {
        return getInfo(endpoint, dgiToken, null);
    }

    public JsonNode getInfo(String endpoint, String dgiToken, String companyEmail) throws IOException, InterruptedException {
        String cleanEndpoint = endpoint == null ? "" : endpoint.trim();
        if (cleanEndpoint.isBlank() || cleanEndpoint.contains("..") || cleanEndpoint.contains("/") || cleanEndpoint.contains("\\")) {
            throw new IllegalArgumentException("Endpoint d'information DGI invalide");
        }

        String targetInfoUrl = resolveInfoApiUrl(companyEmail);
        LOG.info("URL DGI info selectionnee pour " + companyEmail + ": " + targetInfoUrl);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(targetInfoUrl + "/" + cleanEndpoint))
                .timeout(Duration.ofSeconds(DGI_TIMEOUT_SECONDS))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + dgiToken)
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        LOG.info("[INFO " + cleanEndpoint + " Response] HTTP " + response.statusCode());
        return parseDgiResponse(response);
    }

    private String resolveInvoiceApiUrl(InvoiceEntity invoice) {
        String email = invoice != null ? invoice.email : null;
        return environnementPour(email) == EnvironnementDgi.TEST ? invoiceApiTestUrl : invoiceApiProdUrl;
    }

    private String resolveInfoApiUrl(String companyEmail) {
        return environnementPour(companyEmail) == EnvironnementDgi.TEST ? infoApiTestUrl : infoApiProdUrl;
    }

    /** Environnement e-MCF de l'entreprise : son choix, sinon la liste de test, sinon le défaut. */
    public EnvironnementDgi environnementPour(String email) {
        Entreprise e = null;
        if (email != null && !email.isBlank()) {
            e = Entreprise.find("lower(email) = ?1", email.trim().toLowerCase()).firstResult();
        }
        return environnementPour(e != null ? e.environnementDgi : null, email);
    }

    /** Même règle, pour une entreprise pas encore enregistrée (inscription). */
    public EnvironnementDgi environnementPour(String choixEntreprise, String email) {
        return EnvironnementDgi.choisir(choixEntreprise, email, testCompanyEmails, environnementDefaut);
    }

    // ------------------------------------------------------------------
    // Vérification d'un jeton e-MCF (inscription, passage en production)
    // ------------------------------------------------------------------

    /**
     * Résultat de GET {api_info}/status avec le jeton (e-MCF API v1.3, StatusResponseDto).
     * statut : VALIDE, REFUSE (la DGI rejette le jeton) ou INJOIGNABLE (réseau, API arrêtée).
     */
    public record VerificationDgi(String statut, String environnement, String nif, String nim,
                                  String jetonValideJusqua, String message) {
        public boolean valide() {
            return "VALIDE".equals(statut);
        }

        public boolean refuse() {
            return "REFUSE".equals(statut);
        }
    }

    public VerificationDgi verifierJeton(EnvironnementDgi environnement, String jeton) {
        String env = environnement.name();
        if (jeton == null || jeton.isBlank()) {
            return new VerificationDgi("REFUSE", env, null, null, null, "Jeton e-MCF manquant.");
        }
        String url = (environnement == EnvironnementDgi.TEST ? infoApiTestUrl : infoApiProdUrl) + "/status";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(12))
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + jeton.trim())
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return lireStatut(environnement, response.statusCode(), response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new VerificationDgi("INJOIGNABLE", env, null, null, null, "Vérification DGI interrompue.");
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Statut e-MCF injoignable (" + env + ")", e);
            return new VerificationDgi("INJOIGNABLE", env, null, null, null,
                    "API DGI " + env + " injoignable : le jeton sera vérifié au premier envoi.");
        }
    }

    /** Interprétation de la réponse de /status (séparée pour être testée sans réseau). */
    public VerificationDgi lireStatut(EnvironnementDgi environnement, int codeHttp, String corps) {
        String env = environnement.name();
        if (codeHttp == 401 || codeHttp == 403) {
            return new VerificationDgi("REFUSE", env, null, null, null,
                    "La DGI refuse ce jeton sur l'environnement " + env + " (HTTP " + codeHttp + "). "
                            + "Vérifiez qu'il s'agit bien d'un jeton " + env + " et qu'il n'a pas expiré.");
        }
        if (codeHttp < 200 || codeHttp >= 300) {
            return new VerificationDgi("INJOIGNABLE", env, null, null, null,
                    "API DGI " + env + " indisponible (HTTP " + codeHttp + ").");
        }
        JsonNode json;
        try {
            json = corps == null || corps.isBlank() ? mapper.createObjectNode() : mapper.readTree(corps);
        } catch (Exception e) {
            return new VerificationDgi("INJOIGNABLE", env, null, null, null, "Réponse DGI illisible.");
        }
        String nif = extractField(json, "nif");
        String nim = extractField(json, "nim");
        String validite = extractField(json, "tokenValid");
        if (!json.path("status").asBoolean(false)) {
            return new VerificationDgi("INJOIGNABLE", env, nif, nim, validite,
                    "L'API DGI " + env + " répond mais n'est pas opérationnelle.");
        }
        return new VerificationDgi("VALIDE", env, nif, nim, validite,
                "Jeton e-MCF valide (" + env + ")" + (nim != null ? ", e-MCF " + nim : "")
                        + (validite != null ? ", valable jusqu'au " + validite : "") + ".");
    }

    /** NIF comparés sans espaces ni casse. */
    public static boolean memeNif(String a, String b) {
        if (a == null || b == null) {
            return true;
        }
        return a.replaceAll("\\s", "").equalsIgnoreCase(b.replaceAll("\\s", ""));
    }

    private JsonNode parseDgiResponse(HttpResponse<String> response) throws IOException {
        String body = response.body();
        JsonNode json;
        try {
            json = body == null || body.isBlank()
                    ? mapper.createObjectNode()
                    : mapper.readTree(body);
        } catch (Exception e) {
            json = mapper.createObjectNode()
                    .put("errorCode", "DGI_INVALID_RESPONSE")
                    .put("errorDesc", "Reponse DGI non JSON: " + body);
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String errorCode = extractField(json, "errorCode");
            String description = extractField(json, "errorDesc");
            if (description == null) {
                description = extractField(json, "message");
            }
            if (description == null) {
                description = extractField(json, "error");
            }
            return mapper.createObjectNode()
                    .put("errorCode", errorCode != null ? errorCode : "DGI_HTTP_" + response.statusCode())
                    .put("errorDesc", description != null ? description : "Erreur HTTP DGI " + response.statusCode());
        }

        return json;
    }

    /**
     * Vérifie si la réponse contient une erreur DGI
     */
    private boolean hasError(JsonNode response) {
        return response.has("errorCode") || response.has("errorDesc") || 
               response.has("error");
    }

    /**
     * Traite les erreurs reçues de la DGI
     */
    private DgiResponse handleDgiError(JsonNode errorResponse) {
        DgiResponse dgiResponse = new DgiResponse();
        dgiResponse.success = false;
        dgiResponse.errorCode = extractField(errorResponse, "errorCode");
        dgiResponse.errorDesc = extractField(errorResponse, "errorDesc");
        
        // Fallback si errorDesc n'existe pas
        if (dgiResponse.errorDesc == null) {
            dgiResponse.errorDesc = extractField(errorResponse, "error");
        }
        
        // Fallback sur le message d'erreur brut si tout est nul
        if (dgiResponse.errorCode == null && dgiResponse.errorDesc == null) {
            dgiResponse.errorCode = "UNKNOWN_ERROR";
            dgiResponse.errorDesc = "Erreur DGI non identifiée: " + errorResponse.asText();
        }
        
        LOG.warning("Erreur DGI reçue - Code: " + dgiResponse.errorCode + 
                    ", Description: " + dgiResponse.errorDesc);

        return dgiResponse;
    }

    /**
     * Extrait un champ texte de la réponse JSON
     */
    private String extractField(JsonNode node, String fieldName) {
        if (node == null || !node.has(fieldName)) {
            return null;
        }
        JsonNode field = node.get(fieldName);
        return field.isNull() ? null : field.asText();
    }

    /**
     * Extrait un BigDecimal de la réponse JSON
     */
    private BigDecimal extractBigDecimal(JsonNode node, String fieldName) {
        if (node == null || !node.has(fieldName)) {
            return BigDecimal.ZERO;
        }
        
        JsonNode value = node.get(fieldName);
        
        if (value.isNull()) {
            return BigDecimal.ZERO;
        } else if (value.isNumber()) {
            try {
                return value.decimalValue();
            } catch (Exception e) {
                LOG.warning("Erreur conversion BigDecimal pour " + fieldName);
                return BigDecimal.ZERO;
            }
        } else if (value.isTextual()) {
            try {
                return new BigDecimal(value.asText());
            } catch (NumberFormatException e) {
                LOG.warning("Impossible de convertir '" + value.asText() + "' en BigDecimal");
                return BigDecimal.ZERO;
            }
        }
        
        return BigDecimal.ZERO;
    }
}
