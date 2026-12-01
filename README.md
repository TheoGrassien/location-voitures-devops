# Location de voitures — projet DevOps / Cloud

Projet du cours d'intégration du cloud, DevOps et conteneurisation (EFREI, S9).
Sujet : une application de location de voitures avec réservations, découpée en microservices.

Remise le 7 février sur Moodle : code sur GitHub et mini rapport (explications, captures d'écran du fonctionnement, captures du profil Google Skills Boost).

| Palier | Contenu | État |
|---|---|---|
| 10/20 | Service `cars` (catalogue), image Docker, Docker Hub, Deployment + Service Kubernetes | fait |
| 12/20 | Gateway (Ingress ou service mesh Istio) | à faire |
| 14/20 | Service `reservations`, qui appelle `cars` en REST (ou gRPC, en bonus) | à faire |
| 15/20 | Troisième service relié par des événements (réservation créée, annulée…) via Redis, RabbitMQ ou Kafka | à faire |
| 16/20 | Base de données (MySQL ou PostgreSQL), et/ou accès à un système de fichiers | à faire |
| 18/20 | Sécurité du cluster : RBAC Kubernetes, mTLS via le service mesh, sécurité du registre d'images | à faire |
| 20/20 | Déploiement dans un cloud et/ou cluster sécurisé | à faire |
| Rendu | Mini rapport avec captures d'écran | à faire |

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

## Déploiement dans Minikube

Depuis un cluster vide :

```bash
minikube start
kubectl apply -f k8s/
kubectl get pods            # attendre 2 pods cars en Running
minikube service cars --url # ouvre l'URL du service
```

Puis `curl <url>/api/cars`. Sur macOS avec le pilote Docker, `minikube service` ouvre un tunnel : laisser ce terminal ouvert pendant les tests.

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
├── services/
│   └── cars/          microservice Spring Boot + Dockerfile
└── k8s/
    ├── cars-deployment.yaml
    └── cars-service.yaml
```
