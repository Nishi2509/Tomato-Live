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

    protected MenuItem() {}

    UUID getId() {
        return id;
    }

    String getName() {
        return name;
    }

    BigDecimal getPrice() {
        return price;
    }
}
