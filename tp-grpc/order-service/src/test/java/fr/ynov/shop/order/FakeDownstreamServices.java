package fr.ynov.shop.order;

import fr.ynov.shop.catalog.v1.CatalogServiceGrpc;
import fr.ynov.shop.catalog.v1.GetProductRequest;
import fr.ynov.shop.catalog.v1.Product;
import fr.ynov.shop.common.v1.Money;
import fr.ynov.shop.inventory.v1.InventoryServiceGrpc;
import fr.ynov.shop.inventory.v1.ReleaseReservationRequest;
import fr.ynov.shop.inventory.v1.ReserveRequest;
import fr.ynov.shop.inventory.v1.ReserveResponse;
import fr.ynov.shop.inventory.v1.StockLevel;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

// Des faux catalog-service et inventory-service pour les tests.
// Ils tournent dans le meme serveur en memoire, donc pas besoin de lancer les vrais.
@TestConfiguration(proxyBeanMethods = false)
class FakeDownstreamServices {

    @Bean
    FakeCatalog fakeCatalog() {
        return new FakeCatalog();
    }

    @Bean
    FakeInventory fakeInventory() {
        return new FakeInventory();
    }

    static class FakeCatalog extends CatalogServiceGrpc.CatalogServiceImplBase {

        private final Map<String, Product> products = Map.of(
                "BOOK-001", product("BOOK-001", "Clean Architecture", 3290),
                "BOOK-002", product("BOOK-002", "Designing Data-Intensive Applications", 4590),
                "ELEC-001", product("ELEC-001", "Clavier mecanique", 8990));

        volatile long delayMs;
        volatile Status forcedError;

        void reset() {
            delayMs = 0;
            forcedError = null;
        }

        @Override
        public void getProduct(GetProductRequest request, StreamObserver<Product> responseObserver) {
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (forcedError != null) {
                responseObserver.onError(forcedError.asRuntimeException());
                return;
            }
            Product product = products.get(request.getSku());
            if (product == null) {
                responseObserver.onError(Status.NOT_FOUND.withDescription("Produit inconnu : " + request.getSku())
                        .asRuntimeException());
                return;
            }
            responseObserver.onNext(product);
            responseObserver.onCompleted();
        }

        private static Product product(String sku, String name, long cents) {
            return Product.newBuilder().setSku(sku).setName(name)
                    .setPrice(Money.newBuilder().setAmountCents(cents).setCurrency("EUR")).build();
        }
    }

    static class FakeInventory extends InventoryServiceGrpc.InventoryServiceImplBase {

        private final Map<String, Integer> stock = new HashMap<>();
        private final Map<String, ReserveRequest> reservations = new HashMap<>();

        FakeInventory() {
            reset();
        }

        synchronized void reset() {
            stock.clear();
            reservations.clear();
            stock.put("BOOK-001", 10);
            stock.put("BOOK-002", 3);
            stock.put("ELEC-001", 5);
        }

        synchronized int stock(String sku) {
            return stock.getOrDefault(sku, 0);
        }

        @Override
        public synchronized void reserve(ReserveRequest request, StreamObserver<ReserveResponse> responseObserver) {
            int available = stock(request.getSku());
            if (request.getQuantity() > available) {
                responseObserver.onError(Status.FAILED_PRECONDITION
                        .withDescription("Stock insuffisant pour " + request.getSku()).asRuntimeException());
                return;
            }
            stock.put(request.getSku(), available - request.getQuantity());
            String id = UUID.randomUUID().toString();
            reservations.put(id, request);
            responseObserver.onNext(ReserveResponse.newBuilder().setReservationId(id).setSku(request.getSku())
                    .setReservedQuantity(request.getQuantity()).setRemainingQuantity(available - request.getQuantity())
                    .build());
            responseObserver.onCompleted();
        }

        @Override
        public synchronized void releaseReservation(ReleaseReservationRequest request,
                                                    StreamObserver<StockLevel> responseObserver) {
            ReserveRequest reservation = reservations.remove(request.getReservationId());
            int level = stock.merge(reservation.getSku(), reservation.getQuantity(), Integer::sum);
            responseObserver.onNext(StockLevel.newBuilder().setSku(reservation.getSku()).setQuantity(level).build());
            responseObserver.onCompleted();
        }
    }
}
