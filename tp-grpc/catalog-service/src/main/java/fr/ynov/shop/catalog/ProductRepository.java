package fr.ynov.shop.catalog;

import fr.ynov.shop.catalog.v1.Category;
import fr.ynov.shop.catalog.v1.Product;
import fr.ynov.shop.common.v1.Money;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Nos produits, juste stockes en memoire
@Repository
public class ProductRepository {

    private Map<String, Product> products = new LinkedHashMap<>();

    public ProductRepository() {
        addProduct("BOOK-001", "Clean Architecture", "Livre de Robert C. Martin", Category.CATEGORY_BOOK, 3290);
        addProduct("BOOK-002", "Designing Data-Intensive Applications", "Livre de Martin Kleppmann", Category.CATEGORY_BOOK, 4590);
        addProduct("ELEC-001", "Clavier mecanique", "Clavier AZERTY", Category.CATEGORY_ELECTRONICS, 8990);
        addProduct("ELEC-002", "Souris sans fil", "Souris bluetooth", Category.CATEGORY_ELECTRONICS, 2990);
        addProduct("CLOT-001", "Sweat gRPC", "Sweat taille unique", Category.CATEGORY_CLOTHING, 3900);
    }

    private void addProduct(String sku, String name, String description, Category category, long priceInCents) {
        Money price = Money.newBuilder()
                .setAmountCents(priceInCents)
                .setCurrency("EUR")
                .build();

        Product product = Product.newBuilder()
                .setSku(sku)
                .setName(name)
                .setDescription(description)
                .setCategory(category)
                .setPrice(price)
                .build();

        products.put(sku, product);
    }

    // Si le produit existe pas, ca renvoie null
    public Product findBySku(String sku) {
        return products.get(sku);
    }

    public List<Product> findAll() {
        return new ArrayList<>(products.values());
    }
}
