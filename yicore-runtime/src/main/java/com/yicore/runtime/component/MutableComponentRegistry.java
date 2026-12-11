/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.component;

import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.RuntimeFailure;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

public final class MutableComponentRegistry implements ComponentRegistry {
    private static final int MAX_CODE_LENGTH = 128;

    private final AtomicReference<Map<String, Entry>> components =
            new AtomicReference<>(Map.of());

    public void register(RuntimeComponent component) {
        Objects.requireNonNull(component, "component");
        String code = component.code();
        if (!isValidCode(code)) {
            throw duplicate("Component code is malformed");
        }
        ComponentKind kind = component.kind();
        if (kind == null) {
            throw duplicate("Component kind must not be null");
        }
        ComponentContract contract = component.contract();
        if (contract == null) {
            throw duplicate("Component contract must not be null");
        }
        Entry entry = new Entry(component, new ComponentDescriptor(code, kind, contract));

        while (true) {
            Map<String, Entry> current = components.get();
            if (current.containsKey(code)) {
                throw duplicate("Duplicate component code '" + code + "'");
            }
            Map<String, Entry> updated = new LinkedHashMap<>(current);
            updated.put(code, entry);
            if (components.compareAndSet(current, Map.copyOf(updated))) {
                return;
            }
        }
    }

    @Override
    public RuntimeComponent require(String code) {
        return find(code).orElseThrow(() -> new RuntimeFailure(
                ErrorCodes.COMPONENT_NOT_FOUND,
                "Component not found: '" + Objects.toString(code, "") + "'"
        ));
    }

    @Override
    public Optional<RuntimeComponent> find(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        Entry entry = components.get().get(code);
        return entry == null ? Optional.empty() : Optional.of(entry.component());
    }

    @Override
    public Collection<ComponentDescriptor> descriptors() {
        List<ComponentDescriptor> descriptors = new ArrayList<>();
        for (Entry entry : components.get().values()) {
            descriptors.add(entry.descriptor());
        }
        descriptors.sort(Comparator.comparing(ComponentDescriptor::code));
        return List.copyOf(descriptors);
    }

    @Override
    public Collection<EntrySnapshot> entriesSnapshot() {
        List<EntrySnapshot> entries = new ArrayList<>();
        for (Entry entry : components.get().values()) {
            entries.add(new EntrySnapshot(entry.component(), entry.descriptor()));
        }
        entries.sort(Comparator.comparing(snapshot -> snapshot.descriptor().code()));
        return List.copyOf(entries);
    }

    private static boolean isValidCode(String code) {
        if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH) {
            return false;
        }
        if (!isAsciiLetter(code.charAt(0))) {
            return false;
        }
        for (int index = 1; index < code.length(); index++) {
            char character = code.charAt(index);
            if (!isAsciiLetter(character) && !Character.isDigit(character)
                    && character != '_' && character != '-') {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiLetter(char character) {
        return character >= 'A' && character <= 'Z' || character >= 'a' && character <= 'z';
    }

    private static CompileException duplicate(String message) {
        return new CompileException(ErrorCodes.COMPILE_COMPONENT_DUPLICATE, message);
    }

    private record Entry(RuntimeComponent component, ComponentDescriptor descriptor) {
    }
}
