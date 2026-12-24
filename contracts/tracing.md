# Traçage distribué : Zipkin (CFL-63)

> Propriétaire : **équipe B (switch)**. Services tracés : `gateway-service`, `user-service`, `merchant-service`,
> `switch-service`, `token-service`, `issuer-service`. Eureka ne l'est pas : aucun paiement n'y passe.

## 1. Principe

Chaque service envoie à **Zipkin** la durée de ses requêtes HTTP. Le numéro de trace passe d'un service au suivant
dans l'en-tête standard `traceparent`, ajouté par Spring : le contrat A→B→C ne change pas.

- `transactionId` est un **tag** : c'est lui qu'on cherche dans Zipkin.
- Les sondes de santé et les appels à Eureka ne sont pas tracés : ils rempliraient Zipkin.
- 100 % des autres requêtes sont tracées (Spring n'en garde que 10 % par défaut).
- Zipkin arrêté : les paiements continuent, seules les traces sont perdues.
- Zipkin garde les traces en mémoire : elles disparaissent s'il redémarre.
- Aucun PAN, CVV ou OTP dans une trace. Ne jamais en mettre dans une URL ou un message d'exception.

## 2. Essayer en local

```bash
docker compose up -d zipkin
```

Faire un paiement, ouvrir http://localhost:9411, puis « + » → `tagQuery` → `transactionId=<identifiant>` →
« Run query ».

## 3. Tracer un nouveau service

**1. `pom.xml`** (versions gérées par Spring Boot) :

```xml
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-tracing-bridge-brave</artifactId>
</dependency>
<dependency>
    <groupId>io.zipkin.reporter2</groupId>
    <artifactId>zipkin-reporter-brave</artifactId>
</dependency>
```

**2. `application.yml`**, sous la clé `management` qui existe déjà :

```yaml
  tracing:
    sampling:
      probability: 1.0
  zipkin:
    tracing:
      endpoint: ${ZIPKIN_ENDPOINT:http://localhost:9411/api/v2/spans}
```

**3. Le tag** : une classe `config/TracingConfig.java` par service, à copier depuis `switch-service`.

**Pièges :**

- Un client HTTP créé avec `RestClient.builder()` ne transmet pas la trace. Utiliser le `RestClient.Builder` injecté
  par Spring. Même règle pour `WebClient` : la Gateway lui donne l'`ObservationRegistry`.
- Un appel lancé sur un autre thread perd la trace : voir `withCallerContext` dans `AuthorizationRoutingService`.
- `merchant-service` : la requête reçue n'a pas le tag, car l'identifiant est créé pendant le traitement. L'appel
  vers le switch l'a, donc la recherche trouve bien toute la trace.
- `issuer-service` : la tâche des OTP expirés n'est pas tracée (`management.observations.enable`), et les numéros de
  compte et jetons de carte sont retirés des URL.

## 4. Mettre en service sur la VM

Prévenir l'équipe avant, et vérifier la mémoire disponible avec `free -h` (Zipkin est limité à 384 Mo).

```bash
# 1. Copier zipkin/docker-compose.vm.yml dans /opt/cartati/zipkin

# 2. Démarrer, avec le même réseau Docker que Kafka
cd /opt/cartati/zipkin
echo "CARTATI_NETWORK=cartati_cartati-network" > .env
docker compose -f docker-compose.vm.yml up -d
docker ps --filter name=cartati-zipkin      # « healthy »
```

Puis, dans `/opt/cartati/docker-compose.yml`, ajouter aux variables d'environnement de `gateway-service`,
`user-service`, `merchant-service`, `switch-service` et `issuer-service` :

```yaml
ZIPKIN_ENDPOINT: http://zipkin:9411/api/v2/spans
```

Zipkin n'a pas de mot de passe : il n'écoute que sur `127.0.0.1` de la VM. Pour l'ouvrir depuis son PC :

```bash
ssh -L 9411:localhost:9411 <utilisateur>@cartati-ensa.duckdns.org
```

puis http://localhost:9411 (arrêter d'abord le Zipkin local, qui utilise le même port).

## 5. Démo

1. Faire un paiement sur la boutique et noter son `transactionId`.
2. Le chercher dans Zipkin (section 2).
3. La trace montre `gateway-service` → `merchant-service` → `switch-service` → `issuer-service`, avec la durée de chaque étape.
