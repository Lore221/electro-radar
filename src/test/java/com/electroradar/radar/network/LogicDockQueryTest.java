package com.electroradar.radar.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.dock.TargetCategoryMask;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LogicDockQueryTest {
    @BeforeAll
    static void setup() {
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void displayCardFiltersUnfilteredQueriesButNotShellAlarmCategoryQueries() {
        var f = new CategoryQueryTest.Fixture();
        f.observe(f.radar, f.shell, 0, Set.of(TargetCategory.SHELL, TargetCategory.PROJECTILE), 10);
        f.observe(f.radar, f.pig, 0, Set.of(TargetCategory.PASSIVE_MOB), 10);
        f.network.dockPolicy = new LogicDockPolicy(TargetCategoryMask.bit(TargetCategory.PLAYER),
                0, true, Set.of(), Set.of());

        List<TargetRef> visible = RadarNetworkQueries.queryTargets(f.consumer, f.registration,
                TargetView::target, 10, f.endpoints, f.networks).targets();
        assertTrue(visible.isEmpty(), "neither shells nor passive mobs are visible under a players-only card");
        assertFalse(RadarNetworkQueries.isTargetVisible(f.consumer, f.registration, f.shell, f.endpoints, f.networks));
        assertTrue(RadarNetworkQueries.queryTargets(f.consumer, f.registration, TargetCategory.SHELL,
                TargetView::target, 10, f.endpoints, f.networks).targets().contains(f.shell),
                "Shell Alarm category queries bypass Display Card visibility");
    }

    @Test
    void displayCardKeepsMatchingTargetsAndExposesTheirCategories() {
        var f = new CategoryQueryTest.Fixture();
        f.observe(f.radar, f.shell, 0, Set.of(TargetCategory.SHELL, TargetCategory.PROJECTILE), 10);
        f.observe(f.radar, f.pig, 0, Set.of(TargetCategory.PASSIVE_MOB), 10);
        int visibleMask = TargetCategoryMask.bit(TargetCategory.PASSIVE_MOB);
        f.network.dockPolicy = new LogicDockPolicy(visibleMask, 0, true, Set.of(), Set.of());

        var visible = RadarNetworkQueries.queryTargets(f.consumer, f.registration,
                view -> Map.entry(view.target(), view.categories()), 10, f.endpoints, f.networks).targets();
        assertEquals(List.of(Map.entry(f.pig, Set.of(TargetCategory.PASSIVE_MOB))), visible);
        assertTrue(RadarNetworkQueries.isTargetVisible(f.consumer, f.registration, f.pig, f.endpoints, f.networks));
    }

    @Test
    void defaultPolicyLeavesAllQueriesUnchanged() {
        var f = new CategoryQueryTest.Fixture();
        f.observe(f.radar, f.shell, 0, Set.of(TargetCategory.SHELL), 10);
        f.observe(f.radar, f.pig, 0, Set.of(TargetCategory.PASSIVE_MOB), 10);
        var visible = RadarNetworkQueries.queryTargets(f.consumer, f.registration,
                TargetView::target, 10, f.endpoints, f.networks).targets();
        assertEquals(Set.of(f.shell, f.pig), Set.copyOf(visible));
        assertTrue(RadarNetworkQueries.isTargetVisible(f.consumer, f.registration, f.shell, f.endpoints, f.networks));
    }
}
