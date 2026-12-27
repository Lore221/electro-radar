package com.electroradar.radar.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electroradar.radar.network.TargetCategory;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LogicDockPolicyTest {
    private static final Set<TargetCategory> PLAYER = Set.of(TargetCategory.PLAYER);
    private static final Set<TargetCategory> HOSTILE = Set.of(TargetCategory.HOSTILE_MOB);
    private static final Set<TargetCategory> SHELL = Set.of(TargetCategory.SHELL, TargetCategory.PROJECTILE);

    @Test
    void defaultPolicyShowsEverythingAndDisablesAutoTarget() {
        LogicDockPolicy policy = LogicDockPolicy.NONE;
        assertTrue(policy.showsAllCategories());
        assertTrue(policy.displayAllows(PLAYER));
        assertTrue(policy.displayAllows(SHELL));
        assertTrue(policy.displayAllows(Set.of()));
        assertFalse(policy.targetingAllows(PLAYER));
        assertFalse(policy.autoTargetAllowed(HOSTILE, "Alex", false));
        assertFalse(policy.autoTargetAllowed(Set.of(TargetCategory.MOVING_STRUCTURE), "Ship", true));
        assertFalse(policy.enablesAutoTarget());
    }

    @Test
    void autoTargetIsEnabledByCategoriesOrForcedBlacklistEntriesOnly() {
        int players = TargetCategoryMask.bit(TargetCategory.PLAYER);
        assertTrue(new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, players, true, Set.of(), Set.of())
                .enablesAutoTarget());
        assertFalse(new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, 0, true, Set.of("Alice"), Set.of())
                .enablesAutoTarget(), "whitelist protection alone does not enable auto-target");
        assertTrue(new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, 0, false, Set.of("Bob"), Set.of())
                .enablesAutoTarget(), "blacklist forced entries enable auto-target");
        assertFalse(new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, 0, false, Set.of(), Set.of())
                .enablesAutoTarget());
    }

    @Test
    void displayWhitelistShowsOnlySelectedCategoriesAndEmptyHidesAll() {
        int players = TargetCategoryMask.bit(TargetCategory.PLAYER);
        LogicDockPolicy policy = new LogicDockPolicy(players, 0, true, Set.of(), Set.of());
        assertTrue(policy.displayAllows(PLAYER));
        assertFalse(policy.displayAllows(HOSTILE));
        assertFalse(policy.displayAllows(Set.of()), "anonymous marks without categories stay hidden");

        LogicDockPolicy empty = new LogicDockPolicy(0, 0, true, Set.of(), Set.of());
        assertFalse(empty.displayAllows(PLAYER));
        assertFalse(empty.displayAllows(HOSTILE));
    }

    @Test
    void anonymousMarksAreNeverAutoTargetedEvenIfNameMatchesBlacklist() {
        LogicDockPolicy policy = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK,
                0, false, Set.of("Bob"), Set.of("Ship"));
        assertFalse(policy.autoTargetAllowed(Set.of(), "bob", false, null));
        assertFalse(policy.autoTargetAllowed(Set.of(), "ship", true, new UUID(0, 5)));
    }

    @Test
    void allowlistStructureUuidMatchesIndependentOfDisplayedName() {
        UUID shipId = new UUID(0, 42);
        LogicDockPolicy policy = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK,
                TargetCategoryMask.TARGETING_MASK, true, Set.of(), Set.of(), Set.of(shipId));
        assertFalse(policy.autoTargetAllowed(Set.of(TargetCategory.MOVING_STRUCTURE), "Renamed", true, shipId));
        assertTrue(policy.autoTargetAllowed(Set.of(TargetCategory.MOVING_STRUCTURE), "Renamed", true,
                new UUID(0, 43)));
    }

    @Test
    void displayBlacklistHidesSelectedCategoriesAndEmptyShowsAll() {
        int players = TargetCategoryMask.bit(TargetCategory.PLAYER);
        LogicDockPolicy policy = new LogicDockPolicy(
                TargetCategoryMask.DISPLAY_MASK & ~players, 0, true, Set.of(), Set.of());
        assertFalse(policy.displayAllows(PLAYER));
        assertTrue(policy.displayAllows(HOSTILE));
        assertTrue(policy.displayAllows(SHELL));

        LogicDockPolicy empty = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, 0, true, Set.of(), Set.of());
        assertTrue(empty.showsAllCategories());
        assertTrue(empty.displayAllows(PLAYER));
    }

    @Test
    void shellStaysVisibleWhileItsProjectileSupercategoryIsVisible() {
        int projectile = TargetCategoryMask.bit(TargetCategory.PROJECTILE);
        LogicDockPolicy whitelist = new LogicDockPolicy(projectile, 0, true, Set.of(), Set.of());
        assertTrue(whitelist.displayAllows(SHELL), "shells also carry PROJECTILE category");
    }

    @Test
    void targetingMaskExcludesProjectilesAndShells() {
        assertFalse(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.PROJECTILE));
        assertFalse(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.SHELL));
        assertTrue(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.PLAYER));
        assertTrue(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.HOSTILE_MOB));
        assertTrue(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.PASSIVE_MOB));
        assertTrue(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.MOVING_STRUCTURE));
        assertTrue(TargetCategoryMask.enabled(TargetCategoryMask.TARGETING_MASK, TargetCategory.OTHER));
        assertEquals(0, TargetCategoryMask.sanitizeTargeting(TargetCategoryMask.DISPLAY_MASK)
                & (TargetCategoryMask.bit(TargetCategory.PROJECTILE) | TargetCategoryMask.bit(TargetCategory.SHELL)));
    }

    @Test
    void targetingWhitelistAndBlacklistModesResolveToMask() {
        int players = TargetCategoryMask.bit(TargetCategory.PLAYER);
        LogicDockPolicy whitelist = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, players,
                true, Set.of(), Set.of());
        assertTrue(whitelist.autoTargetAllowed(PLAYER, "", false));
        assertFalse(whitelist.autoTargetAllowed(HOSTILE, "", false));

        LogicDockPolicy blacklist = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK,
                TargetCategoryMask.TARGETING_MASK & ~players, true, Set.of(), Set.of());
        assertFalse(blacklist.autoTargetAllowed(PLAYER, "", false));
        assertTrue(blacklist.autoTargetAllowed(HOSTILE, "", false));
    }

    @Test
    void allowlistWhitelistProtectsListedPlayersAndStructuresOnly() {
        LogicDockPolicy policy = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK,
                TargetCategoryMask.TARGETING_MASK, true, Set.of("  Alice "), Set.of("The Ship"));
        assertFalse(policy.autoTargetAllowed(PLAYER, "alice", false));
        assertTrue(policy.autoTargetAllowed(HOSTILE, "", false), "unlisted targets follow the Targeting Card");
        assertFalse(policy.autoTargetAllowed(Set.of(TargetCategory.MOVING_STRUCTURE), "the ship", true));
        assertTrue(policy.autoTargetAllowed(Set.of(TargetCategory.MOVING_STRUCTURE), "Other Ship", true));
        assertTrue(policy.autoTargetAllowed(PLAYER, "", false));
    }

    @Test
    void allowlistBlacklistForcesListedNamesRegardlessOfCategories() {
        LogicDockPolicy policy = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK,
                0, false, Set.of("Bob"), Set.of("Target Ship"));
        assertTrue(policy.autoTargetAllowed(HOSTILE, "bob", false));
        assertTrue(policy.autoTargetAllowed(SHELL, "target ship", true));
        assertFalse(policy.autoTargetAllowed(HOSTILE, "Someone", false));
        assertFalse(policy.autoTargetAllowed(SHELL, "", false));
        assertFalse(policy.autoTargetAllowed(PLAYER, "bob", true), "structure list is separate from player list");
    }

    @Test
    void namesAreSanitizedAndDeduplicatedCaseInsensitively() {
        assertEquals("Alice", LogicDockPolicy.sanitizeName("  Alice\t\n "));
        assertEquals("alice", LogicDockPolicy.normalizeName(" ALICE "));
        assertEquals("", LogicDockPolicy.sanitizeName("   "));
        assertEquals("a".repeat(64), LogicDockPolicy.sanitizeName("a".repeat(100)));
        LogicDockPolicy policy = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, 0, true,
                Set.of("Alice", "alice", "  "), Set.of());
        assertEquals(Set.of("alice"), policy.playerNames());
    }

    @Test
    void emptyListedNameNeverMatches() {
        LogicDockPolicy policy = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK, 0, false,
                Set.of(""), Set.of("  "));
        assertFalse(policy.autoTargetAllowed(PLAYER, "", false));
        assertFalse(policy.autoTargetAllowed(Set.of(TargetCategory.MOVING_STRUCTURE), "", true));
    }
}
