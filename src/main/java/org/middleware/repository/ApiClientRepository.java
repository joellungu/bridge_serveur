package org.middleware.repository;

import io.quarkus.hibernate.orm.panache.PanacheRepository;
import jakarta.enterprise.context.ApplicationScoped;
import org.middleware.models.ApiClient;
import org.middleware.service.CleApiService;

import java.time.LocalDateTime;

@ApplicationScoped
public class ApiClientRepository implements PanacheRepository<ApiClient> {

    /**
     * Cle valide : active, non expiree. La recherche se fait sur l'empreinte ;
     * une cle ancienne stockee en clair est encore reconnue (CleApiService la
     * convertit en empreinte a son premier usage).
     */
    public ApiClient findValidClient(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        return find("(apiKey = ?1 or apiKey = ?2) and active = true and (expiresAt is null or expiresAt > ?3)",
                CleApiService.empreinte(token), token, now)
                .firstResult();
    }
}
