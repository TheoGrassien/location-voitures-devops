# Location de voitures — projet DevOps / Cloud

Projet du cours d'intégration du cloud, DevOps et conteneurisation (EFREI, S9).
Sujet : une application de location de voitures avec réservations, découpée en microservices.

Remise le 7 février sur Moodle : code sur GitHub et mini rapport (explications, captures d'écran du fonctionnement, captures du profil Google Skills Boost).

| Palier | Contenu | État |
|---|---|---|
| 10/20 | Service `cars` (catalogue), image Docker, Docker Hub, Deployment + Service Kubernetes | fait |
| 12/20 | Gateway Istio : point d'entrée unique, routage `/api/cars` vers `cars` | fait, testé sur Minikube |
| 14/20 | Service `reservations`, qui appelle `cars` en REST à travers le service mesh | code et tests faits, à valider sur Minikube |
| 15/20 | Troisième service relié par des événements (réservation créée, annulée…) via Redis, RabbitMQ ou Kafka | à faire |
| 16/20 | Base de données (MySQL ou PostgreSQL), et/ou accès à un système de fichiers | à faire |
| 18/20 | Sécurité du cluster : RBAC Kubernetes, mTLS via le service mesh, sécurité du registre d'images | à faire |
| 20/20 | Déploiement dans un cloud et/ou cluster sécurisé | à faire |
| Rendu | Mini rapport avec captures d'écran ([`rapport/RAPPORT.md`](rapport/RAPPORT.md)) | en cours, complété à chaque palier |

## Architecture

```
client ─▶ istio-ingressgateway ─┬─ /api/cars ──────────▶ cars
          (istio-system)        └─ /api/reservations ──▶ reservations ──REST──▶ cars
```

Deux microservices REST en Java 21 / Spring Boot 4, données en mémoire pour l'instant. Chaque pod contient l'application et un proxy Envoy injecté par Istio ; l'appel `reservations → cars` passe par ces proxys, qui appliquent délais et nouvelles tentatives.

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

Santé des deux services (utilisée par les probes Kubernetes) : `/actuator/health/readiness` et `/actuator/health/liveness`.

## Lancer en local, sans Docker

Dans deux terminaux :

```bash
cd services/cars
./mvnw spring-boot:run
```

```bash
cd services/reservations
SERVER_PORT=8081 CARS_URL=http://localhost:8080 ./mvnw spring-boot:run
```

Puis `curl localhost:8081/api/reservations`. Tests de chaque service : `./mvnw test`.

## Images Docker

Même Dockerfile en deux étapes pour les deux services (compilation avec le JDK, exécution avec le seul JRE, utilisateur non root).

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
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/reservations:1.0.0 --push services/reservations
```

Images publiques : `https://hub.docker.com/r/tt94/cars` et `https://hub.docker.com/r/tt94/reservations`

## Déploiement dans Minikube, derrière la gateway Istio

Les services ne sont pas exposés directement (Services `ClusterIP`) : tout le trafic externe entre par la gateway Istio.

| Fichier | Rôle |
|---|---|
| `k8s/gateway.yaml` | `Gateway` (HTTP, port 80 de l'ingress gateway) ; `VirtualService` `location` : `/api/cars` → `cars`, `/api/reservations` → `reservations` ; `VirtualService` `cars-internal` : délai et nouvelles tentatives des appels `reservations → cars` dans le mesh ; `DestinationRule` `cars` |
| `k8s/cars-*.yaml`, `k8s/reservations-*.yaml` | Deployment (1 réplica, probes, ressources, labels `app`/`version`) et Service de chaque microservice |

Les autres chemins, dont `/actuator/*`, renvoient 404 à la gateway : la santé des pods reste interne au cluster.

1 seul réplica par service tant que les données sont en mémoire : avec 2 pods `cars`, `reservations` pourrait lire une voiture sur un pod puis la marquer louée sur l'autre. Retour à 2 réplicas avec la base de données (palier 16).

### 1. Installer Istio (une seule fois)

Télécharger `istioctl` (version 1.22 ou plus récente, pour l'API `networking.istio.io/v1`) : https://istio.io/latest/docs/setup/getting-started/#download

Docker Desktop doit disposer d'au moins 5 Go de mémoire (Settings → Resources), sinon `minikube start` refuse la valeur demandée. Sur macOS, `brew install istioctl` évite le blocage Gatekeeper du binaire téléchargé.

```bash
minikube start --cpus=4 --memory=4608
istioctl install --set profile=demo -y
kubectl -n istio-system get pods   # istiod et istio-ingressgateway en Running
```

### 2. Activer l'injection du proxy Envoy et déployer

```bash
kubectl label namespace default istio-injection=enabled
kubectl apply -f k8s/
kubectl get pods            # attendre cars et reservations en Running avec READY 2/2 (application + proxy)
```

`kubectl apply -f k8s/` échoue sur `gateway.yaml` (`no matches for kind "Gateway"`) si Istio n'est pas installé. Si des pods tournaient déjà avant le `label`, les recréer pour qu'ils reçoivent le proxy : `kubectl rollout restart deployment/cars`.

### 3. Appeler l'API via la gateway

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
curl -i localhost:8080/actuator/health               # 404 : non exposé par la gateway
```

Les dates doivent être dans le futur : adapter `startDate` et `endDate` si besoin.

Variante avec `minikube tunnel` (dans un terminal séparé), qui donne une adresse externe au service `LoadBalancer` de la gateway :

```bash
kubectl -n istio-system get svc istio-ingressgateway   # colonne EXTERNAL-IP
curl <EXTERNAL-IP>/api/cars
```

Vérifier la configuration Istio du namespace : `istioctl analyze`.

Manipulations de démo :

```bash
kubectl scale deployment/cars --replicas=0      # cars en panne : POST /api/reservations répond 503
kubectl scale deployment/cars --replicas=1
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
│   └── reservations/       microservice réservations, client REST de cars
└── k8s/
    ├── cars-deployment.yaml
    ├── cars-service.yaml
    ├── reservations-deployment.yaml
    ├── reservations-service.yaml
    └── gateway.yaml        Gateway, VirtualService et DestinationRule Istio
```
