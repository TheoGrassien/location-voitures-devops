# Location de voitures — projet DevOps / Cloud

Projet du cours d'intégration du cloud, DevOps et conteneurisation (EFREI, S9).
Sujet : une application de location de voitures avec réservations, découpée en microservices.

Remise le 7 février sur Moodle : code sur GitHub et mini rapport (explications, captures d'écran du fonctionnement, captures du profil Google Skills Boost).

| Palier | Contenu | État |
|---|---|---|
| 10/20 | Service `cars` (catalogue), image Docker, Docker Hub, Deployment + Service Kubernetes | fait |
| 12/20 | Gateway Istio : point d'entrée unique, routage `/api/cars` vers `cars` | fait, testé sur Minikube |
| 14/20 | Service `reservations`, qui appelle `cars` en REST à travers le service mesh | fait, testé sur Minikube |
| 15/20 | Service `notifications`, relié à `reservations` par des événements RabbitMQ (`reservation.created`, `reservation.cancelled`) | code et tests faits (avec un vrai RabbitMQ), à valider sur Minikube |
| 16/20 | Base de données (MySQL ou PostgreSQL), et/ou accès à un système de fichiers | à faire |
| 18/20 | Sécurité du cluster : RBAC Kubernetes, mTLS via le service mesh, sécurité du registre d'images | à faire |
| 20/20 | Déploiement dans un cloud et/ou cluster sécurisé | à faire |
| Rendu | Mini rapport avec captures d'écran ([`rapport/RAPPORT.md`](rapport/RAPPORT.md)) | en cours, complété à chaque palier |

## Architecture

```
client ─▶ istio-ingressgateway ─┬─ /api/cars ───────────▶ cars
          (istio-system)        ├─ /api/reservations ───▶ reservations ──REST──▶ cars
                                │                              │
                                │                   événements │ AMQP
                                │                              ▼
                                │                          RabbitMQ  (exchange location.events)
                                │                              │
                                └─ /api/notifications ──▶ notifications
```

Trois microservices en Java 21 / Spring Boot 4, données en mémoire pour l'instant, et un broker RabbitMQ. Chaque pod contient l'application et un proxy Envoy injecté par Istio.

- **Synchrone (REST)** : `reservations` a besoin d'une réponse de `cars` (la voiture est-elle libre ?) avant de répondre au client.
- **Asynchrone (événements)** : `reservations` annonce ce qui s'est passé sans attendre personne ; `notifications` réagit quand il peut. Si `notifications` est arrêté, les réservations continuent de fonctionner et les événements l'attendent dans sa queue.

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

Création d'une réservation :

1. `GET /api/cars/{id}` sur `cars` : la voiture existe-t-elle, est-elle disponible, quel est son prix ?
2. Calcul du prix total : prix par jour × nombre de jours (date de fin exclue).
3. `PATCH /api/cars/{id}` sur `cars` : la voiture passe à `available: false`.
4. Enregistrement de la réservation (`CONFIRMED`), réponse 201.

| Cas | Réponse |
|---|---|
| Champ manquant, date de début passée, fin pas après le début | 400 |
| Voiture inconnue de `cars` | 422 |
| Voiture déjà louée | 409 |
| `cars` injoignable ou trop lent (2 s pour se connecter, 5 s pour répondre) | 503, rien n'est enregistré |

Les erreurs sont au format standard *Problem Details* (RFC 9457) : le message est dans le champ `detail`.

```bash
curl -X POST localhost:8080/api/reservations -H 'Content-Type: application/json' \
  -d '{"carId":1,"customerName":"Alice Martin","startDate":"2027-01-10","endDate":"2027-01-13"}'
```

Limite connue : la disponibilité d'une voiture est un simple booléen. Une voiture réservée est indisponible jusqu'à l'annulation, quelles que soient les dates.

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
- **Messages persistants et confirmations de publication** (*publisher confirms*) : `reservations` attend que RabbitMQ ait pris chaque message en charge.
- **Acquittement après traitement** et **prefetch borné** (10 messages en cours au plus).
- **Nouvelles tentatives** : 3, espacées de 1, 2 puis 4 s. Ensuite, le message part dans la **dead-letter queue** (`.dlq`) au lieu d'être perdu ou rejoué sans fin. Un message illisible ou d'une version inconnue y part directement.
- **Consommateur idempotent** : RabbitMQ livre « au moins une fois », donc un événement peut arriver deux fois. `notifications` reconnaît le doublon à son `eventId` et l'ignore.
- **Limite connue (double écriture)** : si RabbitMQ est en panne, la réservation réussit quand même, mais l'événement est perdu (erreur dans les logs de `reservations`). Le pattern *outbox*, qui enregistre l'événement dans la même transaction que la réservation, la corrigera avec la base de données.

## Le service `notifications`

Consomme les événements de réservation et envoie un message au client. L'envoi (e-mail, SMS…) est simulé : le message est écrit dans les logs et consultable via l'API.

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/notifications` | Notifications envoyées, la plus récente en premier |

Santé des trois services (utilisée par les probes Kubernetes) : `/actuator/health/readiness` et `/actuator/health/liveness`.

## Lancer en local, sans Docker

Un RabbitMQ local (identifiants par défaut `guest`/`guest`, interface sur http://localhost:15672) :

```bash
docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:4.1-management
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

Tests de chaque service : `./mvnw test`. Ceux de `notifications` qui ont besoin d'un vrai RabbitMQ (`RabbitMqIntegrationTests`) sont ignorés si aucun broker ne tourne sur `localhost:5672`.

## Images Docker

Même Dockerfile en deux étapes pour les trois services (compilation avec le JDK, exécution avec le seul JRE, utilisateur non root).

```bash
docker build -t cars:1.0.0 services/cars
docker run -p 4000:8080 cars:1.0.0
curl localhost:4000/api/cars
```

Publication sur Docker Hub (images amd64 et arm64, pour tourner aussi sur un cluster cloud) :

```bash
docker login
docker buildx create --name multiarch --driver docker-container   # une seule fois
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/cars:1.0.0 --push services/cars
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/reservations:1.1.0 --push services/reservations
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/notifications:1.0.0 --push services/notifications
```

`reservations` est en 1.1.0 depuis le palier 15 (publication des événements). Changer de tag oblige Kubernetes à télécharger la nouvelle image au lieu de réutiliser l'ancienne, déjà présente dans Minikube.

Images publiques : `https://hub.docker.com/r/tt94/cars`, `https://hub.docker.com/r/tt94/reservations`, `https://hub.docker.com/r/tt94/notifications`

## Déploiement dans Minikube, derrière la gateway Istio

Les services ne sont pas exposés directement (Services `ClusterIP`) : tout le trafic externe entre par la gateway Istio.

| Fichier | Rôle |
|---|---|
| `k8s/gateway.yaml` | `Gateway` (HTTP, port 80 de l'ingress gateway) ; `VirtualService` `location` : `/api/cars` → `cars`, `/api/reservations` → `reservations`, `/api/notifications` → `notifications` ; `VirtualService` `cars-internal` : délai et nouvelles tentatives des appels `reservations → cars` dans le mesh ; `DestinationRule` `cars` |
| `k8s/cars-*.yaml`, `k8s/reservations-*.yaml`, `k8s/notifications-*.yaml` | Deployment (1 réplica, probes, ressources, labels `app`/`version`) et Service de chaque microservice |
| `k8s/rabbitmq.yaml` | RabbitMQ en StatefulSet avec un volume persistant de 1 Gi (les queues durables survivent à un redémarrage du pod), Service AMQP (5672) et interface d'administration (15672) |

Les autres chemins, dont `/actuator/*`, renvoient 404 à la gateway : la santé des pods reste interne au cluster.

1 seul réplica par service tant que les données sont en mémoire : avec 2 pods `cars`, `reservations` pourrait lire une voiture sur un pod puis la marquer louée sur l'autre. Même chose pour `notifications`, dont les pods se partageraient les messages de la queue. Retour à 2 réplicas avec la base de données (palier 16).

### 1. Installer Istio (une seule fois)

Télécharger `istioctl` (version 1.22 ou plus récente, pour l'API `networking.istio.io/v1`) : https://istio.io/latest/docs/setup/getting-started/#download

Docker Desktop doit disposer d'au moins 5 Go de mémoire (Settings → Resources), sinon `minikube start` refuse la valeur demandée. Avec Istio, trois services Java et RabbitMQ, les 4,5 Go de Minikube sont tout juste suffisants : si des pods restent en `Pending`, voir `kubectl describe pod <nom>`. Sur macOS, `brew install istioctl` évite le blocage Gatekeeper du binaire téléchargé.

```bash
minikube start --cpus=4 --memory=4608
istioctl install --set profile=demo -y
kubectl -n istio-system get pods   # istiod et istio-ingressgateway en Running
```

### 2. Créer les identifiants RabbitMQ (une seule fois)

Ils sont stockés dans un Secret Kubernetes, créé à la main pour qu'aucun mot de passe ne soit versionné dans Git :

```bash
kubectl create secret generic rabbitmq-credentials --from-literal=username=location --from-literal=password="$(openssl rand -hex 16)"
```

RabbitMQ n'applique ces identifiants qu'au premier démarrage, quand son volume est vide. Pour en changer ensuite : `kubectl delete statefulset rabbitmq`, `kubectl delete pvc data-rabbitmq-0`, puis recréer le Secret et réappliquer.

### 3. Activer l'injection du proxy Envoy et déployer

```bash
kubectl label namespace default istio-injection=enabled
kubectl apply -f k8s/
kubectl get pods            # attendre tous les pods en Running avec READY 2/2 (application + proxy)
```

RabbitMQ met environ une minute à démarrer. En attendant, `reservations` et `notifications` journalisent des erreurs de connexion puis se reconnectent seuls.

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

### 5. Interface d'administration RabbitMQ

```bash
kubectl port-forward svc/rabbitmq 15672:15672
```

Puis http://localhost:15672. L'identifiant est `location`, et le mot de passe s'affiche avec :

```bash
kubectl get secret rabbitmq-credentials -o jsonpath='{.data.password}' | base64 -d
```

Onglets utiles : *Exchanges* → `location.events` (liaisons), *Queues* → `notifications.reservation-events` et sa `.dlq`.

Manipulations de démo :

```bash
kubectl scale deployment/cars --replicas=0      # cars en panne : POST /api/reservations répond 503
kubectl scale deployment/cars --replicas=1
kubectl scale deployment/notifications --replicas=0   # consommateur arrêté : les événements attendent dans la queue
kubectl scale deployment/notifications --replicas=1   # au retour, il les traite
kubectl logs deploy/notifications -c notifications    # messages envoyés aux clients
kubectl set image deployment/cars cars=tt94/cars:1.0.1
kubectl rollout status deployment/cars
kubectl rollout undo deployment/cars
```

## Structure

```
.
├── README.md
├── rapport/                rapport de rendu (RAPPORT.md) et captures d'écran
├── services/
│   ├── cars/               microservice catalogue (Spring Boot + Dockerfile)
│   ├── reservations/       microservice réservations : client REST de cars, publie les événements
│   └── notifications/      microservice notifications : consomme les événements
└── k8s/
    ├── cars-deployment.yaml
    ├── cars-service.yaml
    ├── reservations-deployment.yaml
    ├── reservations-service.yaml
    ├── notifications-deployment.yaml
    ├── notifications-service.yaml
    ├── rabbitmq.yaml       broker RabbitMQ (StatefulSet + volume + Service)
    └── gateway.yaml        Gateway, VirtualService et DestinationRule Istio
```
