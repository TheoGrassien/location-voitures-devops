# Location de voitures — projet DevOps / Cloud

Projet du cours d'intégration du cloud, DevOps et conteneurisation (EFREI, S9).
Sujet : une application de location de voitures avec réservations, découpée en microservices.

Remise le 7 février sur Moodle : code sur GitHub et mini rapport (explications, captures d'écran du fonctionnement, captures du profil Google Skills Boost).

| Palier | Contenu | État |
|---|---|---|
| 10/20 | Service `cars` (catalogue), image Docker, Docker Hub, Deployment + Service Kubernetes | fait |
| 12/20 | Gateway Istio : point d'entrée unique, routage `/api/cars` vers `cars` | fait, testé sur Minikube |
| 14/20 | Service `reservations`, qui appelle `cars` en REST à travers le service mesh | fait, testé sur Minikube |
| 15/20 | Service `notifications`, relié à `reservations` par des événements RabbitMQ (`reservation.created`, `reservation.cancelled`) | fait, testé sur Minikube |
| 16/20 | Bases de données : PostgreSQL pour `cars` et `reservations` (une base par service, pattern *outbox*), MongoDB pour la projection de `notifications` | fait, testé sur Minikube |
| 18/20 | Sécurité du cluster : mTLS obligatoire et autorisations entre services (Istio), RBAC Kubernetes, conteneurs durcis, images épinglées et analysées | fait, testé sur Minikube |
| 20/20 | Déploiement dans un cloud et/ou cluster sécurisé | à faire |
| Rendu | Mini rapport avec captures d'écran, rédigé à part et déposé en PDF sur Moodle | en cours, complété à chaque palier |

## DevOps & conteneurisation : les TP appliqués au projet

Les TP du cours ([charroux/rental](https://github.com/charroux/rental), dossier `course/labs`) sont réalisés sur ce dépôt plutôt que sur l'application d'exemple. Pour chaque TP, les fichiers où trouver la mise en place.

Les workflows tournent sur chaque pull request (sans filtre `paths`, pour que les contrôles requis existent toujours) et sur `main`. Une commande locale reproduit les portes tests + qualité + politique supply chain :

```bash
pip install -r requirements-dev.txt     # Ruff, une seule fois
python3 scripts/devops.py verify        # s'arrête au premier échec, code de retour 1
python3 scripts/devops.py compose-test  # graphe Compose : scénario nominal puis dégradé
```

### TP 01 : une CI observable et bloquante

| Exigence | Mise en place |
|---|---|
| Tests, qualité et image séparés, image construite après les deux (`needs`) | [`.github/workflows/java-service.yml`](.github/workflows/java-service.yml) : jobs `Java tests`, `Java quality`, `Docker image`, partagés par les trois services via un workflow réutilisable |
| Un workflow par service | [`ci-cars.yml`](.github/workflows/ci-cars.yml), [`ci-reservations.yml`](.github/workflows/ci-reservations.yml), [`ci-notifications.yml`](.github/workflows/ci-notifications.yml) |
| Porte qualité Java (Checkstyle) | [`config/checkstyle/checkstyle.xml`](config/checkstyle/checkstyle.xml) (imports inutilisés, accolades obligatoires, instructions vides, longueur de ligne, tabulations, `switch` sans `default`…) ; plugin `maven-checkstyle-plugin` dans chaque `pom.xml` ([exemple](services/cars/pom.xml)) ; `./mvnw checkstyle:check` |
| Porte qualité Python (Ruff, familles `E`, `F`, `I`, plus `W`, `B`, `UP`) | [`pyproject.toml`](pyproject.toml), [`requirements-dev.txt`](requirements-dev.txt), job `Python quality` de [`ci-repository.yml`](.github/workflows/ci-repository.yml) : le seul code Python du dépôt est l'outillage (script local, tests d'intégration) |
| Tests réels en CI | `./mvnw clean test` : les tests Testcontainers (PostgreSQL, MongoDB, RabbitMQ) tournent sur le runner, qui dispose de Docker, au lieu d'être ignorés |
| Rapports téléchargeables même en cas d'échec | `actions/upload-artifact` avec `if: always()` et 7 jours de rétention : `<service>-test-reports` (Surefire), `<service>-checkstyle-report` |
| Timeouts, permissions minimales, cache, annulation des exécutions obsolètes | `timeout-minutes` sur chaque job ; `permissions: contents: read` par défaut, droits élargis job par job ; `cache: maven` de `setup-java` et cache Buildx `type=gha` ; `concurrency` + `cancel-in-progress` |
| Téléchargements Maven fiables | Maven Central répondait HTTP 429 (limitation de débit) aux neuf jobs lancés à froid : la CI passe par le miroir officiel de Maven Central chez Google ([`.github/maven/settings.xml`](.github/maven/settings.xml), argument `MAVEN_MIRROR` des Dockerfile) ; rien ne change en local |
| Aucune publication depuis une PR | `push` de l'image seulement si `push` sur `main` (variable `PUBLISH`) ; les PR construisent l'image sans la pousser |
| Détection de secrets sur tout l'historique | [`ci-security.yml`](.github/workflows/ci-security.yml) : Gitleaks avec `fetch-depth: 0` |
| Commande locale | [`scripts/devops.py`](scripts/devops.py) : `test`, `lint-java`, `lint-python`, `lint`, `verify` (choisit `mvnw.cmd` sous Windows) |
| Protection de `main` | Réglage GitHub (Settings → Branches) : contrôles requis listés ci-dessous |

Expérience d'échec (commits « échec volontaire » puis « rétablissement » de la PR #6) : l'assertion `hasSize(4)` de `CarControllerTests.listsTheStartingCars` passée à 5.

1. Premier job en échec : `cars / Java tests` ; `cars / Java quality` réussit en parallèle, `cars / Docker image` et `cars / Supply chain` sont ignorés (`needs`).
2. Ligne qui identifie la cause : `[ERROR]   CarControllerTests.listsTheStartingCars:31 JSON path "$"`.
3. Le rapport structuré reste disponible : artefact `cars-test-reports` (XML Surefire), téléversé grâce à `if: always()`.
4. Retour en 40 s environ entre le push et l'échec du job.

Contrôles à rendre obligatoires sur `main` : `cars / Java tests`, `cars / Java quality`, `cars / Docker image` (idem pour `reservations` et `notifications`), `Python quality`, `Supply-chain policy`, `Secret detection`, `Dependency review`, `Inter-service integration`.

Pourquoi pas de filtre `paths` sur `pull_request` : un workflow filtré ne démarre pas, donc ne produit aucun statut ; un contrôle requis qui n'arrive jamais bloque la PR indéfiniment. Le filtre n'est appliqué qu'au `push` sur `main`, où il évite de republier une image inchangée.

Secret exposé, trois gestes différents : supprimer la ligne ne retire pas le secret de l'historique ; **révoquer** le secret (le régénérer chez le fournisseur) est la seule mesure qui le rend inutilisable, et vient en premier ; réécrire l'historique (`git filter-repo`) nettoie le dépôt, mais ne sert à rien seul, car le secret a pu être copié entre-temps.

### TP 02 : produire et vérifier les preuves d'une image

| Exigence | Mise en place |
|---|---|
| Actions GitHub épinglées par SHA complet, version lisible en commentaire | tous les fichiers de [`.github/workflows/`](.github/workflows/) |
| Images de base épinglées par digest (tag conservé) | `FROM eclipse-temurin:21-jdk@sha256:…` dans les [Dockerfile](services/cars/Dockerfile) ; PostgreSQL, MongoDB et RabbitMQ par digest dans [`docker-compose.yml`](docker-compose.yml) (mêmes digests que `k8s/`) |
| Mises à jour par PR ordinaires | [`.github/dependabot.yml`](.github/dependabot.yml) : `github-actions`, `docker` (3 Dockerfiles groupés), `docker-compose`, `maven` |
| Politique locale | `python3 scripts/devops.py supply-chain-policy` ([`scripts/devops.py`](scripts/devops.py)) : échoue sur une action sans SHA ou une image sans digest ; aussi exécutée en CI (job `Supply-chain policy`) |
| Revue des dépendances d'une PR, seuil `high` | [`ci-dependencies.yml`](.github/workflows/ci-dependencies.yml) ; nécessite le graphe de dépendances (Settings → Code security → Dependency graph), sinon l'API répond `Forbidden` |
| Publication GHCR, identifiée par le digest sorti de Buildx | job `Docker image` : `ghcr.io/theograssien/location-voitures-devops/<service>`, amd64 + arm64 |
| SBOM SPDX JSON par image (Syft) | job `Supply chain` : `anchore/sbom-action` sur `image@digest`, artefact `<service>-sbom.spdx.json` (7 jours) |
| Signature Cosign sans clé | `cosign sign` avec l'identité OIDC du workflow, aucune clé ni secret |
| Attestations de provenance et de SBOM | `actions/attest` (provenance, puis `sbom-path`), poussées dans le registre |
| Vérification avant le scan | `cosign verify` (identité `…/.github/workflows/java-service.yml@refs/heads/main`), `gh attestation verify` limité au workflow signataire, puis au prédicat SPDX |
| Scan du même digest | Trivy sur `image@digest` (jamais `latest`), SARIF envoyé dans Security → Code scanning, catégorie `trivy-<service>` |

Le job `Supply chain` ne tourne qu'après publication sur `main`. Vérifier une image à la main :

```bash
IMAGE=ghcr.io/theograssien/location-voitures-devops/cars@sha256:<digest>
cosign verify "$IMAGE" \
  --certificate-identity https://github.com/TheoGrassien/location-voitures-devops/.github/workflows/java-service.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
gh attestation verify "oci://$IMAGE" --repo TheoGrassien/location-voitures-devops --format json
```

La Dependency Review porte sur le **changement déclaré** par la PR (le delta du `pom.xml`), avant fusion. Trivy inspecte le **contenu réel** de l'image publiée, paquets Ubuntu du JRE compris, que la PR ne déclare pas.

### TP 03 : faire communiquer les services

Le projet avait déjà la communication REST `reservations → cars` (paliers 14-15) : client `RestClient` isolé, adresse et délais configurables, erreurs traduites en 503. Le TP ajoute l'environnement Compose et le test du graphe réel en CI.

| Exigence | Mise en place |
|---|---|
| Contrat explicite et types de données | `GET`/`PATCH /api/cars/{id}` consommés par [`CarsClient`](services/reservations/src/main/java/fr/efrei/reservations/CarsClient.java), type [`Car`](services/reservations/src/main/java/fr/efrei/reservations/Car.java) ; événements versionnés ([contrat](#les-événements-palier-15)) |
| Client HTTP configurable avec délais | [`CarsClientConfig`](services/reservations/src/main/java/fr/efrei/reservations/CarsClientConfig.java) et [`application.properties`](services/reservations/src/main/resources/application.properties) : `cars.url`, `cars.connect-timeout=2s`, `cars.read-timeout=5s` |
| Indisponibilité → 503, sans valeur par défaut | [`CarsUnavailableException`](services/reservations/src/main/java/fr/efrei/reservations/CarsUnavailableException.java) |
| Réponse hors contrat → 502 | [`CarsClient`](services/reservations/src/main/java/fr/efrei/reservations/CarsClient.java) vérifie les champs obligatoires et lève [`CarsContractException`](services/reservations/src/main/java/fr/efrei/reservations/CarsContractException.java) ; `available` est un `Boolean` pour qu'un champ absent ne vaille pas `false` |
| Tests du client et du contrôleur | [`CarsClientTests`](services/reservations/src/test/java/fr/efrei/reservations/CarsClientTests.java) (`MockRestServiceServer`), [`ReservationControllerTests`](services/reservations/src/test/java/fr/efrei/reservations/ReservationControllerTests.java) |
| Réseau Compose par nom de service, attente de santé réelle | [`docker-compose.yml`](docker-compose.yml) : `CARS_URL=http://cars:8080`, `jdbc:postgresql://postgres:5432/…`, `mongodb://…@mongodb:27017`, `SPRING_RABBITMQ_HOST=rabbitmq` ; une base et un rôle par service comme dans Kubernetes ([`compose/`](compose/)) ; `healthcheck` sur la readiness Spring (base incluse), PostgreSQL, MongoDB et RabbitMQ, `depends_on: condition: service_healthy` ; ni IP fixe ni `container_name` |
| Tests boîte noire, bibliothèque standard | [`tests/integration/test_inter_service.py`](tests/integration/test_inter_service.py) : réservation (prix calculé depuis `cars`, voiture louée), notification reçue via l'outbox, RabbitMQ et MongoDB, 409, annulation, 422, 400 |
| Scénario dégradé | `python3 scripts/devops.py degraded`, `cars` arrêté : 503 en 2 s et aucune réservation enregistrée |
| Contrôle CI et journaux conservés | [`ci-integration.yml`](.github/workflows/ci-integration.yml) : `up --wait`, tests nominaux, `stop cars`, test dégradé, `docker compose logs` téléversés avec `if: always()`, `down` avec `if: always()` |

Les deux délais : `connect-timeout` borne l'établissement de la connexion TCP (service arrêté, mauvaise adresse) ; `read-timeout` borne l'attente de la réponse une fois connecté (service lent ou bloqué).

Diagnostiquer une rupture :

```bash
docker compose ps
docker compose logs reservations cars
docker compose exec reservations getent hosts cars
```

| Panne provoquée | Tests en échec | Code observé | Indice | Couche |
|---|---|---|---|---|
| `CARS_URL=http://carz:8080` (mauvais nom) | `lifecycle` et `unknown_car` | 503 au lieu de 201 et 422 | `detail` : « Le service cars ne répond pas » ; `getent hosts carz` ne résout rien | réseau (DNS) |
| `reservations` attend `dailyPrice` au lieu de `pricePerDay` | `lifecycle` | avant correction : 500 ; après : 502 | avant : `NullPointerException … Car.pricePerDay() is null` dans les logs ; après : `detail` « Réponse invalide du service cars pour la voiture 1 : champ(s) absent(s) pricePerDay » | contrat |

Ces deux pannes ont été provoquées et observées (images modifiées, hors dépôt). La seconde a révélé un défaut : une réponse de `cars` hors contrat donnait une 500 (NullPointerException), et un champ `available` absent aurait fait passer la voiture pour louée. Les tests unitaires ne le voyaient pas, car chaque côté teste sa propre copie du contrat. Corrigé : `CarsClient` valide la réponse et `reservations` répond 502 Bad Gateway avec le champ fautif, sans rien enregistrer ([tests](services/reservations/src/test/java/fr/efrei/reservations/CarsClientTests.java)).

## Architecture

```
client ─▶ istio-ingressgateway ─┬─ /api/cars ───────────▶ cars ───────────▶ PostgreSQL (base cars)
          (istio-system)        │                           ▲
                                │                           │ REST
                                ├─ /api/reservations ───▶ reservations ───▶ PostgreSQL (base reservations
                                │                           │                + table outbox_event)
                                │                           │ relais de l'outbox (AMQP)
                                │                           ▼
                                │                       RabbitMQ  (exchange location.events)
                                │                           │
                                └─ /api/notifications ──▶ notifications ──▶ MongoDB (projection)
```

Trois microservices en Java 21 / Spring Boot 4, un broker RabbitMQ, une instance PostgreSQL (deux bases séparées) et une base MongoDB. Chaque pod contient l'application et un proxy Envoy injecté par Istio.

- **Synchrone (REST)** : `reservations` a besoin d'une réponse de `cars` (la voiture est-elle libre ?) avant de répondre au client.
- **Asynchrone (événements)** : `reservations` annonce ce qui s'est passé sans attendre personne ; `notifications` réagit quand il peut. Si `notifications` est arrêté, les réservations continuent de fonctionner et les événements l'attendent dans sa queue.
- **Une base par service** : aucun service ne lit les tables d'un autre. `cars` et `reservations` partagent l'instance PostgreSQL pour économiser la mémoire de Minikube, mais chacun a sa base et son utilisateur, sans droit sur l'autre base.

## Les bases de données (palier 16)

| Service | Base | Contenu | Accès |
|---|---|---|---|
| `cars` | PostgreSQL, base `cars` | table `car` | Spring Data JDBC |
| `reservations` | PostgreSQL, base `reservations` | tables `reservation`, `active_car_reservation` (verrou), `outbox_event` | Spring Data JDBC, `JdbcClient` |
| `notifications` | MongoDB, base `notifications` | collections `reservation_views` (projection) et `notifications` | `MongoTemplate` (Spring Data MongoDB) |

- **Schéma versionné par Flyway** : chaque service crée ses tables au démarrage à partir de `src/main/resources/db/migration` (`V1__...sql`, `V2__...sql`). Les voitures de départ sont insérées par une migration.
- **En mémoire d'abord, sans Kubernetes** : sans configuration, `cars` et `reservations` démarrent sur une base H2 en mémoire. Le SQL des migrations est compatible H2 et PostgreSQL. Dans Kubernetes, les variables `SPRING_DATASOURCE_*` les branchent sur PostgreSQL.
- **Pattern outbox** (corrige la limite de double écriture du palier 15) : la réservation et son événement sont enregistrés dans la même transaction, l'événement dans la table `outbox_event`. Un relais publie ensuite les événements en attente toutes les secondes, et ne les marque publiés qu'après la confirmation de RabbitMQ. Si RabbitMQ est en panne, la réservation réussit et l'événement part à son retour : rien n'est perdu.
- **Pas de double location avec 2 réplicas** : la table `active_car_reservation` a pour clé primaire l'identifiant de la voiture. Si deux pods `reservations` réservent la même voiture au même instant, PostgreSQL fait attendre le second puis le refuse (409). Testé avec deux réservations simultanées sur un vrai PostgreSQL.
- **Projection dans MongoDB** : `notifications` ne garde des événements que ce qui lui sert à s'adresser au client (nom, voiture, dates, prix, statut). L'identifiant de la voiture et la durée ne sont pas repris. La projection est mise à jour par chaque événement et se lit sans appeler `reservations` : `GET /api/notifications/reservations?customer=...`.
- **Idempotence en base** : une notification a pour `_id` l'`eventId` de son événement. MongoDB refuse un second document avec le même `_id`, donc un événement reçu deux fois, même par deux pods différents, ne produit qu'une notification.

## La sécurité du cluster (palier 18)

| Mesure | Où | Effet |
|---|---|---|
| **mTLS obligatoire** | `k8s/securite-istio.yaml` (`PeerAuthentication` `STRICT`) | Tout le trafic entre pods est chiffré et authentifié par les proxys Envoy. Un pod hors du mesh ne peut plus joindre les services. |
| **Tout refusé par défaut** | `k8s/securite-istio.yaml` (`AuthorizationPolicy`) | Chaque service n'accepte que ses clients légitimes, reconnus à leur compte de service : la gateway pour les chemins publics, `reservations` pour `GET`/`PATCH` sur `cars`, chaque service pour sa base, `reservations` et `notifications` pour RabbitMQ. |
| **Un compte de service par pod**, sans jeton | chaque manifeste | Identité du pod dans le mesh. Aucun pod n'a de jeton d'accès à l'API Kubernetes : une application compromise ne peut pas piloter le cluster. |
| **RBAC** | `k8s/rbac.yaml` | Deux rôles limités au namespace : `observateur` (consulter, sans lire les Secrets) et `deployeur` (changer l'image et le nombre de réplicas d'un Deployment, sans Secrets, `exec` ni suppression). |
| **Conteneurs durcis** | `securityContext` | Services Java : utilisateur non root (1001), système de fichiers en lecture seule (`/tmp` seul en écriture), aucun privilège Linux, profil seccomp. Bases : images officielles qui démarrent en root pour préparer leurs fichiers puis passent sur leur utilisateur ; seuls les 5 privilèges nécessaires sont gardés, sans gain de privilège possible. |
| **Images épinglées** | `image: …@sha256:…` | Kubernetes lance exactement l'image vérifiée, même si quelqu'un republie le même tag sur Docker Hub. |
| **Registre** | compte Docker Hub | Double authentification, `docker login` avec un jeton d'accès (pas le mot de passe), analyse des vulnérabilités (Docker Scout ou Trivy). |

Testé sur Minikube : tous les pods en `2/2` avec le mTLS `STRICT` ; l'API marche toujours via la gateway (une annulation passe par `cars`, PostgreSQL, RabbitMQ et MongoDB) ; un pod hors du mesh est coupé (`Connection reset by peer`) ; un pod du mesh non autorisé reçoit `RBAC: access denied` ; les 5 `kubectl auth can-i` donnent les réponses attendues ; `cars` tourne sous l'uid 1001 et ne peut pas écrire dans `/app`. Les bases s'initialisent et redémarrent avec les 5 privilèges gardés.

Limites connues :

- Les ports internes d'Erlang de RabbitMQ (4369, 25672) restent hors du proxy, donc hors mTLS. Ils ne servent qu'aux outils d'administration dans le pod.
- Pas de `NetworkPolicy` : le réseau par défaut de Minikube ne les applique pas. Le contrôle des flux est fait par Istio (`AuthorizationPolicy`), au niveau des proxys.
- Trivy (`tt94/cars:1.1.0`) : aucune vulnérabilité dans le `.jar`, mais 4 de gravité HIGH dans la `libc` de l'image de base Ubuntu 26.04, avec des versions corrigées disponibles. À corriger en reconstruisant les images sur une base à jour.
- Les Secrets Kubernetes sont encodés en base64 dans etcd, pas chiffrés. Dans un cloud, on activerait le chiffrement d'etcd ou un gestionnaire de secrets.

## Le service `cars` (catalogue)

4 voitures au démarrage.

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/cars` | Liste les voitures (`?available=true` pour filtrer) |
| `GET` | `/api/cars/{id}` | Une voiture, ou 404 |
| `POST` | `/api/cars` | Ajoute une voiture (201, ou 400 si invalide, 409 si l'immatriculation existe) |
| `PATCH` | `/api/cars/{id}` | Change la disponibilité : `{"available": false}` |

## Le service `reservations`

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/reservations` | Liste les réservations |
| `GET` | `/api/reservations/{id}` | Une réservation, ou 404 |
| `POST` | `/api/reservations` | Réserve une voiture (voir ci-dessous) |
| `POST` | `/api/reservations/{id}/cancel` | Annule : statut `CANCELLED`, la voiture redevient disponible (409 si déjà annulée) |

Création d'une réservation, dans une transaction :

1. `GET /api/cars/{id}` sur `cars` : la voiture existe-t-elle, est-elle disponible, quel est son prix ?
2. Calcul du prix total : prix par jour × nombre de jours (date de fin exclue).
3. Enregistrement de la réservation (`CONFIRMED`) et du verrou de la voiture (refus 409 si elle a déjà une réservation active).
4. Enregistrement de l'événement `reservation.created` dans l'outbox.
5. `PATCH /api/cars/{id}` sur `cars` : la voiture passe à `available: false`. En dernier : si `cars` ne répond pas, la transaction est annulée et rien n'est enregistré.
6. Réponse 201. L'événement part dans RabbitMQ dans la seconde qui suit.

| Cas | Réponse |
|---|---|
| Champ manquant, date de début passée, fin pas après le début | 400 |
| Voiture inconnue de `cars` | 422 |
| Voiture déjà louée (ou réservée au même instant par un autre pod) | 409 |
| `cars` injoignable ou trop lent (2 s pour se connecter, 5 s pour répondre) | 503, rien n'est enregistré |
| Réponse de `cars` hors contrat (champ obligatoire absent) | 502, rien n'est enregistré |

Les erreurs sont au format standard *Problem Details* (RFC 9457) : le message est dans le champ `detail`.

```bash
curl -X POST localhost:8080/api/reservations -H 'Content-Type: application/json' \
  -d '{"carId":1,"customerName":"Alice Martin","startDate":"2027-01-10","endDate":"2027-01-13"}'
```

Limites connues :

- La disponibilité d'une voiture est un simple booléen. Une voiture réservée est indisponible jusqu'à l'annulation, quelles que soient les dates.
- L'appel `PATCH` à `cars` a lieu pendant la transaction de `reservations`. Si `cars` a bien enregistré le changement mais que la validation de la transaction échoue ensuite (base coupée à cet instant précis), la voiture reste marquée louée sans réservation. Le corriger demanderait une saga avec compensation ; le risque est jugé acceptable ici.

## Les événements (palier 15)

`reservations` publie un événement à chaque changement, dans l'exchange RabbitMQ `location.events` (type *topic*). La clé de routage est le type de l'événement.

| Événement | Publié quand | Consommé par |
|---|---|---|
| `reservation.created` | une réservation est confirmée | `notifications` : message de confirmation au client |
| `reservation.cancelled` | une réservation est annulée | `notifications` : message d'annulation au client |

Contrat (version 1), en JSON :

```json
{
  "eventId": "6be9c9e8-6a38-4e2d-8130-9cf157c549eb",
  "eventType": "reservation.created",
  "eventVersion": 1,
  "occurredAt": "2026-12-01T12:53:41.180Z",
  "data": {
    "reservationId": 2, "carId": 2, "carLabel": "Peugeot 308 (BB-456-BB)",
    "customerName": "Bob Durand", "startDate": "2027-02-01", "endDate": "2027-02-03",
    "days": 2, "totalPrice": 99.80, "status": "CONFIRMED"
  }
}
```

Topologie et garanties :

```
location.events (topic) ──reservation.*──▶ notifications.reservation-events ──▶ notifications
                                                  │ échec définitif
location.events.dlx (direct) ──────────────▶ notifications.reservation-events.dlq
```

- **Une queue durable par consommateur** : si `notifications` est arrêté, les événements s'y accumulent et sont traités à son retour.
- **Messages persistants et confirmations de publication** (*publisher confirms*) : le relais de l'outbox attend que RabbitMQ ait pris chaque message en charge avant de le marquer publié.
- **Acquittement après traitement** et **prefetch borné** (10 messages en cours au plus).
- **Nouvelles tentatives** : 3, espacées de 1, 2 puis 4 s. Ensuite, le message part dans la **dead-letter queue** (`.dlq`) au lieu d'être perdu ou rejoué sans fin. Un message illisible ou d'une version inconnue y part directement.
- **Consommateur idempotent** : RabbitMQ, comme le relais de l'outbox, livre « au moins une fois », donc un événement peut arriver deux fois. `notifications` reconnaît le doublon à son `eventId` et l'ignore.
- **Ordre** : le relais publie les événements dans l'ordre où ils ont été écrits, un lot à la fois même avec 2 pods (lignes verrouillées par `SELECT ... FOR UPDATE`). En cas de livraison dans le désordre malgré tout (nouvelle tentative), la projection reste juste : une réservation annulée n'est jamais remise à `CONFIRMED`.
- ~~Limite de double écriture~~ (palier 15) : corrigée au palier 16 par l'outbox.

## Le service `notifications`

Consomme les événements de réservation et envoie un message au client. L'envoi (e-mail, SMS…) est simulé : le message est écrit dans les logs et consultable via l'API.

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/notifications` | Notifications envoyées, la plus récente en premier |
| `GET` | `/api/notifications/reservations` | Projection des réservations (`?customer=Alice Martin` pour un seul client) |

Santé des trois services (utilisée par les probes Kubernetes) : `/actuator/health/readiness` et `/actuator/health/liveness`.

## Lancer en local, sans Kubernetes

`cars` et `reservations` utilisent une base H2 en mémoire : rien à installer. Il faut un RabbitMQ (identifiants par défaut `guest`/`guest`, interface sur http://localhost:15672) et un MongoDB pour `notifications` :

```bash
docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:4.1-management
```

```bash
docker run -d --name mongodb -p 27017:27017 mongo:8.0
```

Puis, dans trois terminaux :

```bash
cd services/cars
./mvnw spring-boot:run
```

```bash
cd services/reservations
SERVER_PORT=8081 CARS_URL=http://localhost:8080 ./mvnw spring-boot:run
```

```bash
cd services/notifications
SERVER_PORT=8082 ./mvnw spring-boot:run
```

Puis `curl localhost:8081/api/reservations` et `curl localhost:8082/api/notifications`.

Tests de chaque service : `./mvnw test`. Les tests d'API tournent sur H2 ; ceux qui ont besoin d'un vrai PostgreSQL, RabbitMQ ou MongoDB les lancent eux-mêmes dans Docker (Testcontainers) et sont ignorés si Docker ne tourne pas.

| Service | Tests | Dont sur de vrais conteneurs |
|---|---|---|
| `cars` | 9 | API complète sur PostgreSQL |
| `reservations` | 19 | deux réservations simultanées de la même voiture sur PostgreSQL ; outbox publiée dans RabbitMQ |
| `notifications` | 15 | projection et idempotence sur MongoDB ; parcours RabbitMQ → MongoDB, dead-letter queue |

## Lancer avec Docker Compose

Les trois services, PostgreSQL, MongoDB et RabbitMQ, configurés comme dans Kubernetes (une base et un rôle par service) :

```bash
docker compose up --build --detach --wait   # cars :8080, reservations :8081, notifications :8082
python3 scripts/devops.py integration
docker compose down --volumes
```

Interface RabbitMQ sur http://localhost:15672 (`location` / `location-dev`). Les mots de passe de [`docker-compose.yml`](docker-compose.yml) sont des valeurs de développement local, surchargeables par variables d'environnement (`CARS_DB_PASSWORD`, `RABBITMQ_PASSWORD`…) ; ceux de Kubernetes restent dans des Secrets. Docker Desktop doit disposer d'assez de mémoire : arrêter Minikube (`minikube stop`) avant si besoin.

## Images Docker

Même Dockerfile en deux étapes pour les trois services (compilation avec le JDK, exécution avec le seul JRE, utilisateur non root).

```bash
docker build -t cars:1.1.0 services/cars
docker run -p 4000:8080 cars:1.1.0
curl localhost:4000/api/cars
```

Publication sur Docker Hub (images amd64 et arm64, pour tourner aussi sur un cluster cloud) :

```bash
docker login
docker buildx create --name multiarch --driver docker-container   # une seule fois
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/cars:1.1.0 --push services/cars
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/reservations:1.2.0 --push services/reservations
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/notifications:1.1.0 --push services/notifications
```

Versions du palier 16 : `cars` 1.1.0, `reservations` 1.2.0, `notifications` 1.1.0 (bases de données). Changer de tag oblige Kubernetes à télécharger la nouvelle image au lieu de réutiliser l'ancienne, déjà présente dans Minikube.

Images publiques : `https://hub.docker.com/r/tt94/cars`, `https://hub.docker.com/r/tt94/reservations`, `https://hub.docker.com/r/tt94/notifications`

Depuis le palier 18, les manifestes désignent chaque image par son empreinte (`tt94/cars:1.1.0@sha256:…`). Après avoir publié une nouvelle version, reporter sa nouvelle empreinte dans le manifeste :

```bash
docker buildx imagetools inspect tt94/cars:1.1.0 --format '{{json .Manifest.Digest}}'
```

Sécurité du registre (palier 18) :

- Activer la double authentification sur Docker Hub (paramètres de sécurité du compte : https://hub.docker.com/settings/security).
- Se connecter avec un jeton d'accès personnel en lecture et écriture, à la place du mot de passe : `docker login -u tt94`, puis coller le jeton.
- Analyser les images avant de les déployer, avec Trivy (`brew install trivy`) :

```bash
trivy image --severity HIGH,CRITICAL tt94/cars:1.1.0
```

```bash
trivy config k8s/
```

## Déploiement dans Minikube, derrière la gateway Istio

Les services ne sont pas exposés directement (Services `ClusterIP`) : tout le trafic externe entre par la gateway Istio.

| Fichier | Rôle |
|---|---|
| `k8s/gateway.yaml` | `Gateway` (HTTP, port 80 de l'ingress gateway) ; `VirtualService` `location` : `/api/cars` → `cars`, `/api/reservations` → `reservations`, `/api/notifications` → `notifications` ; `VirtualService` `cars-internal` : délai et nouvelles tentatives des appels `reservations → cars` dans le mesh ; `DestinationRule` `cars` |
| `k8s/cars-*.yaml`, `k8s/reservations-*.yaml`, `k8s/notifications-*.yaml` | Deployment (probes, ressources, labels `app`/`version`, connexion à la base) et Service de chaque microservice |
| `k8s/rabbitmq.yaml` | RabbitMQ en StatefulSet avec un volume persistant de 1 Gi (les queues durables survivent à un redémarrage du pod), Service AMQP (5672) et interface d'administration (15672) |
| `k8s/postgres.yaml` | PostgreSQL 17 en StatefulSet avec un volume de 1 Gi ; script d'initialisation (ConfigMap) qui crée les bases `cars` et `reservations` et un utilisateur par base |
| `k8s/mongodb.yaml` | MongoDB 8 en StatefulSet avec un volume de 1 Gi ; script d'initialisation qui crée l'utilisateur `notifications`, limité à sa base |
| `k8s/securite-istio.yaml` | mTLS obligatoire (`PeerAuthentication`) et autorisations entre services (`AuthorizationPolicy`), tout étant refusé par défaut |
| `k8s/rbac.yaml` | Comptes `observateur` et `deployeur`, leurs rôles et leurs liaisons (RBAC) |

Les autres chemins, dont `/actuator/*`, renvoient 404 à la gateway : la santé des pods reste interne au cluster.

Réplicas : depuis que leurs données sont en base, les trois services peuvent tourner à plusieurs pods (`kubectl scale deployment cars --replicas=2`). Les pods `notifications` se partagent alors la queue, et l'idempotence tient grâce à MongoDB. Avec 2 pods `cars`, la `DestinationRule` écarte 30 s un pod qui enchaîne les erreurs 5xx (*outlier detection*), sans jamais écarter les deux.

Les manifests restent à 1 réplica par défaut, pour ménager la mémoire de Minikube : avec Istio, trois services Java et trois bases, les 4,5 Go saturent si tout démarre en double (l'API Kubernetes ne répond plus : `TLS handshake timeout`). Pour la même raison :

- les mises à jour remplacent les pods un par un (`maxSurge: 0`) au lieu de faire tourner l'ancienne et la nouvelle version côte à côte ;
- une `startupProbe` laisse jusqu'à 5 minutes à chaque service et à chaque base pour démarrer. Sans elle, sur une machine chargée, la liveness tuait les pods Java avant la fin de leur démarrage, et ils redémarraient en boucle ;
- les sondes attendent 5 s la réponse (`timeoutSeconds`, 1 s par défaut) : sur une machine chargée, un pod sain mais lent ne doit pas passer pour défaillant ;
- les services Java démarrent avec `JAVA_TOOL_OPTIONS="-XX:TieredStopAtLevel=1 -XX:+UseSerialGC"` (compilation JIT simple, ramasse-miettes série). Mesuré sur `cars` : 2 à 2,6 fois moins de CPU pour démarrer (14 s → 5,4 s de CPU sur 4 cœurs), démarrage deux fois plus rapide sur un seul cœur. Le service est un peu moins optimisé ensuite, sans effet au trafic de ce projet.

Le facteur limitant mesuré sur Minikube était le CPU, pas la mémoire : `load average` de 87 pour 4 cœurs, pods Java mettant plus d'une minute à démarrer, alors que la mémoire disponible restait de 1,9 Go.

### 1. Installer Istio (une seule fois)

Télécharger `istioctl` (version 1.22 ou plus récente, pour l'API `networking.istio.io/v1`) : https://istio.io/latest/docs/setup/getting-started/#download

Docker Desktop doit disposer d'au moins 5 Go de mémoire (Settings → Resources), sinon `minikube start` refuse la valeur demandée. Avec Istio, cinq pods Java, RabbitMQ, PostgreSQL et MongoDB, les 4,5 Go de Minikube sont justes : démarrer en deux temps (étape 3) et ne passer à 2 réplicas que le temps d'une démonstration. Sur macOS, `brew install istioctl` évite le blocage Gatekeeper du binaire téléchargé.

```bash
minikube start --cpus=4 --memory=4608
istioctl install --set profile=demo -y
kubectl -n istio-system get pods   # istiod et istio-ingressgateway en Running
```

### 2. Créer les identifiants (une seule fois)

Ils sont stockés dans des Secrets Kubernetes, créés à la main pour qu'aucun mot de passe ne soit versionné dans Git. Les mots de passe sont générés au hasard ; personne n'a besoin de les connaître.

```bash
kubectl create secret generic rabbitmq-credentials --from-literal=username=location --from-literal=password="$(openssl rand -hex 16)"
```

```bash
kubectl create secret generic postgres-credentials --from-literal=admin-password="$(openssl rand -hex 16)" --from-literal=cars-password="$(openssl rand -hex 16)" --from-literal=reservations-password="$(openssl rand -hex 16)"
```

```bash
kubectl create secret generic mongodb-credentials --from-literal=root-password="$(openssl rand -hex 16)" --from-literal=notifications-password="$(openssl rand -hex 16)"
```

RabbitMQ, PostgreSQL et MongoDB n'appliquent ces identifiants qu'au premier démarrage, quand leur volume est vide. Pour en changer ensuite, par exemple pour PostgreSQL : `kubectl delete statefulset postgres`, `kubectl delete pvc data-postgres-0`, puis recréer le Secret et réappliquer (les données sont perdues).

### 3. Activer l'injection du proxy Envoy et déployer

Démarrer d'abord les bases et RabbitMQ, puis les services : tout lancer d'un coup sature Minikube.

```bash
kubectl label namespace default istio-injection=enabled
```

```bash
kubectl apply -f k8s/postgres.yaml -f k8s/mongodb.yaml -f k8s/rabbitmq.yaml
```

```bash
kubectl get pods            # attendre postgres-0, mongodb-0 et rabbitmq-0 en Running avec READY 2/2 (application + proxy)
```

```bash
kubectl apply -f k8s/
```

```bash
kubectl get pods            # attendre tous les pods en 2/2
```

Sur un cluster déjà déployé au palier 16, les mêmes commandes suffisent : chaque pod est recréé avec son compte de service et ses restrictions, et Minikube télécharge les images désignées par leur empreinte. Les bases redémarrent une à une, et les services sont indisponibles pendant ce temps.

Après un redémarrage de Minikube, tous les pods repartent en même temps. Si l'API ne répond plus (`TLS handshake timeout`), attendre une ou deux minutes ; sinon, mettre les services à zéro dès qu'elle répond, puis les relancer quand les bases sont prêtes :

```bash
kubectl scale deployment cars reservations notifications --replicas=0
```

```bash
kubectl scale deployment cars reservations notifications --replicas=1
```

RabbitMQ met environ une minute à démarrer. En attendant, `reservations` et `notifications` journalisent des erreurs de connexion puis se reconnectent seuls. `cars` et `reservations` attendent aussi PostgreSQL (Flyway retente la connexion) ; un pod peut tout de même redémarrer une fois au premier déploiement.

Démonstration de la montée en charge, puis retour à 1 réplica :

```bash
kubectl scale deployment cars reservations --replicas=2
```

```bash
kubectl scale deployment cars reservations --replicas=1
```

`kubectl apply -f k8s/` échoue sur `gateway.yaml` (`no matches for kind "Gateway"`) si Istio n'est pas installé. Si des pods tournaient déjà avant le `label`, les recréer pour qu'ils reçoivent le proxy : `kubectl rollout restart deployment/cars`.

### 4. Appeler l'API via la gateway

Le plus simple, qui marche sur tous les systèmes (laisser le terminal ouvert) :

```bash
kubectl -n istio-system port-forward svc/istio-ingressgateway 8080:80
```

Puis, dans un autre terminal :

```bash
curl localhost:8080/api/cars
curl -X POST localhost:8080/api/reservations -H 'Content-Type: application/json' \
  -d '{"carId":1,"customerName":"Alice Martin","startDate":"2027-01-10","endDate":"2027-01-13"}'
curl localhost:8080/api/cars/1                       # "available": false
curl -X POST localhost:8080/api/reservations/1/cancel
curl localhost:8080/api/notifications                # confirmation puis annulation
curl -i localhost:8080/actuator/health               # 404 : non exposé par la gateway
```

Les dates doivent être dans le futur : adapter `startDate` et `endDate` si besoin.

Variante avec `minikube tunnel` (dans un terminal séparé), qui donne une adresse externe au service `LoadBalancer` de la gateway :

```bash
kubectl -n istio-system get svc istio-ingressgateway   # colonne EXTERNAL-IP
curl <EXTERNAL-IP>/api/cars
```

Vérifier la configuration Istio du namespace : `istioctl analyze`.

### 5. Vérifier la sécurité (palier 18)

Un pod hors du mesh (namespace sans proxy Envoy) est refusé par le mTLS obligatoire : la connexion est coupée.

```bash
kubectl create namespace hors-mesh
```

```bash
kubectl -n hors-mesh run test --rm -it --restart=Never --image=curlimages/curl -- curl -sS -m 5 http://cars.default:8080/api/cars
```

Un pod dans le mesh, mais qui n'est pas un client autorisé (compte de service `default`), reçoit 403 `RBAC: access denied` :

```bash
kubectl run test --image=curlimages/curl --restart=Never --command -- sleep 3600
```

```bash
kubectl wait --for=condition=Ready pod/test --timeout=120s
```

```bash
kubectl exec test -c test -- curl -sS -m 5 http://cars:8080/api/cars
```

```bash
kubectl delete pod test
```

Les droits des comptes RBAC (réponses attendues : yes, no, yes, no, no) :

```bash
kubectl auth can-i list pods --as=system:serviceaccount:default:observateur
kubectl auth can-i get secrets --as=system:serviceaccount:default:observateur
kubectl auth can-i patch deployments --as=system:serviceaccount:default:deployeur
kubectl auth can-i create pods/exec --as=system:serviceaccount:default:deployeur
kubectl auth can-i delete statefulsets --as=system:serviceaccount:default:deployeur
```

Le conteneur `cars` tourne sans root, en lecture seule :

```bash
kubectl exec deploy/cars -c cars -- id
```

```bash
kubectl exec deploy/cars -c cars -- touch /app/test   # Read-only file system
```

Le mTLS vu par Istio (`STRICT` sur chaque port) :

```bash
istioctl x describe pod $(kubectl get pod -l app=cars -o jsonpath='{.items[0].metadata.name}')
```

### 6. Interface d'administration RabbitMQ

```bash
kubectl port-forward svc/rabbitmq 15672:15672
```

Puis http://localhost:15672. L'identifiant est `location`, et le mot de passe s'affiche avec :

```bash
kubectl get secret rabbitmq-credentials -o jsonpath='{.data.password}' | base64 -d
```

Onglets utiles : *Exchanges* → `location.events` (liaisons), *Queues* → `notifications.reservation-events` et sa `.dlq`.

### 7. Regarder dans les bases

```bash
kubectl exec postgres-0 -c postgres -- psql -U postgres -d reservations -c 'select id, customer_name, status from reservation'
kubectl exec postgres-0 -c postgres -- psql -U postgres -d reservations -c 'select id, event_type, published_at from outbox_event'
kubectl exec postgres-0 -c postgres -- psql -U postgres -d cars -c 'select id, model, available from car'
```

```bash
kubectl exec mongodb-0 -c mongodb -- sh -c 'mongosh -u admin -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin --quiet notifications --eval "db.reservation_views.find()"'
```

Manipulations de démo :

```bash
kubectl scale deployment/cars --replicas=0      # cars en panne : POST /api/reservations répond 503
kubectl scale deployment/cars --replicas=1
kubectl scale statefulset/rabbitmq --replicas=0 # RabbitMQ en panne : la réservation réussit, l'événement attend dans l'outbox
kubectl scale statefulset/rabbitmq --replicas=1 # au retour de RabbitMQ, il est publié et la notification arrive
kubectl delete pod -l app=reservations          # pods recréés : les réservations sont toujours là (PostgreSQL)
kubectl scale deployment/notifications --replicas=0   # consommateur arrêté : les événements attendent dans la queue
kubectl scale deployment/notifications --replicas=1   # au retour, il les traite
kubectl logs deploy/notifications -c notifications    # messages envoyés aux clients
kubectl set image deployment/cars cars=tt94/cars:1.1.1
kubectl rollout status deployment/cars
kubectl rollout undo deployment/cars
```

## Structure

```
.
├── README.md
├── docker-compose.yml      environnement local complet (TP 03)
├── compose/                scripts d'initialisation PostgreSQL et MongoDB pour Compose
├── pyproject.toml          configuration de Ruff (TP 01)
├── requirements-dev.txt    outils Python (Ruff)
├── .github/
│   ├── workflows/          CI : java-service.yml (réutilisable), ci-*.yml
│   └── dependabot.yml      mises à jour des références épinglées (TP 02)
├── config/checkstyle/      règles Checkstyle communes (TP 01)
├── scripts/devops.py       commandes locales : verify, supply-chain-policy, compose-test…
├── tests/integration/      tests boîte noire du graphe Compose (TP 03)
├── services/
│   ├── cars/               microservice catalogue (Spring Boot + Dockerfile), base PostgreSQL
│   ├── reservations/       microservice réservations : client REST de cars, outbox des événements, base PostgreSQL
│   └── notifications/      microservice notifications : consomme les événements, projection MongoDB
└── k8s/
    ├── cars-deployment.yaml
    ├── cars-service.yaml
    ├── reservations-deployment.yaml
    ├── reservations-service.yaml
    ├── notifications-deployment.yaml
    ├── notifications-service.yaml
    ├── rabbitmq.yaml       broker RabbitMQ (StatefulSet + volume + Service)
    ├── postgres.yaml       PostgreSQL : bases cars et reservations (StatefulSet + volume + Service)
    ├── mongodb.yaml        MongoDB : base notifications (StatefulSet + volume + Service)
    ├── gateway.yaml        Gateway, VirtualService et DestinationRule Istio
    ├── securite-istio.yaml mTLS obligatoire et autorisations entre services
    └── rbac.yaml           comptes observateur et deployeur, rôles et liaisons
```
