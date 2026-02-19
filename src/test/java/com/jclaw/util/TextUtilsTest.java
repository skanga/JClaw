package com.jclaw.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TextUtilsTest {
    @Test
    void hasTextBehavesAsExpected() {
        assertFalse(TextUtils.hasText(null));
        assertFalse(TextUtils.hasText(""));
        assertFalse(TextUtils.hasText("   "));
        assertTrue(TextUtils.hasText("abc"));
    }

    @Test
    void asStringConvertsNullAndValue() {
        assertNull(TextUtils.asString(null));
        assertEquals("7", TextUtils.asString(7));
        assertEquals("", TextUtils.asString(""));
    }
}
