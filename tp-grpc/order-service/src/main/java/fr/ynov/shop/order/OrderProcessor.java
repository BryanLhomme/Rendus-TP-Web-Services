package fr.ynov.shop.order;

import com.google.protobuf.Timestamp;
import fr.ynov.shop.catalog.v1.CatalogServiceGrpc;
import fr.ynov.shop.catalog.v1.GetProductRequest;
import fr.ynov.shop.catalog.v1.Product;
import fr.ynov.shop.common.v1.Money;
import fr.ynov.shop.inventory.v1.InventoryServiceGrpc;
import fr.ynov.shop.inventory.v1.ReleaseReservationRequest;
import fr.ynov.shop.inventory.v1.ReserveRequest;
import fr.ynov.shop.inventory.v1.ReserveResponse;
import fr.ynov.shop.order.v1.CreateOrderRequest;
import fr.ynov.shop.order.v1.Order;
import fr.ynov.shop.order.v1.OrderLine;
import fr.ynov.shop.order.v1.OrderLineRequest;
import fr.ynov.shop.order.v1.OrderStatus;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

// C'est ici que se passe toute la creation des commandes
@Service
public class OrderProcessor {

    private CatalogServiceGrpc.CatalogServiceBlockingStub catalog;
    private InventoryServiceGrpc.InventoryServiceBlockingStub inventory;

    // On attend pas plus que ca (en ms) quand on appelle un autre service
    @Value("${order.downstream-timeout-ms:2000}")
    private long timeoutMs;

    // Les commandes deja creees (id -> commande)
    private Map<String, Order> orders = new HashMap<>();

    public OrderProcessor(CatalogServiceGrpc.CatalogServiceBlockingStub catalog,
                          InventoryServiceGrpc.InventoryServiceBlockingStub inventory) {
        this.catalog = catalog;
        this.inventory = inventory;
    }

    public synchronized Order findOrder(String id) {
        return orders.get(id);
    }

    public Order createOrder(CreateOrderRequest request) {
        // 1. On check que la demande tient la route
        if (request.getLinesCount() == 0) {
            throw error(Status.INVALID_ARGUMENT, "order-service", "La commande ne contient aucune ligne");
        }
        for (OrderLineRequest line : request.getLinesList()) {
            if (line.getSku().isEmpty() || line.getQuantity() <= 0) {
                throw error(Status.INVALID_ARGUMENT, "order-service", "Ligne invalide : " + line.getSku());
            }
        }

        // 2. On va chercher les produits dans le catalogue
        List<Product> products = new ArrayList<>();
        for (OrderLineRequest line : request.getLinesList()) {
            products.add(getProduct(line.getSku()));
        }

        // 3. On reserve le stock. Si une ligne foire, on annule ce qu'on a deja reserve.
        List<String> reservationIds = new ArrayList<>();
        for (OrderLineRequest line : request.getLinesList()) {
            try {
                reservationIds.add(reserve(line.getSku(), line.getQuantity()));
            } catch (StatusRuntimeException e) {
                for (String id : reservationIds) {
                    cancelReservation(id);
                }
                throw e;
            }
        }

        // 4. On monte la commande et on calcule les prix (en centimes)
        Order.Builder order = Order.newBuilder()
                .setId(UUID.randomUUID().toString())
                .setCustomerId(request.getCustomerId())
                .setStatus(OrderStatus.ORDER_STATUS_CONFIRMED)
                .setCreatedAt(Timestamp.newBuilder().setSeconds(System.currentTimeMillis() / 1000));

        long total = 0;
        for (int i = 0; i < products.size(); i++) {
            Product product = products.get(i);
            int quantity = request.getLines(i).getQuantity();
            long lineTotal = product.getPrice().getAmountCents() * quantity;
            total = total + lineTotal;

            order.addLines(OrderLine.newBuilder()
                    .setSku(product.getSku())
                    .setProductName(product.getName())
                    .setQuantity(quantity)
                    .setUnitPrice(product.getPrice())
                    .setLineTotal(euros(lineTotal))
                    .setReservationId(reservationIds.get(i)));
        }
        order.setTotal(euros(total));

        Order created = order.build();
        synchronized (this) {
            orders.put(created.getId(), created);
        }
        return created;
    }

    private Product getProduct(String sku) {
        try {
            return catalog.withDeadlineAfter(timeoutMs, TimeUnit.MILLISECONDS)
                    .getProduct(GetProductRequest.newBuilder().setSku(sku).build());
        } catch (StatusRuntimeException e) {
            // On garde le code d'erreur du catalogue et on precise que ca vient de lui
            throw error(e.getStatus(), "catalog-service", e.getStatus().getDescription());
        }
    }

    private String reserve(String sku, int quantity) {
        try {
            ReserveResponse response = inventory.withDeadlineAfter(timeoutMs, TimeUnit.MILLISECONDS)
                    .reserve(ReserveRequest.newBuilder().setSku(sku).setQuantity(quantity).build());
            return response.getReservationId();
        } catch (StatusRuntimeException e) {
            throw error(e.getStatus(), "inventory-service", e.getStatus().getDescription());
        }
    }

    private void cancelReservation(String reservationId) {
        try {
            inventory.withDeadlineAfter(timeoutMs, TimeUnit.MILLISECONDS)
                    .releaseReservation(ReleaseReservationRequest.newBuilder().setReservationId(reservationId).build());
        } catch (StatusRuntimeException e) {
            System.out.println("Impossible d'annuler la reservation " + reservationId);
        }
    }

    private Money euros(long cents) {
        return Money.newBuilder().setAmountCents(cents).setCurrency("EUR").build();
    }

    // Fabrique une erreur gRPC avec le service fautif au debut, genre "[catalog-service] ..."
    public static StatusRuntimeException error(Status status, String service, String message) {
        return Status.fromCode(status.getCode())
                .withDescription("[" + service + "] " + message)
                .asRuntimeException();
    }
}
