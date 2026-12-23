package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderActiveOrders;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
class RiderActiveOrdersImpl implements RiderActiveOrders {

    private final StringRedisTemplate redis;

    RiderActiveOrdersImpl(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void add(UUID riderId, UUID orderId) {
        redis.opsForSet().add(key(riderId), orderId.toString());
    }

    @Override
    public void remove(UUID riderId, UUID orderId) {
        redis.opsForSet().remove(key(riderId), orderId.toString());
    }

    private static String key(UUID riderId) {
        return "rider:" + riderId + ":orders";
    }
}
