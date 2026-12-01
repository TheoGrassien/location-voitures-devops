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
| 14/20 | Service `reservations` qui appelle `cars` en REST | à venir |
| 15/20 | Troisième service relié par des événements | à venir |
| 16/20 | Base de données | à venir |
| 18/20 | Sécurité du cluster (RBAC, mTLS…) | à venir |
| 20/20 | Déploiement dans un cloud | à venir |

## 3. Architecture actuelle

```
                    cluster Minikube
                   ┌──────────────────────────────────────────────────────┐
 client  ──HTTP──▶ │ istio-ingressgateway ──/api/cars──▶ Service cars     │
 (curl)            │ (namespace istio-system)            (ClusterIP)      │
                   │                                        │             │
                   │                          ┌─────────────┴──────────┐  │
                   │                          ▼                        ▼  │
                   │                  pod cars (2/2)           pod cars (2/2)
                   │                  Spring Boot + Envoy      Spring Boot + Envoy
                   └──────────────────────────────────────────────────────┘
```

- Le client n'atteint jamais directement le service `cars` : le Service est en `ClusterIP`, seule la gateway Istio est exposée.
- Chaque pod contient deux conteneurs : l'application et le proxy Envoy injecté par Istio (d'où le `2/2` dans `kubectl get pods`).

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
| `DestinationRule` `cars` | Envoie chaque requête au pod le moins chargé (`LEAST_REQUEST`) et écarte 30 s un pod qui renvoie 3 erreurs 5xx d'affilée |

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

## 6. Tester le projet

Prérequis :

- Docker Desktop avec au moins 5 Go de mémoire ;
- Minikube ;
- `kubectl` ;
- `istioctl` 1.22 ou plus récent (`brew install istioctl` sur macOS).

```bash
minikube start --cpus=4 --memory=4608
istioctl install --set profile=demo -y
kubectl label namespace default istio-injection=enabled
kubectl apply -f k8s/
kubectl get pods        # attendre READY 2/2
kubectl -n istio-system port-forward svc/istio-ingressgateway 8080:80
```

Dans un autre terminal :

```bash
curl localhost:8080/api/cars
curl -X POST localhost:8080/api/cars -H 'Content-Type: application/json' \
  -d '{"brand":"Fiat","model":"500","licensePlate":"EE-345-EE","pricePerDay":35}'
curl -X PATCH localhost:8080/api/cars/1 -H 'Content-Type: application/json' -d '{"available":false}'
curl -i localhost:8080/actuator/health     # 404 : non exposé
```

## 7. Difficultés rencontrées

- **Construction de l'image amd64 sur Mac arm64.** Maven échouait sous émulation. Correction : l'étape de compilation tourne sur l'architecture de la machine (`FROM --platform=$BUILDPLATFORM`), puisque le `.jar` ne dépend pas de l'architecture.
- **Mémoire limitée (Mac 8 Go).** Docker Desktop ne laissait que 3,9 Go à Minikube, trop peu pour Istio et deux pods Java. Correction : 5 Go pour Docker Desktop et 4,5 Go pour Minikube.
- **`istioctl` bloqué par macOS.** Gatekeeper bloque le binaire téléchargé depuis le navigateur, qui n'est pas notarisé par Apple. Solution : installer via Homebrew, ou vérifier l'empreinte SHA-256 de l'archive puis retirer l'attribut de quarantaine (`xattr -d com.apple.quarantine`).
- **« no healthy upstream » juste après le déploiement.** La gateway répondait avant que les pods Spring Boot soient prêts. Il suffit d'attendre `READY 2/2` : la readiness probe empêche Kubernetes d'envoyer du trafic trop tôt.

## 8. Profil Google Skills Boost

> 📷 *Captures à ajouter : le profil Google Skills Boost avec les labs réalisés.*
