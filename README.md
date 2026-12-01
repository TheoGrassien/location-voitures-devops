# Location de voitures — projet DevOps / Cloud

Projet du cours d'intégration du cloud, DevOps et conteneurisation (EFREI, S9).
Sujet : une application de location de voitures avec réservations, découpée en microservices.

Remise le 7 février sur Moodle : code sur GitHub et mini rapport (explications, captures d'écran du fonctionnement, captures du profil Google Skills Boost).

| Palier | Contenu | État |
|---|---|---|
| 10/20 | Service `cars` (catalogue), image Docker, Docker Hub, Deployment + Service Kubernetes | fait |
| 12/20 | Gateway Istio : point d'entrée unique, routage `/api/cars` vers `cars` | fait, testé sur Minikube |
| 14/20 | Service `reservations`, qui appelle `cars` en REST (ou gRPC, en bonus) | à faire |
| 15/20 | Troisième service relié par des événements (réservation créée, annulée…) via Redis, RabbitMQ ou Kafka | à faire |
| 16/20 | Base de données (MySQL ou PostgreSQL), et/ou accès à un système de fichiers | à faire |
| 18/20 | Sécurité du cluster : RBAC Kubernetes, mTLS via le service mesh, sécurité du registre d'images | à faire |
| 20/20 | Déploiement dans un cloud et/ou cluster sécurisé | à faire |
| Rendu | Mini rapport avec captures d'écran ([`rapport/RAPPORT.md`](rapport/RAPPORT.md)) | en cours, complété à chaque palier |

## Le service `cars`

Microservice REST en Java 21 / Spring Boot 4, données en mémoire (4 voitures au démarrage).

| Méthode | Chemin | Rôle |
|---|---|---|
| `GET` | `/api/cars` | Liste les voitures (`?available=true` pour filtrer) |
| `GET` | `/api/cars/{id}` | Une voiture, ou 404 |
| `POST` | `/api/cars` | Ajoute une voiture (201, ou 400 si invalide, 409 si l'immatriculation existe) |
| `PATCH` | `/api/cars/{id}` | Change la disponibilité : `{"available": false}` |

Santé (utilisée par les probes Kubernetes) : `/actuator/health/readiness` et `/actuator/health/liveness`.

Exemple de création :

```bash
curl -X POST localhost:8080/api/cars -H 'Content-Type: application/json' \
  -d '{"brand":"Fiat","model":"500","licensePlate":"EE-345-EE","pricePerDay":35}'
```

## Lancer en local, sans Docker

```bash
cd services/cars
./mvnw spring-boot:run
curl localhost:8080/api/cars
```

Tests : `./mvnw test`.

## Image Docker

Dockerfile en deux étapes (compilation avec le JDK, exécution avec le seul JRE, utilisateur non root).

```bash
cd services/cars
docker build -t cars:1.0.0 .
docker run -p 4000:8080 cars:1.0.0
curl localhost:4000/api/cars
```

Publication sur Docker Hub (images amd64 et arm64, pour tourner aussi sur un cluster cloud) :

```bash
docker login
docker buildx create --name multiarch --driver docker-container   # une seule fois
docker buildx build --platform linux/amd64,linux/arm64 --builder multiarch -t tt94/cars:1.0.0 --push services/cars
```

Image publique : `https://hub.docker.com/r/tt94/cars`

## Déploiement dans Minikube, derrière la gateway Istio

Depuis le palier 12, le service `cars` n'est plus exposé directement (Service `ClusterIP`). Tout le trafic externe entre par la gateway Istio, qui route selon le chemin :

```
client ──HTTP──▶ istio-ingressgateway ──/api/cars──▶ Service cars ──▶ pods cars (+ proxy Envoy)
                 (namespace istio-system)
```

| Fichier | Rôle |
|---|---|
| `k8s/gateway.yaml` | `Gateway` (écoute HTTP sur le port 80 de l'ingress gateway), `VirtualService` (`/api/cars` → `cars:8080`, timeout 10 s, 3 tentatives sur échec de connexion), `DestinationRule` (répartition `LEAST_REQUEST`, éjection d'un pod après 3 erreurs 5xx) |
| `k8s/cars-service.yaml` | Service interne, port nommé `http` pour qu'Istio reconnaisse le protocole |
| `k8s/cars-deployment.yaml` | Pods étiquetés `app: cars` et `version: v1` (labels attendus par Istio) |

Les autres chemins, dont `/actuator/*`, renvoient 404 à la gateway : la santé des pods reste interne au cluster.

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
kubectl get pods            # attendre 2 pods cars en Running avec READY 2/2 (application + proxy)
```

`kubectl apply -f k8s/` échoue sur `gateway.yaml` (`no matches for kind "Gateway"`) si Istio n'est pas installé. Si des pods `cars` tournaient déjà avant le `label`, les recréer pour qu'ils reçoivent le proxy : `kubectl rollout restart deployment/cars`.

### 3. Appeler l'API via la gateway

Le plus simple, qui marche sur tous les systèmes (laisser le terminal ouvert) :

```bash
kubectl -n istio-system port-forward svc/istio-ingressgateway 8080:80
```

Puis, dans un autre terminal :

```bash
curl localhost:8080/api/cars
curl -i localhost:8080/actuator/health   # 404 : non exposé par la gateway
```

Variante avec `minikube tunnel` (dans un terminal séparé), qui donne une adresse externe au service `LoadBalancer` de la gateway :

```bash
kubectl -n istio-system get svc istio-ingressgateway   # colonne EXTERNAL-IP
curl <EXTERNAL-IP>/api/cars
```

Vérifier la configuration Istio du namespace : `istioctl analyze`.

À savoir : avec 2 réplicas et des données en mémoire, chaque pod a sa propre liste. Une voiture ajoutée via un pod n'apparaît pas forcément à la requête suivante. La base de données du palier 16 corrigera ce point.

Manipulations de démo :

```bash
kubectl scale deployment/cars --replicas=3
kubectl set image deployment/cars cars=tt94/cars:1.0.1
kubectl rollout status deployment/cars
kubectl rollout undo deployment/cars
```

## Structure

```
.
├── README.md
├── rapport/           rapport de rendu (RAPPORT.md) et captures d'écran
├── services/
│   └── cars/          microservice Spring Boot + Dockerfile
└── k8s/
    ├── cars-deployment.yaml
    ├── cars-service.yaml
    └── gateway.yaml   Gateway, VirtualService et DestinationRule Istio
```
