/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The signed-in principal is a value in the cluster delivery's shared session store, so it has to survive Java
 * serialization - and its name has to be the short, stable id rather than the record's toString.
 *
 * <p>Both claims are load-bearing where they are used: Spring Session JDBC serializes every session attribute
 * (a non-serializable principal would fail the login save), and its principal-name index reads
 * {@code authentication.getName()}, which for a {@link java.security.Principal} principal is {@link
 * Principal#getName()}. The record's own toString carries the tenant and the role set and is wider than the
 * {@code PRINCIPAL_NAME VARCHAR(100)} column the framework declares, so naming it the id is what keeps a MySQL
 * session save from being refused.
 */
class PrincipalTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("11111111-1111-1111-1111-111111111111"));

    @Test
    void theNameIsTheIdNotTheRecordToString() {
        Principal principal = new Principal("u-42", TENANT, Set.of(Role.OWNER, Role.OBSERVER));

        assertEquals("u-42", principal.getName(), "the session index would otherwise record the record's toString");
        assertTrue(
                java.security.Principal.class.isAssignableFrom(Principal.class),
                "the short name reaches Spring Session only because Authentication.getName() prefers a"
                        + " java.security.Principal's name over toString");
        assertTrue(principal.getName().length() < principal.toString().length(), principal.toString());
    }

    @Test
    void theIdIsReadAsTheUuidItIs() {
        UUID id = UUID.randomUUID();
        Principal principal = new Principal(id.toString(), TENANT, Set.of(Role.OWNER));

        assertEquals(id, principal.userId(), "the component is text, but the id's meaning is the UUID");
    }

    @Test
    void aPrincipalIdThatIsNotAUuidIsRefusedInTheWordsEveryUserIdUses() {
        Principal principal = new Principal("u-42", TENANT, Set.of(Role.OWNER));

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, principal::userId);
        assertEquals("a user id has to be a UUID", refused.getMessage());
    }

    @Test
    void javaSerializationRoundTripsTheTenantAndTheRoles() throws Exception {
        Principal principal = new Principal("u-42", TENANT, Set.of(Role.OWNER, Role.OBSERVER));

        Object copy = roundTrip(principal);

        assertEquals(principal, copy, "the value a second instance reads back is not the one that signed in");
        assertEquals(TENANT, ((Principal) copy).tenant(), "the tenant is part of the serialized session");
        assertEquals(
                0L,
                ObjectStreamClass.lookup(Principal.class).getSerialVersionUID(),
                "a record's serialVersionUID is 0 (a declared one is ignored) and its shape is the version: adding"
                        + " or removing a component makes older session rows unreadable, so such an upgrade ends the"
                        + " sessions signed in before it with a re-login instead of reading a different shape");
    }

    private static Object roundTrip(Serializable value) throws IOException, ClassNotFoundException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return in.readObject();
        }
    }
}
