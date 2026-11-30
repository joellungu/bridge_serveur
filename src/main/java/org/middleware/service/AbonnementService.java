package org.middleware.service;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.logging.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.middleware.models.CauseSuspension;
import org.middleware.models.Entreprise;

/**
 * Abonnements : un client dont l'échéance « payé jusqu'au » est dépassée est suspendu
 * automatiquement (sur tous les canaux : logiciel de bureau, plugin Excel, Talo,
 * intégrateurs). Un paiement qui repousse l'échéance lève un blocage pour impayé
 * (automatique ou posé à la main) ; un litige reste en place jusqu'à une réactivation
 * à la main. Le verrou posé par Talo n'est jamais touché ici.
 */
@ApplicationScoped
public class AbonnementService {

    private static final Logger LOG = Logger.getLogger(AbonnementService.class.getName());

    /** Les échéances se comptent à l'heure de Kinshasa. */
    public static final ZoneId FUSEAU = ZoneId.of("Africa/Kinshasa");

    private static final DateTimeFormatter JOUR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    @ConfigProperty(name = "bridge.abonnement.suspension-auto", defaultValue = "true")
    boolean suspensionAuto;

    /** Jours de tolérance après l'échéance avant la suspension. */
    @ConfigProperty(name = "bridge.abonnement.delai-grace-jours", defaultValue = "0")
    int delaiGrace;

    @Inject
    Plateforme plateforme;

    public static LocalDate aujourdhui() {
        return LocalDate.now(FUSEAU);
    }

    /** Échéance dépassée (délai de grâce compris) d'un compte actif, hors compte plateforme. */
    public static boolean aSuspendre(Entreprise e, LocalDate aujourdhui, int delaiGrace, boolean comptePlateforme) {
        return e.bridgeActif()
                && !comptePlateforme
                && e.payeJusquau != null
                && e.payeJusquau.plusDays(Math.max(0, delaiGrace)).isBefore(aujourdhui);
    }

    public static void suspendreAutomatiquement(Entreprise e, LocalDateTime maintenant) {
        e.actif = false;
        e.suspensionAutomatique = true;
        e.causeSuspension = CauseSuspension.IMPAYE.name();
        e.suspenduLe = maintenant;
        e.motifSuspension = "Abonnement expiré le " + e.payeJusquau.format(JOUR) + " (suspension automatique)";
    }

    /**
     * Après un paiement : lève le blocage Bridge pour impayé si la nouvelle échéance
     * couvre aujourd'hui. Un litige ou un autre motif reste. Renvoie vrai si levé.
     */
    public static boolean reactiverApresPaiement(Entreprise e, LocalDate aujourdhui) {
        if (e.bridgeActif() || e.causeBridge() != CauseSuspension.IMPAYE
                || e.payeJusquau == null || e.payeJusquau.isBefore(aujourdhui)) {
            return false;
        }
        e.actif = true;
        e.suspensionAutomatique = false;
        e.causeSuspension = null;
        e.suspenduLe = null;
        e.motifSuspension = null;
        return true;
    }

    /** Contrôle des échéances : au démarrage (après une minute), puis toutes les heures. */
    @Scheduled(every = "1h", delayed = "1m", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    @Transactional
    public void verifierEcheances() {
        if (!suspensionAuto) {
            return;
        }
        LocalDate jour = aujourdhui();
        List<Entreprise> echues = Entreprise.list(
                "(actif is null or actif = true) and payeJusquau is not null and payeJusquau < ?1",
                jour.minusDays(Math.max(0, delaiGrace)));
        LocalDateTime maintenant = LocalDateTime.now(FUSEAU);
        for (Entreprise e : echues) {
            if (aSuspendre(e, jour, delaiGrace, plateforme.estPlateforme(e.email))) {
                suspendreAutomatiquement(e, maintenant);
                LOG.info("Abonnement expiré : " + e.nom + " (NIF " + e.nif + ") suspendu automatiquement.");
            }
        }
    }
}
