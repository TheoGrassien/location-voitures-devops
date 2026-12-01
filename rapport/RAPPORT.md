# Location de voitures — rapport de projet

**Cours :** intégration du cloud, DevOps et conteneurisation — EFREI, S9
**Auteur :** Théo Grassien
**Dépôt :** https://github.com/TheoGrassien/location-voitures-devops
**Remise :** 7 février

> Ce rapport est complété à chaque palier. Les sections marquées « à venir » correspondent aux paliers pas encore réalisés.

---

## 1. Le sujet

Une application de location de voitures découpée en microservices : un catalogue de voitures, puis des réservations qui s'appuient sur ce catalogue, des événements métier (réservation créée, annulée…) et une base de données.

L'objectif du projet est surtout d'intégrer les technologies du cours : microservices REST, Docker, Kubernetes, gateway et service mesh Istio, messagerie, base de données, sécurité du cluster.

## 2. Avancement

| Palier | Contenu | État |
|---|---|---|
| 10/20 | Service `cars`, image Docker publiée sur Docker Hub, Deployment et Service Kubernetes | fait |
| 12/20 | Gateway Istio : point d'entrée unique du cluster | fait, testé sur Minikube |
| 14/20 | Service `reservations` qui appelle `cars` en REST, à travers le service mesh | fait, testé sur Minikube |
| 15/20 | Service `notifications` relié par des événements RabbitMQ | fait, testé sur Minikube |
| 16/20 | Base de données | à venir |
| 18/20 | Sécurité du cluster (RBAC, mTLS…) | à venir |
| 20/20 | Déploiement dans un cloud | à venir |

## 3. Architecture actuelle

```
                    cluster Minikube
                   ┌──────────────────────────────────────────────────────────────────┐
 client  ──HTTP──▶ │ istio-ingressgateway ──/api/cars──────────▶ cars                 │
 (curl)            │ (namespace istio-system)                     ▲                   │
                   │      │                                       │ REST (GET, PATCH) │
                   │      ├──/api/reservations──▶ reservations ───┘                   │
                   │      │                            │ événements (AMQP)            │
                   │      │                            ▼                              │
                   │      │                        RabbitMQ  exchange location.events │
                   │      │                            │                              │
                   │      └──/api/notifications─▶ notifications                       │
                   │                                                                  │
                   │  chaque pod : application + proxy Envoy (2/2)                    │
                   └──────────────────────────────────────────────────────────────────┘
```

- Le client n'atteint jamais directement les services : ils sont en `ClusterIP`, seule la gateway Istio est exposée.
- Chaque pod contient deux conteneurs : l'application et le proxy Envoy injecté par Istio (d'où le `2/2` dans `kubectl get pods`).
- Deux styles de communication entre services :
  - **synchrone, en REST**, quand la réponse est nécessaire tout de suite : `reservations` doit savoir si la voiture est libre ;
  - **asynchrone, par événements**, quand il suffit d'annoncer ce qui s'est passé : `notifications` réagit à son rythme, et une panne de sa part ne bloque pas les réservations.

## 4. Palier 10 — un premier service conteneurisé et déployé

### 4.1 Le service `cars`

Microservice REST en **Java 21 / Spring Boot 4.2**. Il gère le catalogue de voitures, gardé en mémoire pour l'instant (4 voitures au démarrage).

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/cars` | Liste les voitures (`?available=true` pour filtrer) |
| `GET` | `/api/cars/{id}` | Une voiture, ou 404 |
| `POST` | `/api/cars` | Ajoute une voiture : 201, 400 si invalide, 409 si l'immatriculation existe déjà |
| `PATCH` | `/api/cars/{id}` | Change la disponibilité : `{"available": false}` |

Choix de codage :

- **Validation** des requêtes avec Bean Validation : marque, modèle et immatriculation obligatoires, prix par jour strictement positif.
- **Interface `CarRepository`** séparée de son implémentation en mémoire, pour pouvoir brancher une vraie base de données au palier 16 sans toucher au contrôleur.
- **Endpoints de santé** Actuator (`/actuator/health/readiness` et `/liveness`), utilisés par Kubernetes.
- **Arrêt propre** (`server.shutdown=graceful`) : les requêtes en cours se terminent quand Kubernetes supprime un pod.
- **Tests** MockMvc couvrant chaque endpoint et les cas d'erreur (`./mvnw test`).

### 4.2 L'image Docker

Le `Dockerfile` (`services/cars/Dockerfile`) fonctionne en deux étapes :

1. compilation du `.jar` avec le JDK et le Maven wrapper ;
2. image finale avec le seul JRE et le `.jar`, donc plus petite et sans outils de compilation.

Le conteneur tourne avec un utilisateur non root.

L'image est publiée sur Docker Hub pour deux architectures, **amd64 et arm64** (`docker buildx`) : elle tourne sur un Mac Apple Silicon comme sur un cluster cloud. Image publique : https://hub.docker.com/r/tt94/cars

L'image publique `tt94/cars` sur Docker Hub, avec le tag `1.0.0` :

![Image tt94/cars sur Docker Hub](images/p10-docker-hub.png)

### 4.3 Le déploiement Kubernetes

- **Deployment** `cars` (`k8s/cars-deployment.yaml`) :
  - 2 réplicas ;
  - ressources demandées et limitées (CPU 100m, mémoire 256 à 512 Mi) ;
  - readiness probe : Kubernetes n'envoie du trafic qu'aux pods prêts ;
  - liveness probe : Kubernetes redémarre un pod bloqué.
- **Service** `cars` (`k8s/cars-service.yaml`) : répartit les requêtes entre les pods. Il était en `NodePort` au palier 10, il est passé en `ClusterIP` au palier 12.

Limite connue : avec 2 réplicas et des données en mémoire, chaque pod a sa propre liste de voitures. Une voiture ajoutée via un pod n'apparaît donc pas forcément à la requête suivante. La base de données du palier 16 corrigera ce point.

## 5. Palier 12 — la gateway Istio

### 5.1 Pourquoi Istio plutôt qu'un Ingress NGINX

Un Ingress NGINX aurait suffi pour ce palier. Istio a été choisi parce que le service mesh servira aussi aux paliers suivants :

- routage entre `cars` et `reservations` (palier 14) ;
- chiffrement mTLS entre services (palier 18) ;
- observabilité avec Kiali et Grafana.

### 5.2 Configuration (`k8s/gateway.yaml`)

| Objet Istio | Rôle |
|---|---|
| `Gateway` `location-gateway` | Le pod `istio-ingressgateway` écoute en HTTP sur le port 80, pour tous les noms d'hôte |
| `VirtualService` `location` | Aiguille `/api/cars` vers le Service `cars:8080`. Délai maximal de 10 s, jusqu'à 3 nouvelles tentatives en cas d'échec de connexion |
| `DestinationRule` `cars` | Envoie chaque requête au pod le moins chargé (`LEAST_REQUEST`) et écarte 30 s un pod qui renvoie 3 erreurs 5xx d'affilée. L'éjection a été retirée au palier 14 (voir 6.3) |

Les chemins non déclarés, dont `/actuator/*`, reçoivent un 404 de la gateway : la santé des pods reste interne au cluster.

Autres changements :

- le Service `cars` passe en `ClusterIP`, avec un port nommé `http` pour qu'Istio reconnaisse le protocole ;
- les pods reçoivent le label `version: v1`, attendu par Istio.

### 5.3 Résultat

Les trois objets Istio créés dans le cluster :

![Objets Istio dans le cluster](images/p12-objets-istio.png)

Les deux pods `cars` en `2/2 Running` : dans chaque pod, l'application et le proxy Envoy injecté par Istio.

![Pods cars avec le proxy Envoy](images/p12-pods.png)

Appel de l'API via la gateway, après `kubectl -n istio-system port-forward svc/istio-ingressgateway 8080:80`. La liste des voitures est renvoyée. `/actuator/health` donne un 404, et l'en-tête `server: istio-envoy` montre que la réponse vient bien de la gateway :

![Appels via la gateway Istio](images/p12-curl-gateway.png)

## 6. Palier 14 — un deuxième service qui appelle le premier en REST

### 6.1 Le service `reservations`

Même socle que `cars` (Java 21, Spring Boot 4.2, Dockerfile identique, données en mémoire). Il gère les réservations et s'appuie sur `cars` pour savoir si une voiture existe, si elle est libre et combien elle coûte.

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/reservations` | Liste les réservations |
| `GET` | `/api/reservations/{id}` | Une réservation, ou 404 |
| `POST` | `/api/reservations` | Réserve une voiture |
| `POST` | `/api/reservations/{id}/cancel` | Annule la réservation, qui est conservée avec le statut `CANCELLED` |

Déroulé d'une réservation :

```
client ─POST /api/reservations─▶ reservations ─GET /api/cars/1───▶ cars   existe ? libre ? prix ?
                                              ─PATCH /api/cars/1─▶ cars   {"available": false}
                                 enregistre la réservation (CONFIRMED), prix = prix/jour × jours
       ◀── 201 Created ─────────
```

L'annulation fait l'inverse : `PATCH {"available": true}` sur `cars`, puis statut `CANCELLED`.

### 6.2 Choix de codage

- **Client REST isolé** : seule la classe `CarsClient` connaît l'API de `cars`, avec le `RestClient` de Spring. `reservations` garde sa propre copie du format d'une voiture (`Car`) : les deux services ne partagent pas de code et peuvent évoluer séparément.
- **Adresse de `cars` configurable** : variable `CARS_URL`. Elle vaut `http://cars:8080` dans Kubernetes, où le DNS du cluster résout le nom du Service, et `http://localhost:8080` en local.
- **Délais courts** : 2 s pour se connecter, 5 s pour une réponse. Si `cars` est en panne, la réservation échoue tout de suite en 503 au lieu de bloquer, et rien n'est enregistré.
- **Codes HTTP précis** :
  - 400 : requête invalide (champ manquant, date passée, fin avant le début) ;
  - 422 : voiture inconnue ;
  - 409 : voiture déjà louée, ou réservation déjà annulée ;
  - 503 : `cars` injoignable.

  Les erreurs suivent le format standard *Problem Details* (RFC 9457), avec un message lisible dans le champ `detail`.
- **Tests** (13 au total) :
  - tests de l'API, avec `cars` simulé (mock) : réservation, voiture déjà louée ou inconnue, dates invalides, panne de `cars`, annulation ;
  - tests du client REST face à un faux serveur `cars` (`MockRestServiceServer`), qui vérifient les requêtes envoyées.

### 6.3 Kubernetes et service mesh

- `k8s/reservations-deployment.yaml` et `k8s/reservations-service.yaml` reprennent le modèle de `cars`. La variable `CARS_URL=http://cars:8080` est passée au conteneur.
- **Gateway** : le `VirtualService` `location` route maintenant aussi `/api/reservations` vers `reservations`. Pour cette route, la gateway ne rejoue une requête que si elle n'a pas atteint l'application (échec de connexion). Rejouer un `POST` déjà traité créerait une réservation en double.
- **Appels internes** : un second `VirtualService`, `cars-internal`, sans gateway, s'applique aux proxys Envoy des pods. Il fixe un délai de 4 s aux appels vers `cars` et rejoue jusqu'à 3 fois une requête en échec. C'est sans risque : `GET` et `PATCH {"available": false}` donnent le même résultat s'ils sont rejoués.
- **1 réplica par service** au lieu de 2. Avec des données en mémoire, chaque pod `cars` a sa propre liste : `reservations` pourrait lire une voiture libre sur un pod puis la marquer louée sur l'autre. Retour à 2 réplicas avec la base de données (palier 16).
- **Éjection des pods en erreur retirée** de la `DestinationRule`. Avec un seul pod, Istio éjecterait l'unique pod et couperait le service pendant 30 s. Elle reviendra au palier 16, avec les 2 réplicas.

### 6.4 Résultat

L'image `tt94/reservations` publiée sur Docker Hub :

![Image tt94/reservations sur Docker Hub](images/p14-docker-hub.png)

Les deux services en `2/2 Running`, chacun avec son proxy Envoy :

![Pods cars et reservations](images/p14-pods.png)

Une réservation via la gateway : 3 jours × 39,90 € = 119,70 €. Juste après, `cars` indique que la Clio n'est plus disponible : `reservations` l'a bien marquée louée par un appel REST.

![Réservation et effet sur cars](images/p14-reservation.png)

Une deuxième réservation de la même voiture est refusée (409). L'en-tête `content-type: application/problem+json` montre le format Problem Details, et `server: istio-envoy` montre que la réponse est passée par la gateway :

![Voiture déjà louée](images/p14-deja-louee.png)

Le service `cars` est arrêté (`replicas=0`). La réservation échoue proprement en 503, en moins de 300 ms, sans rester bloquée ni rien enregistrer :

![cars en panne](images/p14-cars-en-panne.png)

## 7. Palier 15 — un troisième service relié par des événements

### 7.1 Choix du broker : RabbitMQ

Le sujet proposait trois options :
- une liste Redis, simple mais limitée ;
- RabbitMQ, relativement simple et peu limité ;
- Kafka, plus complexe.

Le support de cours *Event-Driven Architecture* fait de RabbitMQ le broker principal ; les listes Redis n'y servent que de point de comparaison minimal. RabbitMQ a donc été retenu. Il apporte ce qu'une liste Redis n'a pas :
- le routage par exchange ;
- une queue par consommateur ;
- les acquittements et la dead-letter queue.

### 7.2 Les événements qui circulent

| Événement | Producteur | Publié quand | Consommateur | Effet |
|---|---|---|---|---|
| `reservation.created` | `reservations` | une réservation est confirmée | `notifications` | message de confirmation au client |
| `reservation.cancelled` | `reservations` | une réservation est annulée | `notifications` | message d'annulation au client |

Chaque événement suit un **contrat versionné**, en JSON :
- une enveloppe commune : `eventId` (identifiant unique), `eventType`, `eventVersion` (1), `occurredAt` ;
- `data` : la photo de la réservation au moment du changement.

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

Le producteur et le consommateur ont chacun leur copie de ce format : ils ne partagent pas de code. La version permet de faire évoluer le contrat sans casser un consommateur resté sur l'ancienne.

### 7.3 Topologie RabbitMQ

```
reservations ──publie──▶ location.events (topic)
                              │ clé de routage reservation.*
                              ▼
                  notifications.reservation-events ──▶ notifications
                              │ échec définitif
                              ▼
          location.events.dlx (direct) ──▶ notifications.reservation-events.dlq
```

- `reservations` ne déclare que l'exchange où il publie. `notifications` déclare sa propre queue et la lie à l'exchange. Un futur consommateur, par exemple des statistiques, ajoutera sa queue sans modifier `reservations`.
- La clé de routage est le type de l'événement. `notifications` s'abonne à `reservation.*`.

### 7.4 Garanties de livraison

| Mécanisme | Où | Ce qu'il garantit |
|---|---|---|
| Exchange et queues durables, messages persistants | RabbitMQ | les messages survivent à un redémarrage du broker (volume persistant dans Kubernetes) |
| Confirmation de publication (*publisher confirm*) | `reservations` | la publication n'est considérée comme faite qu'une fois le message pris en charge par RabbitMQ |
| Messages non routés signalés (`mandatory`) | `reservations` | un événement qu'aucune queue ne reçoit est journalisé, pas perdu en silence |
| Une queue durable par consommateur | `notifications` | consommateur arrêté : les événements l'attendent, rien n'est perdu |
| Acquittement après traitement, prefetch de 10 | `notifications` | un message n'est retiré de la queue qu'une fois traité ; au plus 10 en cours |
| 3 nouvelles tentatives (1 s, 2 s, 4 s) puis dead-letter queue | `notifications` | une erreur passagère est rattrapée ; un message impossible à traiter est mis de côté pour analyse au lieu d'être rejoué sans fin |
| Rejet immédiat (`AmqpRejectAndDontRequeueException`) | `notifications` | un message illisible ou d'une version inconnue part directement en dead-letter queue : le rejouer ne servirait à rien |
| Consommateur idempotent | `notifications` | RabbitMQ livre « au moins une fois » ; un doublon est reconnu à son `eventId` et ignoré |

**Limite connue : la double écriture.** `reservations` enregistre la réservation, puis publie l'événement. Si RabbitMQ est en panne entre les deux, la réservation est faite mais l'événement est perdu. L'erreur est journalisée, et le client reçoit quand même sa réservation, ce qui est le bon choix métier. Le pattern *outbox* corrigera ce point avec la base de données (palier 16) : l'événement sera enregistré dans la même transaction que la réservation, puis publié ensuite.

### 7.5 Le service `notifications`

- **Consommation** : un `@RabbitListener` reçoit les événements et `NotificationService` les transforme en message pour le client, par exemple : « Bonjour Bob Durand, votre réservation n°2 est confirmée : Peugeot 308 (BB-456-BB) du 01/02/2027 au 03/02/2027 (2 jours), 99,80 €. »
- **Envoi simulé** : le message est journalisé et consultable via `GET /api/notifications`, exposé par la gateway.

### 7.6 Tests

- `reservations` (15 tests) :
  - l'API publie `reservation.created` et `reservation.cancelled` aux bons moments, et ne publie rien en cas d'échec ;
  - le contenu publié est vérifié ;
  - une panne de RabbitMQ ne fait pas échouer la réservation.
- `notifications` (9 tests) :
  - le texte des messages ;
  - un doublon est ignoré ;
  - un type ou une version inconnus sont rejetés.
  - Trois tests d'intégration tournent contre un vrai RabbitMQ et sont ignorés si aucun broker n'est disponible :
    - un événement envoyé deux fois ne produit qu'une notification ;
    - un message illisible arrive en dead-letter queue ;
    - une version inconnue y arrive aussi.
- **Essai de bout en bout** hors Kubernetes, avec les trois services et un vrai RabbitMQ :
  - réservation puis annulation : les deux notifications arrivent ;
  - `notifications` arrêté : l'événement reste dans la queue (1 message), puis il est traité au redémarrage ;
  - RabbitMQ arrêté : la réservation réussit et l'événement perdu est journalisé.

### 7.7 Kubernetes

- `k8s/rabbitmq.yaml` : RabbitMQ 4.1 avec son interface d'administration. C'est un **StatefulSet** avec un **volume persistant** de 1 Gi : le nom du nœud RabbitMQ reste stable et les queues durables survivent au redémarrage du pod. Les ports internes d'Erlang (4369, 25672) sont exclus du proxy Envoy.
- **Identifiants dans un Secret Kubernetes** (`rabbitmq-credentials`), créé à la main avec un mot de passe aléatoire : aucun mot de passe n'est versionné dans Git. Les trois pods concernés (`rabbitmq`, `reservations`, `notifications`) les lisent depuis ce Secret.
- `k8s/notifications-*.yaml` : Deployment et Service, avec 1 réplica tant que les notifications sont en mémoire.
- La gateway expose `/api/notifications`. Les messages AMQP passent d'un proxy Envoy à l'autre sans passer par la gateway.
- `reservations` passe en version **1.1.0**. Changer de tag force Kubernetes à télécharger la nouvelle image au lieu de réutiliser l'ancienne, déjà présente dans Minikube.

### 7.8 Résultat

Les quatre pods en `2/2 Running`, RabbitMQ compris, chacun avec son proxy Envoy :

![Pods du palier 15](images/p15-pods.png)

Une réservation puis son annulation via la gateway. `notifications` n'a reçu aucun appel direct : il a appris les deux changements par les événements `reservation.created` et `reservation.cancelled`, et a produit un message pour chacun :

![Réservation, annulation et notifications](images/p15-reservation-notifications.png)

L'exchange `location.events` dans l'interface RabbitMQ : type `topic`, durable. Il est lié à la queue `notifications.reservation-events` par la clé `reservation.*`, déclarée au démarrage de `notifications` :

![Liaison de l'exchange vers la queue](images/p15-liaison-exchange.png)

`notifications` est arrêté (`kubectl scale deployment/notifications --replicas=0`), et une réservation est faite. Elle réussit normalement : `reservations` ne dépend pas de `notifications`.

![Réservation avec le consommateur arrêté](images/p15-reservation-consommateur-arrete.png)

L'événement n'est pas perdu : il attend dans la queue durable (1 message *Ready*). La queue porte les marques `D` (durable), `DLX` et `DLK` (dead-letter exchange et clé), et sa dead-letter queue `.dlq` est vide :

![Message en attente dans la queue](images/p15-queue-en-attente.png)

`notifications` est redémarré (`replicas=1`). Il consomme le message en attente et la queue revient à 0 :

![Queue vidée au retour du consommateur](images/p15-queue-videe.png)

La confirmation envoyée à Bob Durand : la réservation faite pendant l'arrêt de `notifications` a bien été notifiée à son retour, sans aucune perte. C'est la seule notification affichée, car celles d'avant étaient gardées en mémoire dans l'ancien pod :

![Notification traitée au redémarrage](images/p15-notification-apres-redemarrage.png)

Un message invalide (`{ceci n'est pas du JSON`) est publié à la main dans `location.events` avec la clé `reservation.created`, depuis l'interface RabbitMQ. `notifications` ne peut pas le lire et le rejette. RabbitMQ le reroute alors vers la dead-letter queue, au lieu de le perdre ou de le rejouer sans fin. L'en-tête `x-death` garde la trace de l'incident : queue d'origine, clé de routage et raison (`rejected`). Le message reste disponible pour analyse :

![Message rejeté dans la dead-letter queue](images/p15-dead-letter.png)

## 8. Tester le projet

Prérequis :

- Docker Desktop avec au moins 5 Go de mémoire ;
- Minikube ;
- `kubectl` ;
- `istioctl` 1.22 ou plus récent (`brew install istioctl` sur macOS).

```bash
minikube start --cpus=4 --memory=4608
istioctl install --set profile=demo -y
kubectl create secret generic rabbitmq-credentials --from-literal=username=location --from-literal=password="$(openssl rand -hex 16)"
kubectl label namespace default istio-injection=enabled
kubectl apply -f k8s/
kubectl get pods        # attendre tous les pods en READY 2/2 (RabbitMQ : environ une minute)
kubectl -n istio-system port-forward svc/istio-ingressgateway 8080:80
```

Dans un autre terminal :

```bash
curl localhost:8080/api/cars
curl -X POST localhost:8080/api/cars -H 'Content-Type: application/json' \
  -d '{"brand":"Fiat","model":"500","licensePlate":"EE-345-EE","pricePerDay":35}'
curl -X PATCH localhost:8080/api/cars/1 -H 'Content-Type: application/json' -d '{"available":false}'
curl -X POST localhost:8080/api/reservations -H 'Content-Type: application/json' \
  -d '{"carId":2,"customerName":"Alice Martin","startDate":"2027-01-10","endDate":"2027-01-13"}'
curl localhost:8080/api/reservations
curl localhost:8080/api/cars/2                        # "available": false
curl -X POST localhost:8080/api/reservations/1/cancel # la voiture 2 redevient disponible
curl localhost:8080/api/notifications                 # confirmation puis annulation, reçues par événements
curl -i localhost:8080/actuator/health                # 404 : non exposé
```

Les dates de réservation doivent être dans le futur.

## 9. Difficultés rencontrées

- **Construction de l'image amd64 sur Mac arm64.** Maven échouait sous émulation. Correction : l'étape de compilation tourne sur l'architecture de la machine (`FROM --platform=$BUILDPLATFORM`), puisque le `.jar` ne dépend pas de l'architecture.
- **Mémoire limitée (Mac 8 Go).** Docker Desktop ne laissait que 3,9 Go à Minikube, trop peu pour Istio et deux pods Java. Correction : 5 Go pour Docker Desktop et 4,5 Go pour Minikube.
- **`istioctl` bloqué par macOS.** Gatekeeper bloque le binaire téléchargé depuis le navigateur, qui n'est pas notarisé par Apple. Solution : installer via Homebrew, ou vérifier l'empreinte SHA-256 de l'archive puis retirer l'attribut de quarantaine (`xattr -d com.apple.quarantine`).
- **« no healthy upstream » juste après le déploiement.** La gateway répondait avant que les pods Spring Boot soient prêts. Il suffit d'attendre `READY 2/2` : la readiness probe empêche Kubernetes d'envoyer du trafic trop tôt.
- **Données en mémoire et plusieurs réplicas.** Avec 2 pods `cars`, une voiture pouvait être lue libre sur un pod et marquée louée sur l'autre. Solution : 1 réplica par service jusqu'à la base de données du palier 16.
- **Nouvelles tentatives et requêtes non idempotentes.** Rejouer automatiquement un `POST /api/reservations` après une coupure peut créer un doublon. Solution : la gateway ne rejoue que les échecs de connexion, et seuls les appels idempotents vers `cars` sont rejoués largement.
- **Nom du starter RabbitMQ dans Spring Boot 4.2.** `spring-boot-starter-amqp` y désigne désormais un client générique AMQP 1.0, sans `RabbitTemplate` ni `@RabbitListener`. Le bon starter est `spring-boot-starter-rabbitmq` ; l'erreur a été repérée en inspectant les dépendances avant d'écrire le code.
- **Double écriture base / broker.** Publier un événement après avoir enregistré la réservation laisse une fenêtre où l'un réussit et l'autre échoue. Ce choix est assumé pour l'instant (réservation conservée, événement perdu mais journalisé), en attendant le pattern outbox du palier 16.
- **Éjection Istio avec un seul pod.** Avec la détection de pods en erreur, un pod `reservations` qui répond 503 pendant une panne de `cars` aurait été éjecté, et serait resté coupé 30 s après le retour de `cars`. Solution : éjection retirée tant qu'il n'y a qu'un réplica.

## 10. Profil Google Skills Boost

> 📷 *Captures à ajouter : le profil Google Skills Boost avec les labs réalisés.*
