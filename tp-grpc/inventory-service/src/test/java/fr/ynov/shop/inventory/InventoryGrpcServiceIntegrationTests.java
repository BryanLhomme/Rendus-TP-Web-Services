package fr.ynov.shop.inventory;

import fr.ynov.shop.inventory.v1.GetStockRequest;
import fr.ynov.shop.inventory.v1.InventoryServiceGrpc;
import fr.ynov.shop.inventory.v1.ReleaseReservationRequest;
import fr.ynov.shop.inventory.v1.ReserveRequest;
import fr.ynov.shop.inventory.v1.ReserveResponse;
import fr.ynov.shop.inventory.v1.RestockLine;
import fr.ynov.shop.inventory.v1.RestockSummary;
import fr.ynov.shop.inventory.v1.StockLevel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.test.annotation.DirtiesContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Tests d'integration : tout tourne en memoire (in-process), on ouvre aucun port
@SpringBootTest
@AutoConfigureTestGrpcTransport
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class InventoryGrpcServiceIntegrationTests {

    @Autowired
    private GrpcChannelFactory channels;

    private InventoryServiceGrpc.InventoryServiceBlockingStub inventory;
    private InventoryServiceGrpc.InventoryServiceStub inventoryAsync;

    @BeforeEach
    void setUp() {
        inventory = InventoryServiceGrpc.newBlockingStub(channels.createChannel("inventory"));
        inventoryAsync = InventoryServiceGrpc.newStub(channels.createChannel("inventory"));
    }

    @Test
    void getStockReturnsQuantity() {
        assertThat(stock("BOOK-001")).isEqualTo(10);
    }

    @Test
    void getStockUnknownSkuIsZero() {
        assertThat(stock("NOPE-999")).isZero();
    }

    @Test
    void reserveDecrementsStock() {
        ReserveResponse response = inventory.reserve(reserveRequest("BOOK-001", 2));

        assertThat(response.getReservationId()).isNotBlank();
        assertThat(response.getRemainingQuantity()).isEqualTo(8);
        assertThat(stock("BOOK-001")).isEqualTo(8);
    }

    @Test
    void reserveMoreThanAvailableIsFailedPrecondition() {
        assertCode(() -> inventory.reserve(reserveRequest("BOOK-002", 5)), Status.Code.FAILED_PRECONDITION);
        assertThat(stock("BOOK-002")).isEqualTo(3);
    }

    @Test
    void reserveInconsistentRequestIsInvalidArgument() {
        assertCode(() -> inventory.reserve(reserveRequest("BOOK-001", 0)), Status.Code.INVALID_ARGUMENT);
        assertCode(() -> inventory.reserve(reserveRequest("BOOK-001", -3)), Status.Code.INVALID_ARGUMENT);
        assertCode(() -> inventory.reserve(reserveRequest("", 1)), Status.Code.INVALID_ARGUMENT);
    }

    @Test
    void releaseReservationRestoresStock() {
        ReserveResponse response = inventory.reserve(reserveRequest("ELEC-001", 3));
        StockLevel level = inventory.releaseReservation(ReleaseReservationRequest.newBuilder()
                .setReservationId(response.getReservationId()).build());

        assertThat(level.getQuantity()).isEqualTo(5);
        assertCode(() -> inventory.releaseReservation(ReleaseReservationRequest.newBuilder()
                .setReservationId(response.getReservationId()).build()), Status.Code.NOT_FOUND);
    }

    @Test
    void concurrentReservationsNeverMakeStockNegative() throws Exception {
        int clients = 20;
        AtomicInteger accepted = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        try {
            List<Future<?>> calls = new ArrayList<>();
            for (int i = 0; i < clients; i++) {
                calls.add(pool.submit(() -> {
                    go.await();
                    try {
                        inventory.reserve(reserveRequest("ELEC-001", 1));
                        accepted.incrementAndGet();
                    } catch (StatusRuntimeException e) {
                        assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> call : calls) {
                call.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(accepted.get()).isEqualTo(5);
        assertThat(stock("ELEC-001")).isZero();
    }

    @Test
    void restockStreamsLinesAndReturnsSummary() throws Exception {
        RestockSummary summary = restock(line("ELEC-002", 5), line("ELEC-002", 3), line("NEW-001", 7));

        assertThat(summary.getLineCount()).isEqualTo(3);
        assertThat(summary.getTotalUnits()).isEqualTo(15);
        assertThat(summary.getLevelsList())
                .extracting(StockLevel::getSku, StockLevel::getQuantity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("ELEC-002", 8),
                        org.assertj.core.groups.Tuple.tuple("NEW-001", 7));
        assertThat(stock("NEW-001")).isEqualTo(7);
    }

    @Test
    void restockIgnoresInvalidLines() throws Exception {
        RestockSummary summary = restock(line("ELEC-002", 5), line("ELEC-001", 0));

        assertThat(summary.getLineCount()).isEqualTo(1);
        assertThat(stock("ELEC-002")).isEqualTo(5);
        assertThat(stock("ELEC-001")).isEqualTo(5);
    }

    private RestockSummary restock(RestockLine... lines) throws Exception {
        CompletableFuture<RestockSummary> result = new CompletableFuture<>();
        StreamObserver<RestockLine> requests = inventoryAsync.restock(new StreamObserver<>() {
            @Override
            public void onNext(RestockSummary summary) {
                result.complete(summary);
            }

            @Override
            public void onError(Throwable t) {
                result.completeExceptionally(t);
            }

            @Override
            public void onCompleted() {
            }
        });
        for (RestockLine line : lines) {
            requests.onNext(line);
        }
        requests.onCompleted();
        return result.get(5, TimeUnit.SECONDS);
    }

    private int stock(String sku) {
        return inventory.getStock(GetStockRequest.newBuilder().setSku(sku).build()).getQuantity();
    }

    private static ReserveRequest reserveRequest(String sku, int quantity) {
        return ReserveRequest.newBuilder().setSku(sku).setQuantity(quantity).build();
    }

    private static RestockLine line(String sku, int quantity) {
        return RestockLine.newBuilder().setSku(sku).setQuantity(quantity).build();
    }

    private static void assertCode(Runnable call, Status.Code expected) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(expected));
    }
}
