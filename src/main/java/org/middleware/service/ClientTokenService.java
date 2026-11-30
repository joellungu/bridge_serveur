package org.middleware.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.middleware.models.ApiClient;

@ApplicationScoped
public class ClientTokenService {

    @Inject
    CleApiService cleApiService;

    /** Client correspondant a une cle valide, d'une entreprise non suspendue. */
    public ApiClient getClient(String token) {
        return cleApiService.reconnaitre(token);
    }
}
