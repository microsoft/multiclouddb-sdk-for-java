// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CapabilityTest {

    @Test
    @DisplayName("Well-known supported singletons are the same instance via of() and the constant")
    void wellKnownSupportedSingleton() {
        assertSame(Capability.CONTINUATION_TOKEN_PAGING_CAP,
                Capability.of(Capability.CONTINUATION_TOKEN_PAGING, true),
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
        assertNotSame(Capability.CONTINUATION_TOKEN_PAGING_CAP, Capability.CONTINUATION_TOKEN_PAGING_UNSUPPORTED);
        assertTrue(Capability.CONTINUATION_TOKEN_PAGING_CAP.supported());
        assertFalse(Capability.CONTINUATION_TOKEN_PAGING_UNSUPPORTED.supported());
    }

    @Test
    @DisplayName("withNotes() returns a new instance — not the singleton")
    void withNotesReturnsNewInstance() {
        Capability withNotes = Capability.CONTINUATION_TOKEN_PAGING_CAP.withNotes("opaque token");
        assertNotSame(Capability.CONTINUATION_TOKEN_PAGING_CAP, withNotes,
                "withNotes() must not mutate or return the singleton");
        assertEquals(Capability.CONTINUATION_TOKEN_PAGING, withNotes.name());
        assertTrue(withNotes.supported());
        assertEquals("opaque token", withNotes.notes());
    }

    @Test
    @DisplayName("withNotes(null) returns the singleton")
    void withNotesNullReturnsSingleton() {
        assertSame(Capability.CONTINUATION_TOKEN_PAGING_CAP,
                Capability.CONTINUATION_TOKEN_PAGING_CAP.withNotes(null));
    }

    @Test
    @DisplayName("withNotes(blank) returns the singleton")
    void withNotesBlankReturnsSingleton() {
        assertSame(Capability.CONTINUATION_TOKEN_PAGING_CAP,
                Capability.CONTINUATION_TOKEN_PAGING_CAP.withNotes("   "));
    }

    @Test
    @DisplayName("equals is based on name + supported, ignoring notes")
    void equalsIgnoresNotes() {
        Capability withNotes = Capability.CONTINUATION_TOKEN_PAGING_CAP.withNotes("some detail");
        assertEquals(Capability.CONTINUATION_TOKEN_PAGING_CAP, withNotes,
                "capabilities with the same name/supported must be equal regardless of notes");
    }

    @Test
    @DisplayName("hashCode is consistent with equals")
    void hashCodeConsistentWithEquals() {
        Capability withNotes = Capability.CONTINUATION_TOKEN_PAGING_CAP.withNotes("some detail");
        assertEquals(Capability.CONTINUATION_TOKEN_PAGING_CAP.hashCode(), withNotes.hashCode());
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
        assertTrue(registered.contains(Capability.CONTINUATION_TOKEN_PAGING_CAP));
        assertTrue(registered.contains(Capability.CONTINUATION_TOKEN_PAGING_UNSUPPORTED));
        assertTrue(registered.contains(Capability.CROSS_PARTITION_QUERY_CAP));
        assertTrue(registered.contains(Capability.CROSS_PARTITION_QUERY_UNSUPPORTED));
        // 13 well-known names × 2 (supported + unsupported) = at least 26
        assertTrue(registered.size() >= 26,
                "expected at least 26 entries (13 × 2), got " + registered.size());
    }

    @Test
    @DisplayName("toString includes name, supported state, and notes when present")
    void toStringFormat() {
        String s = Capability.CONTINUATION_TOKEN_PAGING_CAP.withNotes("detail").toString();
        assertTrue(s.contains(Capability.CONTINUATION_TOKEN_PAGING));
        assertTrue(s.contains("supported"));
        assertTrue(s.contains("detail"));
    }
}

