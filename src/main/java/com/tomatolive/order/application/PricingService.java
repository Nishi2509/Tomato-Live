package com.tomatolive.order.application;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.identity.MenuItemInfo;
import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Server-side pricing (ADR-0017). A unit price comes from the restaurant's menu (by id, then by
 * name), else from the client's price, else the configured default. A client total is never read.
 */
@Service
class PricingService {

    record Priced(UUID menuItemId, String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}

    private final ActorDirectory directory;
    private final BigDecimal defaultPrice;

    PricingService(ActorDirectory directory, AppProperties props) {
        this.directory = directory;
        this.defaultPrice = props.defaultItemPrice();
    }

    List<Priced> price(UUID restaurantId, List<CreateOrderCommand.Line> lines) {
        List<MenuItemInfo> menu = directory.menu(restaurantId);
        List<Priced> priced = new ArrayList<>(lines.size());
        for (CreateOrderCommand.Line line : lines) {
            MenuItemInfo match = matchById(menu, line.itemId());
            if (match == null) {
                match = matchByName(menu, line.name());
            }
            if (match == null) {
                rejectIfHidden(restaurantId, line);
            }
            BigDecimal unit;
            UUID menuId = null;
            String name;
            if (match != null) {
                unit = match.price();
                menuId = match.id();
                name = match.name();
            } else {
                unit = line.price() != null ? line.price() : defaultPrice;
                name = firstNonBlank(line.name(), line.itemId(), "Item");
            }
            unit = unit.setScale(2, RoundingMode.HALF_UP);
            priced.add(new Priced(
                    menuId, name, line.quantity(), unit, unit.multiply(BigDecimal.valueOf(line.quantity()))));
        }
        return priced;
    }

    /**
     * A hidden item must not slip through the unknown-item fallback (client price or default),
     * so it is refused. Items that are simply not on the menu keep the existing fallback.
     */
    private void rejectIfHidden(UUID restaurantId, CreateOrderCommand.Line line) {
        List<MenuItemInfo> hidden = directory.hiddenMenu(restaurantId);
        if (hidden == null || hidden.isEmpty()) {
            return;
        }
        MenuItemInfo match = matchById(hidden, line.itemId());
        if (match == null) {
            match = matchByName(hidden, line.name());
        }
        if (match != null) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "'" + match.name() + "' is not available right now.");
        }
    }

    static BigDecimal total(List<Priced> priced) {
        return priced.stream().map(Priced::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static MenuItemInfo matchById(List<MenuItemInfo> menu, String itemId) {
        if (itemId == null) {
            return null;
        }
        try {
            UUID id = UUID.fromString(itemId.trim());
            return menu.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
        } catch (IllegalArgumentException e) {
            return matchByName(menu, itemId);
        }
    }

    private static MenuItemInfo matchByName(List<MenuItemInfo> menu, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String wanted = name.trim().toLowerCase(Locale.ROOT);
        return menu.stream()
                .filter(m -> m.name().toLowerCase(Locale.ROOT).equals(wanted))
                .findFirst()
                .orElse(null);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim().length() > 200 ? v.trim().substring(0, 200) : v.trim();
            }
        }
        return "Item";
    }
}
