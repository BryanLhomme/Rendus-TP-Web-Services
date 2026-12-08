package fr.ynov.shop.catalog;

import fr.ynov.shop.catalog.v1.CatalogServiceGrpc;
import fr.ynov.shop.catalog.v1.Category;
import fr.ynov.shop.catalog.v1.GetProductRequest;
import fr.ynov.shop.catalog.v1.ListProductsRequest;
import fr.ynov.shop.catalog.v1.Product;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.grpc.server.service.GrpcService;

@GrpcService
public class CatalogGrpcService extends CatalogServiceGrpc.CatalogServiceImplBase {

    private ProductRepository repository;

    // Petit delai pour faire semblant que le catalogue rame (0 = pas de delai)
    @Value("${catalog.simulated-delay:0}")
    private long simulatedDelay;

    public CatalogGrpcService(ProductRepository repository) {
        this.repository = repository;
    }

    // Unary : on demande un produit, on recupere le produit
    @Override
    public void getProduct(GetProductRequest request, StreamObserver<Product> responseObserver) {
        waitIfSlow();

        String sku = request.getSku();
        if (sku.isEmpty()) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("La reference du produit est vide")
                    .asRuntimeException());
            return;
        }

        Product product = repository.findBySku(sku);
        if (product == null) {
            responseObserver.onError(Status.NOT_FOUND
                    .withDescription("Produit inconnu : " + sku)
                    .asRuntimeException());
            return;
        }

        responseObserver.onNext(product);
        responseObserver.onCompleted();
    }

    // Server streaming : on balance les produits un par un
    @Override
    public void listProducts(ListProductsRequest request, StreamObserver<Product> responseObserver) {
        waitIfSlow();

        for (Product product : repository.findAll()) {
            boolean noFilter = request.getCategory() == Category.CATEGORY_UNSPECIFIED;
            if (noFilter || product.getCategory() == request.getCategory()) {
                responseObserver.onNext(product);
            }
        }
        responseObserver.onCompleted();
    }

    private void waitIfSlow() {
        if (simulatedDelay > 0) {
            try {
                Thread.sleep(simulatedDelay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
