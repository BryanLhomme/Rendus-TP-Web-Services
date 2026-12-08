package fr.ynov.shop.order;

import fr.ynov.shop.order.v1.CreateOrderRequest;
import fr.ynov.shop.order.v1.CreateOrderResult;
import fr.ynov.shop.order.v1.GetOrderRequest;
import fr.ynov.shop.order.v1.Order;
import fr.ynov.shop.order.v1.OrderLine;
import fr.ynov.shop.order.v1.OrderLineRequest;
import fr.ynov.shop.order.v1.OrderServiceGrpc;
import fr.ynov.shop.order.v1.OrderStatus;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.client.GrpcChannelFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Tests d'integration : tout tourne en memoire avec les faux services, on ouvre aucun port
@SpringBootTest(properties = "order.downstream-timeout-ms=500")
@AutoConfigureTestGrpcTransport
@Import(FakeDownstreamServices.class)
class OrderGrpcServiceIntegrationTests {

    @Autowired
    private GrpcChannelFactory channels;

    @Autowired
    private FakeDownstreamServices.FakeCatalog catalog;

    @Autowired
    private FakeDownstreamServices.FakeInventory inventory;

    private OrderServiceGrpc.OrderServiceBlockingStub orders;
    private OrderServiceGrpc.OrderServiceStub ordersAsync;

    @BeforeEach
    void setUp() {
        catalog.reset();
        inventory.reset();
        orders = OrderServiceGrpc.newBlockingStub(channels.createChannel("order"));
        ordersAsync = OrderServiceGrpc.newStub(channels.createChannel("order"));
    }

    @Test
    void createOrderComputesAmountsAndReservesStock() {
        Order order = orders.createOrder(request(line("BOOK-001", 2), line("ELEC-001", 1)));

        assertThat(order.getId()).isNotBlank();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ORDER_STATUS_CONFIRMED);
        assertThat(order.getTotal().getAmountCents()).isEqualTo(15570);
        assertThat(order.getCreatedAt().getSeconds()).isPositive();
        assertThat(order.getLinesList()).extracting(OrderLine::getProductName)
                .containsExactly("Clean Architecture", "Clavier mecanique");
        assertThat(order.getLines(0).getLineTotal().getAmountCents()).isEqualTo(6580);
        assertThat(order.getLinesList()).allSatisfy(l -> assertThat(l.getReservationId()).isNotBlank());
        assertThat(inventory.stock("BOOK-001")).isEqualTo(8);
    }

    @Test
    void getOrderReturnsCreatedOrder() {
        Order created = orders.createOrder(request(line("BOOK-001", 1)));

        assertThat(orders.getOrder(GetOrderRequest.newBuilder().setId(created.getId()).build())).isEqualTo(created);
    }

    @Test
    void getOrderUnknownIsNotFound() {
        assertError(() -> orders.getOrder(GetOrderRequest.newBuilder().setId("inconnue").build()),
                Status.Code.NOT_FOUND, "order-service");
    }

    @Test
    void unknownProductIsNotFoundFromCatalog() {
        assertError(() -> orders.createOrder(request(line("NOPE-999", 1))), Status.Code.NOT_FOUND, "catalog-service");
    }

    @Test
    void insufficientStockReservesNothing() {
        assertError(() -> orders.createOrder(request(line("BOOK-001", 1), line("BOOK-002", 5))),
                Status.Code.FAILED_PRECONDITION, "inventory-service");
        assertThat(inventory.stock("BOOK-001")).isEqualTo(10);
        assertThat(inventory.stock("BOOK-002")).isEqualTo(3);
    }

    @Test
    void orderWithoutLinesIsInvalidArgument() {
        assertError(() -> orders.createOrder(request()), Status.Code.INVALID_ARGUMENT, "order-service");
    }

    @Test
    void orderWithInvalidQuantityIsInvalidArgument() {
        assertError(() -> orders.createOrder(request(line("BOOK-001", 0))), Status.Code.INVALID_ARGUMENT,
                "order-service");
    }

    @Test
    void unavailableCatalogIsPropagated() {
        catalog.forcedError = Status.UNAVAILABLE.withDescription("io exception");

        assertError(() -> orders.createOrder(request(line("BOOK-001", 1))), Status.Code.UNAVAILABLE, "catalog-service");
    }

    @Test
    void slowCatalogIsDeadlineExceeded() {
        catalog.delayMs = 1500;

        long start = System.nanoTime();
        assertError(() -> orders.createOrder(request(line("BOOK-001", 1))), Status.Code.DEADLINE_EXCEEDED,
                "catalog-service");
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(1500);
        assertThat(inventory.stock("BOOK-001")).isEqualTo(10);
    }

    @Test
    void batchReturnsOneResultPerOrderInOrderAndKeepsGoingAfterAnError() throws Exception {
        List<CreateOrderResult> results = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        StreamObserver<CreateOrderRequest> requests = ordersAsync.createOrders(new StreamObserver<>() {
            @Override
            public void onNext(CreateOrderResult result) {
                synchronized (results) {
                    results.add(result);
                }
            }

            @Override
            public void onError(Throwable t) {
                done.countDown();
            }

            @Override
            public void onCompleted() {
                done.countDown();
            }
        });
        requests.onNext(request(line("BOOK-001", 1)));
        requests.onNext(request(line("NOPE-999", 1)));
        requests.onNext(request(line("ELEC-001", 1)));
        requests.onCompleted();

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(results).extracting(CreateOrderResult::getIndex).containsExactly(0, 1, 2);
        assertThat(results.get(0).hasOrder()).isTrue();
        assertThat(results.get(1).getError().getCode()).isEqualTo("NOT_FOUND");
        assertThat(results.get(1).getError().getSource()).isEqualTo("catalog-service");
        assertThat(results.get(2).hasOrder()).isTrue();
    }

    private static void assertError(Runnable call, Status.Code code, String source) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class, e -> {
            assertThat(e.getStatus().getCode()).isEqualTo(code);
            assertThat(e.getStatus().getDescription()).startsWith("[" + source + "]");
        });
    }

    private static CreateOrderRequest request(OrderLineRequest... lines) {
        return CreateOrderRequest.newBuilder().setCustomerId("client-42").addAllLines(List.of(lines)).build();
    }

    private static OrderLineRequest line(String sku, int quantity) {
        return OrderLineRequest.newBuilder().setSku(sku).setQuantity(quantity).build();
    }
}
