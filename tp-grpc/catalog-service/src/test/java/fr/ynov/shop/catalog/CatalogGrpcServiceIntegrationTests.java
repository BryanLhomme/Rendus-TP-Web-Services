package fr.ynov.shop.catalog;

import fr.ynov.shop.catalog.v1.CatalogServiceGrpc;
import fr.ynov.shop.catalog.v1.Category;
import fr.ynov.shop.catalog.v1.GetProductRequest;
import fr.ynov.shop.catalog.v1.ListProductsRequest;
import fr.ynov.shop.catalog.v1.Product;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.grpc.client.GrpcChannelFactory;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Tests d'integration : tout tourne en memoire (in-process), on ouvre aucun port
@SpringBootTest
@AutoConfigureTestGrpcTransport
class CatalogGrpcServiceIntegrationTests {

    @Autowired
    private GrpcChannelFactory channels;

    private CatalogServiceGrpc.CatalogServiceBlockingStub catalog;

    @BeforeEach
    void setUp() {
        catalog = CatalogServiceGrpc.newBlockingStub(channels.createChannel("catalog"));
    }

    @Test
    void getProductReturnsKnownProduct() {
        Product product = catalog.getProduct(GetProductRequest.newBuilder().setSku("BOOK-001").build());

        assertThat(product.getName()).isEqualTo("Clean Architecture");
        assertThat(product.getCategory()).isEqualTo(Category.CATEGORY_BOOK);
        assertThat(product.getPrice().getAmountCents()).isEqualTo(3290);
        assertThat(product.getPrice().getCurrency()).isEqualTo("EUR");
    }

    @Test
    void getProductUnknownSkuIsNotFound() {
        assertThatThrownBy(() -> catalog.getProduct(GetProductRequest.newBuilder().setSku("NOPE-999").build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND));
    }

    @Test
    void getProductEmptySkuIsInvalidArgument() {
        assertThatThrownBy(() -> catalog.getProduct(GetProductRequest.getDefaultInstance()))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
    }

    @Test
    void listProductsStreamsAllProducts() {
        assertThat(list(Category.CATEGORY_UNSPECIFIED)).hasSize(5);
    }

    @Test
    void listProductsFiltersByCategory() {
        assertThat(list(Category.CATEGORY_BOOK))
                .extracting(Product::getSku)
                .containsExactly("BOOK-001", "BOOK-002");
    }

    private List<Product> list(Category category) {
        List<Product> products = new ArrayList<>();
        catalog.listProducts(ListProductsRequest.newBuilder().setCategory(category).build())
                .forEachRemaining(products::add);
        return products;
    }
}
