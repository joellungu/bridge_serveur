# Bridge

Passerelle de facturation électronique **DGI RDC** (e-MCF). Bridge ne gère ni
les clients, ni les produits, ni l'équipe : il normalise les factures, conserve
la trace fiscale, vérifie les jetons e-MCF et choisit la route DGI
(`TEST` / `PRODUCTION`) de chaque entreprise.

## Rôle

- `POST /api/invoice` : normalisation d'une facture (PHASE 1 + PHASE 2).
- `POST /api/invoice/upload-excel` : import d'un classeur de factures.
- `GET /api/journal` : journal électronique (toutes les factures, tous états).
- `GET /api/rapports`, `POST /api/rapports/x|z|a` : rapports DGI X, Z et A.
- `GET /api/compte` : état léger du compte et de l'environnement DGI.
- `POST /entreprises/save` : ouverture technique d'un compte Bridge par Talo
  (vérification du jeton e-MCF, clé d'API).
- `/plateforme/...` : administration technique des comptes Bridge (suspension,
  échéances, clés d'API, environnement DGI), réservée aux comptes configurés et
  utilisée par **Bridge Admin** (`SvelteKitProjets/bridge_admin`).

## Clients et Talo

Les comptes clients, le catalogue, les utilisateurs et les rapports sont gérés
par **Talo** (`talo_serveur`). Talo appelle Bridge avec la clé d'API de
l'entreprise ; le téléphone, le logiciel de bureau et le web client ne parlent
qu'à Talo. Le propriétaire de la plateforme administre les entreprises depuis
**Bridge Admin**, jamais depuis un produit client.

## Configuration

Les variables Heroku sont prioritaires, avec des valeurs locales par défaut :

```properties
quarkus.http.port=${PORT:9090}
quarkus.datasource.jdbc.url=${JDBC_DATABASE_URL:jdbc:postgresql://localhost:5432/bridge}
quarkus.datasource.username=${JDBC_DATABASE_USERNAME:postgres}
quarkus.datasource.password=${JDBC_DATABASE_PASSWORD:}
dgi.environnement.defaut=${DGI_ENVIRONNEMENT_DEFAUT:TEST}
```

- `DGI_ENVIRONNEMENT_DEFAUT=TEST` pendant l'homologation, puis `PRODUCTION`.
- `BRIDGE_PLATEFORME_EMAILS` : e-mails des propriétaires Bridge (accès direct
  `/plateforme`, utilisé par Bridge Admin).
- `BRIDGE_INTERNAL_TOKEN` : jeton partagé avec Talo pour les routes internes
  (synchronisation des verrous, clé d'API à l'inscription).

## Développement

```powershell
.\mvnw.cmd quarkus:dev
.\mvnw.cmd test
.\mvnw.cmd package
```
