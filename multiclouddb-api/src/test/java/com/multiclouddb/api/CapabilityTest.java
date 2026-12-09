// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CapabilityTest {

    private static final Capability CUSTOM_FEATURE = Capability.of("test_feature", false);

    @Test
    @DisplayName("Well-known supported singletons are the same instance via of() and the constant")
    void wellKnownSupportedSingleton() {
        assertSame(Capability.CROSS_PARTITION_QUERY_CAP,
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
    @DisplayName("Transaction and batch operations have no public capability fields")
    void noPublicFieldsForTransactionsOrBatchOperations() {
        for (String field : List.of("TRANSACTIONS", "TRANSACTIONS_CAP", "TRANSACTIONS_UNSUPPORTED",
                "BATCH_OPERATIONS", "BATCH_OPERATIONS_CAP", "BATCH_OPERATIONS_UNSUPPORTED")) {
            assertThrows(NoSuchFieldException.class, () -> Capability.class.getField(field), field);
        }
    }

    @Test
    @DisplayName("Only a declared feature can explain why it is unsupported")
    void unsupportedDeclarationIsDistinctFromOmission() {
        String name = CUSTOM_FEATURE.name();
        CapabilitySet declared = new CapabilitySet(List.of(CUSTOM_FEATURE.withNotes("Not available here")));
        CapabilitySet omitted = new CapabilitySet(List.of());

        assertFalse(declared.isSupported(name));
        assertFalse(omitted.isSupported(name));
        Capability entry = declared.get(name);
        assertNotNull(entry);
        assertEquals("Not available here", entry.notes());
        assertNull(omitted.get(name));
        assertNull(CUSTOM_FEATURE.notes(), "Provider-specific notes must not modify the shared capability");
    }

    @Test
    @DisplayName("withNotes(null) returns the singleton")
    void withNotesNullReturnsSingleton() {
        assertSame(CUSTOM_FEATURE, CUSTOM_FEATURE.withNotes(null));
    }

    @Test
    @DisplayName("withNotes(blank) returns the singleton")
    void withNotesBlankReturnsSingleton() {
        assertSame(CUSTOM_FEATURE, CUSTOM_FEATURE.withNotes("   "));
    }

    @Test
    @DisplayName("equals is based on name + supported, ignoring notes")
    void equalsIgnoresNotes() {
        Capability withNotes = CUSTOM_FEATURE.withNotes("some detail");
        assertEquals(CUSTOM_FEATURE, withNotes,
                "capabilities with the same name/supported must be equal regardless of notes");
    }

    @Test
    @DisplayName("hashCode is consistent with equals")
    void hashCodeConsistentWithEquals() {
        Capability withNotes = CUSTOM_FEATURE.withNotes("some detail");
        assertEquals(CUSTOM_FEATURE.hashCode(), withNotes.hashCode());
    }

    @Test
    @DisplayName("of() for an unknown name interns the instance")
    void unknownNameIsInterned() {
        Capability a = Capability.of("custom_cap", true);
        Capability b = Capability.of("custom_cap", true);
        assertSame(a, b, "repeated of() calls for the same name/supported must return the same instance");
    }

    @Test
    @DisplayName("Every public capability singleton appears in registeredValues()")
    void registeredValuesContainsWellKnownSingletons() throws IllegalAccessException {
        var registered = Capability.registeredValues();
        for (var field : Capability.class.getFields()) {
            if (field.getType() == Capability.class && Modifier.isStatic(field.getModifiers())) {
                assertTrue(registered.contains(field.get(null)), field.getName());
            }
        }
    }

    @Test
    @DisplayName("toString includes name, supported state, and notes when present")
    void toStringFormat() {
        String s = CUSTOM_FEATURE.withNotes("detail").toString();
        assertTrue(s.contains(CUSTOM_FEATURE.name()));
        assertTrue(s.contains("unsupported"));
        assertTrue(s.contains("detail"));
    }
}

