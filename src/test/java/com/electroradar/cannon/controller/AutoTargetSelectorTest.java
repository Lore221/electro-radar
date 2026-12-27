package com.electroradar.cannon.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.dock.TargetCategoryMask;
import com.electroradar.radar.network.TargetCategory;
import com.electroradar.radar.network.TargetRef;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

class AutoTargetSelectorTest {
    private static final ResourceKey<Level> OVERWORLD = ResourceKey.create(Registries.DIMENSION,
            ResourceLocation.withDefaultNamespace("overworld"));
    private static final LogicDockPolicy ENABLED = new LogicDockPolicy(
            TargetCategoryMask.DISPLAY_MASK, TargetCategoryMask.bit(TargetCategory.PLAYER),
            true, Set.of(), Set.of());

    private record Candidate(TargetRef ref, boolean own, boolean available, boolean capturable,
                             double distance, boolean feasible) {
        Candidate(TargetRef ref, boolean own, boolean available, double distance, boolean feasible) {
            this(ref, own, available, available, distance, feasible);
        }
    }

    private static final class FakeSource implements AutoTargetSelector.Source<Candidate> {
        final Map<TargetRef, Candidate> byRef = new HashMap<>();
        final List<Candidate> search = new ArrayList<>();
        int currentCalls;
        int searchCalls;

        @Override
        public Optional<Candidate> current(TargetRef target) {
            currentCalls++;
            return Optional.ofNullable(byRef.get(target));
        }

        @Override
        public List<Candidate> search() {
            searchCalls++;
            return search;
        }
    }

    private static final class FakeRule implements AutoTargetSelector.Rule<Candidate> {
        int feasibleCalls;

        @Override
        public TargetRef target(Candidate candidate) {
            return candidate.ref;
        }

        @Override
        public boolean available(Candidate candidate) {
            return candidate.available;
        }

        @Override
        public boolean capturable(Candidate candidate) {
            return candidate.capturable;
        }

        @Override
        public boolean ownStructure(Candidate candidate) {
            return candidate.own;
        }

        @Override
        public boolean allowed(Candidate candidate, LogicDockPolicy policy) {
            return true;
        }

        @Override
        public double distanceSq(Candidate candidate) {
            return candidate.distance * candidate.distance;
        }

        @Override
        public boolean feasible(Candidate candidate, LogicDockPolicy policy) {
            feasibleCalls++;
            return candidate.feasible;
        }
    }

    private static TargetRef ref(int id) {
        return new TargetRef(OVERWORLD, TargetRef.SourceKind.ENTITY, new UUID(0, id));
    }

    @Test
    void ownStructuresAndUnavailableCandidatesAreExcludedBeforeRanking() {
        FakeSource source = new FakeSource();
        FakeRule rule = new FakeRule();
        Candidate own = new Candidate(ref(1), true, true, 1, true);
        Candidate unavailable = new Candidate(ref(2), false, false, 2, true);
        Candidate valid = new Candidate(ref(3), false, true, 10, true);
        source.search.addAll(List.of(own, unavailable, valid));
        AutoTargetSelector<Candidate> selector = new AutoTargetSelector<>();

        TargetRef selected = selector.select(0, ENABLED, source, rule);

        assertEquals(ref(3), selected);
        assertEquals(1, rule.feasibleCalls, "only the allowed candidate is probed");
        assertNull(selector.select(1, ENABLED, source, rule), "full search is rate limited by interval");
    }

    @Test
    void probeBudgetBoundsExpensiveFeasibilityChecksPerSearch() {
        FakeSource source = new FakeSource();
        FakeRule rule = new FakeRule();
        for (int i = 1; i <= 20; i++) {
            source.search.add(new Candidate(ref(i), false, true, i, false));
        }
        AutoTargetSelector<Candidate> selector = new AutoTargetSelector(5, 3);

        assertNull(selector.select(0, ENABLED, source, rule));
        assertEquals(3, rule.feasibleCalls);
    }

    @Test
    void heldTargetUsesPointCheckWithoutSearchingOrReplanning() {
        FakeSource source = new FakeSource();
        FakeRule rule = new FakeRule();
        Candidate held = new Candidate(ref(1), false, true, 5, true);
        source.search.add(held);
        AutoTargetSelector<Candidate> selector = new AutoTargetSelector();
        assertEquals(ref(1), selector.select(0, ENABLED, source, rule));
        int searches = source.searchCalls;
        int feasible = rule.feasibleCalls;

        source.byRef.put(ref(1), held);
        assertEquals(ref(1), selector.select(1, ENABLED, source, rule));
        assertEquals(searches, source.searchCalls, "held target uses point query only");
        assertEquals(feasible, rule.feasibleCalls, "held target is not replanned by selector");
    }

    @Test
    void deferredTargetIsSkippedUntilRetryAndAlternativeIsChosen() {
        FakeSource source = new FakeSource();
        FakeRule rule = new FakeRule();
        Candidate blocked = new Candidate(ref(1), false, true, 1, true);
        Candidate alternative = new Candidate(ref(2), false, true, 5, true);
        source.search.addAll(List.of(blocked, alternative));
        AutoTargetSelector<Candidate> selector = new AutoTargetSelector();
        assertEquals(ref(1), selector.select(0, ENABLED, source, rule));

        selector.defer(ref(1), 0, AutoTargetSelector.BLOCKED_RETRY_TICKS);
        assertEquals(ref(2), selector.select(1, ENABLED, source, rule));

        // After cooldown the deferred target may be considered again (and is closer).
        assertEquals(ref(1), selector.select(AutoTargetSelector.BLOCKED_RETRY_TICKS, ENABLED,
                source, new FakeRule()));
    }

    @Test
    void disabledAutoTargetDropsHeldState() {
        FakeSource source = new FakeSource();
        FakeRule rule = new FakeRule();
        source.search.add(new Candidate(ref(1), false, true, 1, true));
        AutoTargetSelector<Candidate> selector = new AutoTargetSelector();
        assertEquals(ref(1), selector.select(0, ENABLED, source, rule));

        assertNull(selector.select(1, LogicDockPolicy.NONE, source, rule));
        assertNull(selector.held());
    }

    @Test
    void primaryCaptureRequiresFreshObservationButHeldTargetSurvivesInMemory() {
        FakeSource source = new FakeSource();
        FakeRule rule = new FakeRule();
        Candidate observed = new Candidate(ref(1), false, true, true, 1, true);
        Candidate remembered = new Candidate(ref(1), false, true, false, 1, true);
        source.search.add(remembered);
        AutoTargetSelector<Candidate> selector = new AutoTargetSelector();

        assertNull(selector.select(0, ENABLED, source, rule), "remembered mark cannot be newly captured");

        source.search.clear();
        source.search.add(observed);
        selector.reset();
        assertEquals(ref(1), selector.select(1, ENABLED, source, rule));
        source.byRef.put(ref(1), remembered);
        assertEquals(ref(1), selector.select(2, ENABLED, source, rule),
                "held target stays valid while only remembered");
    }
}
