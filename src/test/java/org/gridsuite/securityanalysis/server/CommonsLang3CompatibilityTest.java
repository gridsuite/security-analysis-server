/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.securityanalysis.server;

import org.apache.commons.lang3.mutable.MutableObject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the commons-lang3 version on the classpath. powsybl-open-loadflow is compiled against
 * commons-lang3 3.20.0 and calls {@code MutableObject.get()}, which only exists from 3.18.0
 * onward. With 3.17.0 on the classpath the incremental voltage control outer loops fail with
 * {@code NoSuchMethodError} at runtime (issue #291).
 */
class CommonsLang3CompatibilityTest {

    @Test
    void mutableObjectProvidesGetMethod() {
        MutableObject<String> mutableObject = new MutableObject<>("value");
        Method getMethod = assertDoesNotThrow(() -> MutableObject.class.getMethod("get"));
        assertEquals("value", assertDoesNotThrow(() -> getMethod.invoke(mutableObject)));
        assertTrue(Supplier.class.isAssignableFrom(MutableObject.class));
    }
}
