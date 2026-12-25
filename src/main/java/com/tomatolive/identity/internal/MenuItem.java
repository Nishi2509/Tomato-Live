package com.tomatolive.identity.internal;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "menu_item")
class MenuItem {

    @Id
    private UUID id;

    private UUID restaurantId;
    private String name;
    private BigDecimal price;
    private boolean available = true;

    protected MenuItem() {}

    MenuItem(UUID id, UUID restaurantId, String name, BigDecimal price) {
        this.id = id;
        this.restaurantId = restaurantId;
        this.name = name;
        this.price = price;
    }

    UUID getId() {
        return id;
    }

    UUID getRestaurantId() {
        return restaurantId;
    }

    String getName() {
        return name;
    }

    BigDecimal getPrice() {
        return price;
    }

    boolean isAvailable() {
        return available;
    }

    void rename(String name) {
        this.name = name;
    }

    void reprice(BigDecimal price) {
        this.price = price;
    }

    void setAvailable(boolean available) {
        this.available = available;
    }
}
