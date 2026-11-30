package org.middleware.client;

/** Acces de test a la regle de reconnaissance des JWT du filtre. */
public final class ClientAuthFilterAcces {
    private ClientAuthFilterAcces() {
    }

    public static boolean estJwt(String jeton) {
        return ClientAuthFilter.estJwt(jeton);
    }
}
