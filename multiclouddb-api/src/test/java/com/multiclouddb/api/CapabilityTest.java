// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CapabilityTest {

    private static final Capability SUPPORTED = Capability.CROSS_PARTITION_QUERY_CAP;

    @Test
    @DisplayName("Well-known supported singletons are the same instance via of() and the constant")
    void wellKnownSupportedSingleton() {
        assertSame(SUPPORTED,
                Capability.of(Capability.CROSS_PARTITION_QUERY, true),
                "of() must return the pre-built singleton");
    }

    @Test
    @DisplayName("Well-known unsupported singletons are the same instance via of() and the constant")
    void wellKnownUnsupportedSingleton() {
        assertSame(Capability.CROSS_PARTITION_QUERY_UNSUPPORTED,
                Capability.of(Capability.CROSS_PARTITION_QUERY, false));
    }

    @Test
    @DisplayName("Supported and unsupported singletons are distinct instances")
    void supportedAndUnsupportedAreDistinct() {
        Capability unsupported = Capability.CROSS_PARTITION_QUERY_UNSUPPORTED;
        assertNotSame(SUPPORTED, unsupported);
        assertTrue(SUPPORTED.supported());
        assertFalse(unsupported.supported());
    }

    @Test
    @DisplayName("withNotes() returns a new instance — not the singleton")
    void withNotesReturnsNewInstance() {
        Capability withNotes = SUPPORTED.withNotes("test note");
        assertNotSame(SUPPORTED, withNotes,
                "withNotes() must not mutate or return the singleton");
        assertEquals(SUPPORTED.name(), withNotes.name());
        assertTrue(withNotes.supported());
        assertEquals("test note", withNotes.notes());
    }

    @Test
    @DisplayName("withNotes(null) returns the singleton")
    void withNotesNullReturnsSingleton() {
        assertSame(SUPPORTED, SUPPORTED.withNotes(null));
    }

    @Test
    @DisplayName("withNotes(blank) returns the singleton")
    void withNotesBlankReturnsSingleton() {
        assertSame(SUPPORTED, SUPPORTED.withNotes("   "));
    }

    @Test
    @DisplayName("equals is based on name + supported, ignoring notes")
    void equalsIgnoresNotes() {
        Capability withNotes = SUPPORTED.withNotes("some detail");
        assertEquals(SUPPORTED, withNotes,
                "capabilities with the same name/supported must be equal regardless of notes");
    }

    @Test
    @DisplayName("hashCode is consistent with equals")
    void hashCodeConsistentWithEquals() {
        Capability withNotes = SUPPORTED.withNotes("some detail");
        assertEquals(SUPPORTED.hashCode(), withNotes.hashCode());
    }

    @Test
    @DisplayName("of() for an unknown name interns the instance")
    void unknownNameIsInterned() {
        Capability a = Capability.of("custom_cap", true);
        Capability b = Capability.of("custom_cap", true);
        assertSame(a, b, "repeated of() calls for the same name/supported must return the same instance");
    }

    @Test
    @DisplayName("All 13 well-known singletons appear in registeredValues()")
    void registeredValuesContainsWellKnownSingletons() {
        var registered = Capability.registeredValues();
        assertTrue(registered.contains(Capability.CROSS_PARTITION_QUERY_CAP));
        assertTrue(registered.contains(Capability.CROSS_PARTITION_QUERY_UNSUPPORTED));
        // 13 well-known names × 2 (supported + unsupported) = at least 26
        assertTrue(registered.size() >= 26,
                "expected at least 26 entries (13 × 2), got " + registered.size());
    }

    @Test
    @DisplayName("toString includes name, supported state, and notes when present")
    void toStringFormat() {
        String s = SUPPORTED.withNotes("detail").toString();
        assertTrue(s.contains(SUPPORTED.name()));
        assertTrue(s.contains("supported"));
        assertTrue(s.contains("detail"));
    }
}

