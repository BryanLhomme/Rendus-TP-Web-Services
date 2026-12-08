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
import io.grpc.stub.StreamObserver;
import org.springframework.grpc.server.service.GrpcService;

import java.util.ArrayList;
import java.util.List;

@GrpcService
public class InventoryGrpcService extends InventoryServiceGrpc.InventoryServiceImplBase {

    private Stock stock;

    public InventoryGrpcService(Stock stock) {
        this.stock = stock;
    }

    // Unary : combien il en reste (0 si on connait pas la reference)
    @Override
    public void getStock(GetStockRequest request, StreamObserver<StockLevel> responseObserver) {
        String sku = request.getSku();
        responseObserver.onNext(stockLevel(sku, stock.getQuantity(sku)));
        responseObserver.onCompleted();
    }

    // Unary : on reserve et on enleve du stock
    @Override
    public void reserve(ReserveRequest request, StreamObserver<ReserveResponse> responseObserver) {
        String sku = request.getSku();
        int quantity = request.getQuantity();

        if (sku.isEmpty() || quantity <= 0) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("Il faut une reference et une quantite positive")
                    .asRuntimeException());
            return;
        }

        String reservationId = stock.reserve(sku, quantity);
        if (reservationId == null) {
            responseObserver.onError(Status.FAILED_PRECONDITION
                    .withDescription("Stock insuffisant pour " + sku)
                    .asRuntimeException());
            return;
        }

        ReserveResponse response = ReserveResponse.newBuilder()
                .setReservationId(reservationId)
                .setSku(sku)
                .setReservedQuantity(quantity)
                .setRemainingQuantity(stock.getQuantity(sku))
                .build();
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    // Unary : on annule une reservation (order-service s'en sert quand une commande plante)
    @Override
    public void releaseReservation(ReleaseReservationRequest request, StreamObserver<StockLevel> responseObserver) {
        String sku = stock.cancelReservation(request.getReservationId());
        if (sku == null) {
            responseObserver.onError(Status.NOT_FOUND
                    .withDescription("Reservation inconnue")
                    .asRuntimeException());
            return;
        }
        responseObserver.onNext(stockLevel(sku, stock.getQuantity(sku)));
        responseObserver.onCompleted();
    }

    // Client streaming : le client envoie plein de lignes, on repond qu'une fois a la fin
    @Override
    public StreamObserver<RestockLine> restock(StreamObserver<RestockSummary> responseObserver) {
        return new StreamObserver<RestockLine>() {

            int lineCount = 0;
            int totalUnits = 0;
            List<String> skus = new ArrayList<>();

            @Override
            public void onNext(RestockLine line) {
                // Les lignes a 0 ou en negatif, on les zappe
                if (line.getSku().isEmpty() || line.getQuantity() <= 0) {
                    return;
                }
                stock.add(line.getSku(), line.getQuantity());
                lineCount++;
                totalUnits += line.getQuantity();
                if (!skus.contains(line.getSku())) {
                    skus.add(line.getSku());
                }
            }

            @Override
            public void onError(Throwable t) {
                System.out.println("Erreur pendant le reapprovisionnement : " + t.getMessage());
            }

            @Override
            public void onCompleted() {
                RestockSummary.Builder summary = RestockSummary.newBuilder()
                        .setLineCount(lineCount)
                        .setTotalUnits(totalUnits);
                for (String sku : skus) {
                    summary.addLevels(stockLevel(sku, stock.getQuantity(sku)));
                }
                responseObserver.onNext(summary.build());
                responseObserver.onCompleted();
            }
        };
    }

    private StockLevel stockLevel(String sku, int quantity) {
        return StockLevel.newBuilder().setSku(sku).setQuantity(quantity).build();
    }
}
