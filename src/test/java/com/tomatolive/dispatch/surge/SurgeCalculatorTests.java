package com.tomatolive.dispatch.surge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.rider.NearbyRider;
import com.tomatolive.rider.RiderCapacity;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.geo.Geohash;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SurgeCalculatorTests {

    private static final GeoPoint HERE = new GeoPoint(12.9716, 77.5946);
    private static final String CELL = Geohash.cell(HERE);

    private final DemandRepository demand = mock(DemandRepository.class);
    private final RiderLocator locator = mock(RiderLocator.class);
    private final RiderCapacity capacity = mock(RiderCapacity.class);
    private final SurgeStore store = mock(SurgeStore.class);
    private SurgeCalculator calculator;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC);
        calculator = new SurgeCalculator(demand, locator, capacity, store, clock, new SimpleMeterRegistry());
    }

    private void riders(UUID... ids) {
        List<NearbyRider> nearby = java.util.Arrays.stream(ids)
                .map(id -> new NearbyRider(id, HERE, 100))
                .toList();
        when(locator.nearbyOnline(any(), anyDouble(), anyInt())).thenReturn(nearby);
        Map<UUID, Integer> free = new java.util.HashMap<>();
        for (UUID id : ids) {
            free.put(id, 2);
        }
        when(capacity.freeSlots(any())).thenReturn(free);
    }

    private SurgeSnapshot lastWritten() {
        ArgumentCaptor<SurgeSnapshot> c = ArgumentCaptor.forClass(SurgeSnapshot.class);
        verify(store, org.mockito.Mockito.atLeastOnce()).write(c.capture());
        return c.getValue();
    }

    @Test
    void tenOrdersAndTwoRidersIsSurge() {
        when(demand.demandByCell()).thenReturn(Map.of(CELL, 10.0));
        riders(UUID.randomUUID(), UUID.randomUUID());

        calculator.run();

        SurgeSnapshot s = lastWritten();
        assertThat(s.cell()).isEqualTo(CELL);
        assertThat(s.level()).isEqualTo(SurgeLevel.SURGE);
        assertThat(s.supply()).isEqualTo(4);
        assertThat(s.ratio()).isEqualTo(2.5);
        assertThat(s.demand()).isEqualTo(10.0);
    }

    @Test
    void noRidersDividesByOne() {
        when(demand.demandByCell()).thenReturn(Map.of(CELL, 1.0));
        when(locator.nearbyOnline(any(), anyDouble(), anyInt())).thenReturn(List.of());

        calculator.run();

        SurgeSnapshot s = lastWritten();
        assertThat(s.supply()).isZero();
        assertThat(s.ratio()).isEqualTo(1.0);
        assertThat(s.level()).isEqualTo(SurgeLevel.BUSY);
    }

    @Test
    void ridersInANeighbouringCellDoNotCount() {
        when(demand.demandByCell()).thenReturn(Map.of(CELL, 3.0));
        GeoPoint far = new GeoPoint(HERE.lat() + 0.09, HERE.lng()); // about 10 km north
        UUID id = UUID.randomUUID();
        when(locator.nearbyOnline(any(), anyDouble(), anyInt())).thenReturn(List.of(new NearbyRider(id, far, 3000)));

        calculator.run();

        assertThat(lastWritten().supply()).isZero();
    }

    @Test
    void aCellWithoutDemandFallsOnlyAfterThreeReadings() {
        when(demand.demandByCell()).thenReturn(Map.of(CELL, 10.0));
        riders(UUID.randomUUID());
        calculator.run();
        assertThat(calculator.stateOf(CELL).level()).isEqualTo(SurgeLevel.SURGE);

        when(demand.demandByCell()).thenReturn(Map.of());
        calculator.run();
        calculator.run();
        assertThat(calculator.stateOf(CELL).level()).isEqualTo(SurgeLevel.SURGE);
        assertThat(lastWritten().level()).isEqualTo(SurgeLevel.SURGE);
        calculator.run();
        assertThat(calculator.stateOf(CELL).level()).isEqualTo(SurgeLevel.NORMAL);
        assertThat(calculator.trackedCells())
                .as("forgotten once NORMAL without demand")
                .isEmpty();
    }
}
