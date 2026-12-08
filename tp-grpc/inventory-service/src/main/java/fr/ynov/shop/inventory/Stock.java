package fr.ynov.shop.inventory;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

// Le stock, en memoire.
// Les methodes sont en "synchronized" : un seul thread a la fois,
// du coup deux reservations en meme temps peuvent pas mettre le stock en negatif.
@Component
public class Stock {

    // sku -> combien on en a
    private Map<String, Integer> quantities = new HashMap<>();

    // id de reservation -> quel produit et combien
    private Map<String, String> reservedSkus = new HashMap<>();
    private Map<String, Integer> reservedQuantities = new HashMap<>();

    public Stock() {
        quantities.put("BOOK-001", 10);
        quantities.put("BOOK-002", 3);
        quantities.put("ELEC-001", 5);
        quantities.put("ELEC-002", 0);
        quantities.put("CLOT-001", 20);
    }

    // 0 si on connait pas la reference
    public synchronized int getQuantity(String sku) {
        return quantities.getOrDefault(sku, 0);
    }

    // Renvoie l'id de la reservation, ou null s'il y en a pas assez
    public synchronized String reserve(String sku, int quantity) {
        int available = getQuantity(sku);
        if (quantity > available) {
            return null;
        }
        quantities.put(sku, available - quantity);

        String reservationId = UUID.randomUUID().toString();
        reservedSkus.put(reservationId, sku);
        reservedQuantities.put(reservationId, quantity);
        return reservationId;
    }

    // On annule la reservation et on remet les articles en stock.
    // Renvoie le sku, ou null si la reservation existe pas.
    public synchronized String cancelReservation(String reservationId) {
        String sku = reservedSkus.remove(reservationId);
        if (sku == null) {
            return null;
        }
        int quantity = reservedQuantities.remove(reservationId);
        add(sku, quantity);
        return sku;
    }

    public synchronized void add(String sku, int quantity) {
        quantities.put(sku, getQuantity(sku) + quantity);
    }
}
