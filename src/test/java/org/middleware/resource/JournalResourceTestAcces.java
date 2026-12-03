package org.middleware.resource;

/** Accès de test aux règles du journal. */
public final class JournalResourceTestAcces {
    private JournalResourceTestAcces() {
    }

    public static String statut(String s) {
        return JournalResource.statut(s);
    }
}
