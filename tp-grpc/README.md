# TP — Microservices gRPC avec Spring Boot

Java 21, Maven 3.9+, Spring Boot 4.2 (support gRPC natif : `spring-boot-starter-grpc-server` / `-client`).

| Projet | Rôle | Port |
|---|---|---|
| `shop-proto` | Contrats `.proto` compilés en jar | – |
| `catalog-service` | Référentiel produits | 9091 |
| `inventory-service` | Stock et réservations | 9092 |
| `order-service` | Commandes (serveur gRPC + client des deux autres) | 9093 |

## Construire et tester

```bash
cd shop-proto && mvn install          # publie fr.ynov.shop:shop-proto:1.0.0 dans le dépôt local
cd ../catalog-service && mvn verify   # idem pour inventory-service et order-service
```

Ou tout d'un coup depuis ce dossier : `mvn install`.

Les tests tournent en mémoire (`@AutoConfigureTestGrpcTransport`) : pas de port ouvert et pas besoin
de lancer les autres services. Pour `order-service`, on utilise des faux catalogue et stock.

## Ce que j'ai fait

- **Contrats** : un `.proto` par service + `common.proto` pour ce qui est partagé, tout est rangé en `v1`.
- **Prix** : en centimes (`int64`), comme ça pas de problème d'arrondi avec les nombres à virgule.
- **Changer un contrat** : on refait `mvn install` dans `shop-proto`, pas besoin de toucher aux services.
- **Logs du catalogue** : un intercepteur (`LoggingServerInterceptor`) écrit la méthode, le code et la durée de chaque appel.
- **Stock** : les méthodes de `Stock` sont `synchronized`, donc deux réservations en même temps peuvent pas
  mettre le stock en négatif.
- **Réappro** : les lignes avec une quantité à 0 ou négative sont ignorées.
- **Commande** : on vérifie d'abord tous les produits, puis on réserve. Si une réservation plante,
  on annule celles qu'on avait déjà faites.
- **Erreurs** : on garde le code d'erreur d'origine et on met le nom du service fautif au début du message
  (`[catalog-service] Produit inconnu : X`). En lot, l'erreur est renvoyée dans le flux sans l'arrêter.
- **Délai** : 2 s max par appel vers un autre service (`order.downstream-timeout-ms`).
- **Adresses** : `spring.grpc.client.channel.catalog.target` et `spring.grpc.client.channel.inventory.target`.

## Recette (grpcurl)

Démarrer les trois services (`java -jar target/<service>-1.0.0.jar` dans chaque dossier), puis :

```bash
# 1. Découverte par reflection (sans .proto)
grpcurl -plaintext localhost:9091 list
grpcurl -plaintext localhost:9092 list
grpcurl -plaintext localhost:9093 list

# 2. Lister les livres -> 2 produits
grpcurl -plaintext -d '{"category":"CATEGORY_BOOK"}' localhost:9091 shop.catalog.v1.CatalogService/ListProducts

# 3. Réapprovisionnement en un seul appel -> 3 lignes, 15 unités, ELEC-002 = 8, NEW-001 = 7
grpcurl -plaintext -d '{"sku":"ELEC-002","quantity":5} {"sku":"ELEC-002","quantity":3} {"sku":"NEW-001","quantity":7}' \
  localhost:9092 shop.inventory.v1.InventoryService/Restock

# 4. Commande 2 x BOOK-001 + 1 x ELEC-001 -> total 15570 centimes (155,70 EUR)
grpcurl -plaintext -d '{"customer_id":"alice","lines":[{"sku":"BOOK-001","quantity":2},{"sku":"ELEC-001","quantity":1}]}' \
  localhost:9093 shop.order.v1.OrderService/CreateOrder
grpcurl -plaintext -d '{"sku":"BOOK-001"}' localhost:9092 shop.inventory.v1.InventoryService/GetStock   # 8

# 5. Relire la commande (id renvoyé au scénario 4)
grpcurl -plaintext -d '{"id":"<id>"}' localhost:9093 shop.order.v1.OrderService/GetOrder

# 6. Référence inconnue -> NOT_FOUND, "[catalog-service] ..."
grpcurl -plaintext -d '{"customer_id":"alice","lines":[{"sku":"NOPE-999","quantity":1}]}' \
  localhost:9093 shop.order.v1.OrderService/CreateOrder

# 7. 1 x BOOK-001 + 5 x BOOK-002 -> FAILED_PRECONDITION, BOOK-001 toujours à 8
grpcurl -plaintext -d '{"customer_id":"alice","lines":[{"sku":"BOOK-001","quantity":1},{"sku":"BOOK-002","quantity":5}]}' \
  localhost:9093 shop.order.v1.OrderService/CreateOrder
grpcurl -plaintext -d '{"sku":"BOOK-001"}' localhost:9092 shop.inventory.v1.InventoryService/GetStock

# 8. Sans ligne -> INVALID_ARGUMENT
grpcurl -plaintext -d '{"customer_id":"alice"}' localhost:9093 shop.order.v1.OrderService/CreateOrder

# 9. Lot : valide, invalide, valide -> succès, erreur, succès
grpcurl -plaintext -d '{"customer_id":"a","lines":[{"sku":"CLOT-001","quantity":1}]} {"customer_id":"b","lines":[]} {"customer_id":"c","lines":[{"sku":"BOOK-001","quantity":1}]}' \
  localhost:9093 shop.order.v1.OrderService/CreateOrders

# 10. Arrêter catalog-service puis commander -> UNAVAILABLE
# 11. Relancer le catalogue lent puis commander -> DEADLINE_EXCEEDED après ~2 s
#     (attendre quelques secondes après le redémarrage : le canal d'order-service se reconnecte
#      avec un backoff, une commande trop rapide renverrait encore UNAVAILABLE)
java -jar catalog-service/target/catalog-service-1.0.0.jar --catalog.simulated-delay=3000
```
